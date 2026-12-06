package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Phase
import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Charpente d'une préparation, calculée sans IA d'après le modèle de la distance ([RaceModels]) et ce qui a été fait.
 * Phases (récupération, base, spécifique, affûtage), volume de course par semaine, plafond de sortie longue, séances
 * clés attendues. Le volume monte de 10 % au plus sur la moyenne des 3 semaines précédentes (la mesure du correcteur
 * [PlanRules], qui ne bloque donc jamais la charpente), avec une semaine allégée toutes les quatre. En reconstruction
 * (volume très en dessous de la capacité déjà tenue, [LoadReference]), la montée passe à 15 %, toujours sous la limite
 * du correcteur (20 %), jusqu'à 90 % du pic remonté.
 *
 * Séances de qualité : deux par semaine à partir de 4 jours de course (base : seuil puis vitesse ; spécifique : celles du
 * modèle), une seule avec 3 jours ; la semaine allégée et l'affûtage n'en gardent qu'une. La sortie longue vient en plus.
 */
object FramePlanner {
    const val VOLUME_RISE = 1.10

    /** Montée en reconstruction vers le volume de référence : sous les 20 % que le correcteur laisse passer. */
    const val REBUILD_RISE = 1.15

    /** La reconstruction s'arrête quand la moyenne des 3 dernières semaines atteint cette part du pic remonté. */
    const val REBUILD_BELOW = 0.9
    const val DELOAD = 0.75
    const val LONG_RISE = 1.10
    const val LONG_DELOAD = 0.8
    const val RECOVERY_VOLUME = 0.6
    const val B_RACE_CUT = 0.8
    const val BASE_WEEKS = 4
    const val BASE_PEAK = 1.1
    const val BASE_LONG_CAP_MIN = 90
    const val MIN_LONG_MIN = 30

    data class Inputs(
        val today: LocalDate,
        /** Course visée ; null : charpente de base de 4 semaines. */
        val race: RaceEntity?,
        /** Volume de course hebdo moyen des 3 dernières semaines (km). */
        val baseKm: Double,
        /** Plus longue sortie de course des 30 derniers jours (km). */
        val longestKm: Double?,
        /** Allure d'endurance (s/km), pour passer des km aux minutes. */
        val easyPaceSec: Double,
        val runDays: Int,
        /** Autres courses de la période (B, C). */
        val races: List<RaceEntity> = emptyList(),
        /** Fin des jours faciles après la dernière course. */
        val recoveryUntil: LocalDate? = null,
        /** Volume de référence ([LoadReference]) : ce que l'athlète a déjà tenu pendant 4 semaines, ou null. */
        val referenceKm: Double? = null,
    )

    data class Week(
        val start: LocalDate,
        val phase: Phase,
        val deload: Boolean,
        val targetKm: Double,
        val longRunMaxMin: Int,
        val keys: List<Slot>,
        val why: String,
        val raceNote: String? = null,
    )

    data class Frame(
        val model: RaceModels.Model?,
        val race: RaceEntity?,
        val start: LocalDate,
        val weeks: List<Week>,
        val baseKm: Double,
        val peakKm: Double,
        val notes: List<String>,
    )

