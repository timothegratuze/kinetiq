package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Phase
import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Charpente face au réalisé sur plusieurs semaines : quand l'athlète court nettement plus que prévu au moins deux
 * semaines de suite (ou moins, au sens de [UnderLoad] : trois semaines sous 85 %), les semaines restantes sont recalculées à partir de ce qu'il tient. Calcul de l'app, sans IA ;
 * le coach juge s'il faut le proposer, l'athlète valide.
 *
 * Seul le volume bouge : phases, semaines allégées, séances clés, dates et plafonds de sortie longue restent (une seule
 * hausse à la fois). Mêmes règles que [FramePlanner] : +10 % au plus sur la moyenne des 3 dernières semaines de charge,
 * allégée à −25 %, course B à −20 %, affûtage en part du pic.
 */
object FrameAdapt {
    const val WEEKS_ABOVE = 2
    const val MAX_WEEKS = 4

    /** La dernière semaine du constat a commencé au plus tôt il y a 3 semaines (une allégée et une semaine à part entre-temps). */
    private const val RECENT_WEEKS = 3L

    /** Dépassement qui compte, celui du correcteur : 10 % et 2 km. */
    private const val GAP = PlanRules.FRAME_VOLUME_TOLERANCE - 1
    private const val GAP_KM = PlanRules.FRAME_VOLUME_SLACK_KM

    /** Le pic ne monte pas de plus de 20 % par adaptation, quel que soit l'écart. */
    const val PEAK_RISE_MAX = PlanRules.VOLUME_HARD

    data class Done(val week: FrameWeekEntity, val km: Double)

    /** [weeks] : semaines de suite du même côté, de la plus ancienne à la plus récente. */
    data class Trend(val above: Boolean, val weeks: List<Done>) {
        val ratio: Double get() = weeks.sumOf { it.km } / weeks.sumOf { it.week.effectiveKm }
        val percent: Int get() = ((ratio - 1) * 100).roundToInt()
    }