    private val DAY = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)

    /** Premier lundi de la charpente : aujourd'hui si c'est lundi, sinon le suivant. */
    fun start(today: LocalDate): LocalDate = if (today.dayOfWeek == DayOfWeek.MONDAY) today else today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))

    fun build(i: Inputs): Frame {
        val start = start(i.today)
        val raceDate = i.race?.let { LocalDate.parse(it.date) }
        val raceKm = i.race?.let(RaceHistory::km)
        val nearest = raceKm?.let(RaceModels.Distance::nearest)
        val model = nearest?.first?.let(RaceModels::of)
        val notes = mutableListOf<String>()
        val count = if (raceDate == null) BASE_WEEKS else (ChronoUnit.WEEKS.between(start, raceDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))) + 1).toInt()
        require(count >= 1) { "La course du ${raceDate?.format(DAY)} tombe avant le début de la charpente (lundi ${start.format(DAY)})." }
        if (i.race != null && model == null) notes += "Distance de la course inconnue : charpente de base, sans modèle de distance."
        if (model != null) {
            val backyard = Backyard.isBackyard(i.race!!)
            val ultra = model.distance == RaceModels.Distance.ULTRA
            // Backyard : le nombre de boucles ne change pas le modèle, pas de « plus proche » à signaler.
            if (nearest?.second == false && !(backyard && ultra)) notes += "Course de ${raceKm!!.fr(1)} km : modèle ${model.distance.label}, le plus proche."
            if (RaceHistory.isTrail(i.race)) {
                notes += if (ultra) "Course hors route : modèle ultra établi pour un parcours roulant, dénivelé à travailler en plus." else "Course hors route : modèle route le plus proche, dénivelé à travailler en plus."
            }
            if (backyard) notes += "Course en boucles (backyard) : en phase spécifique, la sortie longue se court en boucles de 6,7 km, une par heure."
            if (count < model.minWeeks) notes += "Préparation courte : $count semaine(s) pour ${model.minWeeks} à ${model.maxWeeks} conseillées."
            if (count > model.maxWeeks) notes += "Plus de ${model.maxWeeks} semaines avant la course : les premières restent en base."
        }

        val taperLen = model?.taper?.size?.coerceAtMost(count) ?: 0
        val specificLen = model?.specificWeeks?.coerceAtMost(count - taperLen) ?: 0
        fun phase(k: Int): Phase = when {
            k >= count - taperLen -> Phase.TAPER
            i.recoveryUntil != null && start.plusWeeks(k.toLong()).isBefore(i.recoveryUntil) -> Phase.RECOVERY
            k >= count - taperLen - specificLen -> Phase.SPECIFIC
            else -> Phase.BASE
        }
        val lastLoadWeek = (0 until count).lastOrNull { phase(it) == Phase.BASE || phase(it) == Phase.SPECIFIC }
        val modelPeak = i.baseKm * (model?.peakFactor ?: BASE_PEAK)
        // Capacité déjà démontrée : après une baisse, le pic peut y remonter (jamais au-delà du double du départ). La
        // montée reste de +10 % par semaine sur les 3 précédentes, comme partout ailleurs.
        val rebuilt = i.referenceKm?.let { min(it, i.baseKm * LoadReference.REBUILD_LIMIT) }?.takeIf { it > modelPeak }
        val peakCap = rebuilt ?: modelPeak
        if (rebuilt != null) {
            notes += "Volume de référence ${i.referenceKm!!.fr(0)} km par semaine (meilleure moyenne de ${LoadReference.WINDOW} semaines sur ${LoadReference.WEEKS}) : " +
                "le pic remonte vers ${rebuilt.fr(0)} km, +15 % par semaine tant que la moyenne reste sous ${(rebuilt * REBUILD_BELOW).fr(0)} km, puis +10 %."
        }
        val longCap = min(
            model?.longRunCapMin ?: BASE_LONG_CAP_MIN,
            model?.longRunCapKm?.let { (it * i.easyPaceSec / 60).roundToInt() } ?: Int.MAX_VALUE,
        )
        // Séances de qualité par semaine : 2 à partir de 4 jours de course, 1 avec 3 jours (la sortie longue vient en plus).
        val maxKeys = (i.runDays - 2).coerceIn(1, 2)
        fun minutes(km: Double) = km * i.easyPaceSec / 60

        val history = mutableListOf(i.baseKm, i.baseKm, i.baseKm)
        var lastLoad = i.baseKm
        var longLoad = max(MIN_LONG_MIN.toDouble(), minutes(i.longestKm ?: (i.baseKm / 4)))
        var built = 0
        val weeks = (0 until count).map { k ->
            val weekStart = start.plusWeeks(k.toLong())
            val p = phase(k)
            val raceWeek = raceDate != null && k == count - 1
            var deload = false
            var km: Double
            var long: Double
            var keys: List<Slot>
            var why: String
            when (p) {
                Phase.RECOVERY -> {
                    km = i.baseKm * RECOVERY_VOLUME
                    long = longLoad * RECOVERY_VOLUME
                    keys = emptyList()
                    why = "Récupération après la course : footings seulement (un jour facile par mile couru)."
                }
                Phase.BASE, Phase.SPECIFIC -> {
                    built++
                    // Pas de semaine allégée juste avant l'affûtage : il allège déjà.
                    deload = built % 4 == 0 && !(k == lastLoadWeek && taperLen > 0)
                    val longSlot = if (p == Phase.SPECIFIC) model!!.specificLong else Slot.LONG
                    val quality = (if (p == Phase.SPECIFIC) model!!.specificKeys else model?.baseKeys ?: RaceModels.BASE_KEYS).take(maxKeys)
                    if (deload) {
                        km = lastLoad * DELOAD
                        long = longLoad * LONG_DELOAD
                        keys = quality.take(1) + Slot.LONG
                        why = "Semaine allégée (cycle 3:1, −25 %) : la progression s'assimile."
                    } else {
                        val recent = history.takeLast(3).average()
                        // Reconstruction : très en dessous de la capacité déjà tenue, la montée est de 15 % au lieu de 10 %.
                        val rebuilding = rebuilt != null && recent < rebuilt * REBUILD_BELOW
                        km = min(peakCap, recent * if (rebuilding) REBUILD_RISE else VOLUME_RISE)
                        long = min(longCap.toDouble(), longLoad * LONG_RISE)
                        lastLoad = km
                        longLoad = long
                        // Sortie longue avec blocs à allure (semi, marathon) : elle compte déjà comme une séance de qualité.
                        // 2 qualités la plupart des semaines, 3 la semaine de pointe, la dernière d'un bloc avant une semaine
                        // allégée ou avant l'affûtage (choix de l'athlète du 02/12/2026, sur l'avis d'empilement trop chargé).
                        val pacedLong = p == Phase.SPECIFIC && longSlot == Slot.LONG_PACE
                        val peak = (built + 1) % 4 == 0 || k == lastLoadWeek
                        keys = (if (pacedLong && !peak) quality.take(1) else quality) + longSlot
                        why = when {
                            pacedLong && peak -> "Spécifique, semaine de pointe : ${model!!.goal}."
                            p == Phase.SPECIFIC -> "Spécifique : ${model!!.goal}."
                            rebuilding -> "Base : reconstruction vers ton volume de référence, +15 % au plus sur 3 semaines."
                            Slot.SPEED in quality -> "Base : endurance, seuil et vitesse (efforts courts, récupération complète), volume +10 % au plus sur 3 semaines."
                            else -> "Base : endurance et seuil, volume +10 % au plus sur 3 semaines."
                        }
                    }
                }
                Phase.TAPER -> {
                    val j = k - (count - taperLen)
                    val share = model!!.taper[j]
                    km = history.max() * share
                    long = max(MIN_LONG_MIN.toDouble(), longLoad * share)
                    keys = if (raceWeek) listOf(Slot.RACE) else model.taperKeys + Slot.LONG
                    why = if (raceWeek) {
                        "Semaine de course : ${i.race!!.name} le ${raceDate!!.format(DAY)} ; volume à ${(share * 100).roundToInt()} % du pic, course non comptée."
                    } else {
                        "Affûtage (${model.taperDays}) : volume à ${(share * 100).roundToInt()} % du pic, intensité gardée (Bosquet 2007)."
                    }
                }
            }
            // Course B ou C de la semaine (hors course visée).
            val other = i.races.firstOrNull { r ->
                !r.dismissed && r.id != i.race?.id && runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { !it.isBefore(weekStart) && it.isBefore(weekStart.plusDays(7)) } == true
            }
            val raceNote = other?.let { r ->
                val day = LocalDate.parse(r.date).format(DAY)
                if (r.priority == RacePriority.C) {
                    "Course C ${r.name} (${day}) : pas de séance clé la veille."
                } else {
                    km *= B_RACE_CUT
                    keys = listOf(Slot.RACE) + keys.drop(1)
                    "Course ${r.priority} ${r.name} (${day}) : semaine à −20 %, la course remplace la séance clé, 2 jours faciles après."
                }
            }
            // Référence de progression : semaines de charge seulement. Une semaine allégée (3:1) ou réduite par une course
            // B tirerait la moyenne des 3 dernières vers le bas, et la montée stagnerait après chaque décharge. Les
            // semaines de récupération après une course restent comptées : la reprise repart prudemment.
            val reduced = deload || (other != null && other.priority != RacePriority.C)
            if (!reduced) history += km
            Week(weekStart, p, deload, round(km), long.roundToInt(), keys, why, raceNote)
        }
        return Frame(model, i.race, start, weeks, i.baseKm, weeks.maxOf { it.targetKm }, notes)
    }

    private fun round(km: Double): Double = (km * 2).roundToInt() / 2.0
}