    private val DAY = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)
    private fun start(w: FrameWeekEntity) = LocalDate.parse(w.weekStart)
    private fun km(v: Double) = v.fr(1).removeSuffix(",0")

    /** Course B de la semaine (une course C ne réduit rien), y compris la semaine de la course visée. */
    private fun bRace(w: FrameWeekEntity) =
        w.raceNote != null && !w.raceNote.startsWith("Course C ") && Slot.RACE in FrameText.slots(w.keys)

    /** Volume demandé avant l'effet du type de semaine : un ajustement du coach remplace la cible d'origine. */
    private fun asked(w: FrameWeekEntity): Double =
        w.adjustedKm?.let { if (w.weekKind == WeekKind.BUSY) it / WeekKind.BUSY_FACTOR else it } ?: w.targetKm

    /** Semaine dont le volume a été réduit exprès : son écart ne dit rien de la tendance ni de ce que l'athlète tient. */
    private fun reduced(w: FrameWeekEntity, statuses: List<AthleteStatusEntity>, today: LocalDate) =
        w.deload || bRace(w) || w.weekKind == WeekKind.BUSY || w.weekKind == WeekKind.HOLIDAY || UnderLoad.underStatus(start(w), statuses, today)

    /** Semaine de charge de la charpente : ni allégée, ni récupération, ni affûtage, ni course. */
    private fun load(w: FrameWeekEntity) =
        !w.deload && w.phase in setOf(Phase.BASE.name, Phase.SPECIFIC.name) && Slot.RACE !in FrameText.slots(w.keys)

    /**
     * Écart répété entre le réalisé ([doneKm], km de course par lundi) et la charpente, ou null. Semaines de charge
     * terminées ; celle en cours compte déjà si elle dépasse la cible. Sautées, car leur écart ne dit rien de la
     * tendance : semaines allégées, chargées ou en vacances, ou sous un statut déclaré. Une semaine sans aucune course
     * coupe la série, et une série trop ancienne ne compte plus. Les semaines d'avant la dernière adaptation ([PlanFrameEntity.adaptedOn]) ont déjà servi.
     */
    fun trend(
        frame: PlanFrameEntity,
        weeks: List<FrameWeekEntity>,
        doneKm: Map<LocalDate, Double>,
        statuses: List<AthleteStatusEntity>,
        today: LocalDate,
    ): Trend? {
        val monday = PlanRules.monday(today)
        val since = frame.adaptedOn?.let { PlanRules.monday(LocalDate.parse(it)) }
        val usable = weeks.sortedBy { it.weekStart }
            .filter { w ->
                val s = start(w)
                !s.isAfter(monday) && (since == null || s.isAfter(since)) && load(w) && !reduced(w, statuses, today)
            }
            .map { Done(it, doneKm[start(it)] ?: 0.0) }
            .filter { (start(it.week).isBefore(monday) || side(it) == true) }
        val recent = usable.lastOrNull()?.takeIf { !start(it.week).isBefore(monday.minusWeeks(RECENT_WEEKS)) } ?: return null
        val last = side(recent) ?: return null
        val run = usable.takeLastWhile { side(it) == last }.takeLast(MAX_WEEKS)
        return Trend(last, run).takeIf { run.size >= if (last) WEEKS_ABOVE else UnderLoad.WEEKS }
    }

    /** Vrai : nettement au-dessus de la cible ; faux : nettement en dessous ; null : dans la cible. */
    private fun side(d: Done): Boolean? {
        val target = d.week.effectiveKm
        return when {
            d.km <= 0 -> null
            d.km > target + max(target * GAP, GAP_KM) -> true
            d.km < target * UnderLoad.SHARE -> false
            else -> null
        }
    }

    /**
     * Semaines à venir recalculées ; vide s'il ne reste aucune semaine de charge à changer. Une semaine déjà envoyée au
     * coach garde ses chiffres : ses séances sont écrites. Une hausse ne baisse aucune semaine, une baisse n'en monte aucune.
     */
    fun recompute(frame: PlanFrameEntity, weeks: List<FrameWeekEntity>, doneKm: Map<LocalDate, Double>, trend: Trend, statuses: List<AthleteStatusEntity>, today: LocalDate): List<FrameWeekEntity> {
        val sorted = weeks.sortedBy { it.weekStart }
        val byStart = sorted.associateBy(::start)
        val monday = PlanRules.monday(today)
        // Trois dernières semaines réellement faites, celles réduites exprès écartées comme dans la charpente.
        val history = (1L..8L).map { monday.minusWeeks(it) }
            .filterNot { m -> byStart[m]?.let { reduced(it, statuses, today) } ?: UnderLoad.underStatus(m, statuses, today) }
            .take(3).map { doneKm[it] ?: 0.0 }.reversed().toMutableList()
        // Même plancher qu'à la construction : une charpente ne repart jamais de zéro.
        if (history.average() < FrameFlow.MIN_BASE_KM) history.replaceAll { FrameFlow.MIN_BASE_KM }
        fun next() = history.takeLast(3).average() * FramePlanner.VOLUME_RISE
        // Le lundi, la semaine qui commence est à recalculer comme les suivantes.
        val first = FramePlanner.start(today)
        fun bound(new: Double, old: Double) = if (trend.above) max(new, old) else min(new, old)
        // Semaine en cours : ce qui est déjà couru, sinon la cible si elle reste dans la montée permise.
        byStart[monday]?.takeUnless { first == monday || reduced(it, statuses, today) }?.let {
            history += max(doneKm[monday] ?: 0.0, min(it.effectiveKm, next()))
        }
        val cap = frame.peakKm * if (trend.above) trend.ratio.coerceIn(1.0, PEAK_RISE_MAX) else 1.0
        // Affûtage : parts du pic du modèle de la distance, comme à la construction.
        val shares = frame.distance?.let { d -> runCatching { RaceModels.of(RaceModels.Distance.valueOf(d)).taper }.getOrNull() }.orEmpty()
        val taper = sorted.filter { it.phase == Phase.TAPER.name }.map { it.weekStart }
        var lastLoad = history.last()
        return sorted.filter { !start(it).isBefore(first) }.mapNotNull { w ->
            val bRace = bRace(w)
            val old = asked(w)
            if (w.briefSentAt != null) {
                if (!w.deload && !bRace) { history += w.effectiveKm; lastLoad = w.effectiveKm }
                return@mapNotNull null
            }
            val raw = when (w.phase) {
                Phase.BASE.name, Phase.SPECIFIC.name ->
                    when {
                        w.deload -> lastLoad * FramePlanner.DELOAD
                        bRace -> min(cap, next()).also { lastLoad = it }
                        else -> bound(min(cap, next()), old).also { lastLoad = it }
                    }
                Phase.TAPER.name -> min(cap, history.max()) * (shares.getOrNull(taper.indexOf(w.weekStart)) ?: return@mapNotNull null)
                else -> return@mapNotNull null
            }
            if (load(w)) history += raw
            val cut = if (bRace) raw * FramePlanner.B_RACE_CUT else raw
            val target = (bound(cut, old) * 2).roundToInt() / 2.0
            // Un volume ajusté semaine par semaine valait face à l'ancienne cible : remplacé. Sortie longue et seuil restent.
            val other = w.adjustedLongRunMin != null || w.adjustedThresholdSec != null
            w.copy(targetKm = target, adjustedKm = null, adjustmentReason = w.adjustmentReason.takeIf { other })
                .takeIf { it.targetKm != old }
        }.let { changed -> if (changed.any(::load)) changed else emptyList() }
    }

    /** « 3 semaines de suite au-dessus de la charpente (+14 %) : 38 km pour 34, 41 km pour 36, 43 km pour 37 ». */
    fun describe(t: Trend): String =
        "${t.weeks.size} semaines de suite ${if (t.above) "au-dessus" else "en dessous"} de la charpente (${if (t.percent > 0) "+" else "−"}${abs(t.percent)} %) : " +
            t.weeks.joinToString(", ") { "${km(it.km)} km pour ${km(it.week.effectiveKm)}" }

    /** Volumes des semaines concernées, une ligne chacune, avant ou après adaptation (mêmes semaines dans les deux). */
    fun lines(weeks: List<FrameWeekEntity>): String =
        weeks.joinToString("\n") { "${start(it).format(DAY)} : ${km(it.effectiveKm)} km" + if (it.deload) " (allégée)" else "" }

    /** Note gardée dans la charpente. */
    const val NOTE = "Volume adapté le "
    fun note(t: Trend, today: LocalDate): String = "${NOTE}${today.format(DAY)} : ${describe(t)}."
}
