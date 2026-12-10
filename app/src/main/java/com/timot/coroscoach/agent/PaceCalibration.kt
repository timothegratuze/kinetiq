package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Allures de référence, sans IA. Le seuil est l'allure tenable environ une heure (Daniels) : distance couverte en
 * 3 600 s, déduite par Riegel d'une performance récente. Source, par ordre de préférence :
 * - course sur route courue pour le temps de moins de 8 semaines (la meilleure si plusieurs) ;
 * - test chronométré de moins de 8 semaines (séance de course nommée « test », « CLM »…, 3 km et plus) ;
 * - sinon le seuil COROS du moment.
 * Exposant de Riegel personnel s'il est connu ([PredictionCheck]), sinon 1,06. Zones de Friel en multiples du seuil
 * ([ZoneUpdate]) ; allures de course 5 km, 10 km, semi, marathon par Riegel depuis l'heure au seuil.
 */
object PaceCalibration {
    enum class Source { RACE, TEST, COROS }

    data class PaceSet(
        val source: Source,
        /** Performance de référence, lisible (« Cros de Vaise du 18/10 : 10 km en 42:30 »). */
        val reference: String,
        val date: LocalDate,
        val thresholdSec: Int,
        val riegel: Double,
        val personalRiegel: Boolean,
        val corosThresholdSec: Int?,
        /** Recalage accepté d'après les séances clés (s/km), déjà compris dans [thresholdSec]. */
        val offsetSec: Int = 0,
    ) {
        /** Temps prévu sur [km] : Riegel depuis la distance tenue une heure au seuil. */
        fun raceSeconds(km: Double): Int = (3600 * (km * thresholdSec / 3600.0).pow(riegel)).roundToInt()
    }

    /** Référence récente : course ou test de moins de 8 semaines. */
    const val RECENT_DAYS = 56L

    /** Sans course ni test depuis 7 semaines, un test recale les allures. */
    const val TEST_DUE_DAYS = 49L

    /** Pas de test dans les 3 semaines avant une course A ou B (affûtage), ni dans la semaine après une course. */
    const val TAPER_DAYS = 21L
    const val RECOVERY_DAYS = 7L

    private const val TEST_MIN_KM = 3.0
    private val TEST = Regex("""\b(test|clm|contre[- ]la[- ]montre|time trial)\b""", RegexOption.IGNORE_CASE)
    private val DAY = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)

    /** Allure au seuil (s/km) d'après [seconds] sur [km] : distance tenue en 3 600 s par Riegel. */
    fun thresholdFrom(seconds: Int, km: Double, riegel: Double): Int {
        val hourKm = km * (3600.0 / seconds).pow(1 / riegel)
        return (3600 / hourKm).roundToInt()
    }

    fun calibrate(
        races: List<RaceEntity>,
        activities: List<ActivityLogEntity>,
        corosThresholdSec: Int?,
        personalRiegel: Double?,
        today: LocalDate,
    ): PaceSet? {
        val riegel = personalRiegel ?: GoalSuggestion.RIEGEL
        val since = today.minusDays(RECENT_DAYS)
        fun recent(date: LocalDate) = !date.isBefore(since) && !date.isAfter(today)
        fun set(source: Source, reference: String, date: LocalDate, seconds: Int, km: Double) =
            PaceSet(source, reference, date, thresholdFrom(seconds, km, riegel), riegel, personalRiegel != null, corosThresholdSec)

        races.filter { PredictionCheck.eligible(it) }.mapNotNull { r ->
            val date = runCatching { LocalDate.parse(r.date) }.getOrNull()?.takeIf(::recent) ?: return@mapNotNull null
            val km = RaceHistory.km(r)?.takeIf { it in RaceHistory.MIN_KM..RaceHistory.MAX_KM } ?: return@mapNotNull null
            val seconds = RaceHistory.time(r) ?: return@mapNotNull null
            // Course ralentie par la chaleur : seuil tiré du temps équivalent au frais.
            val reference = "${r.name} du ${date.format(DAY)} : ${km.fr(1).removeSuffix(",0")} km en ${RaceResults.format(seconds)}${RaceHeat.note(seconds, r.resultHeatPct)}"
            set(Source.RACE, reference, date, RaceHeat.neutral(seconds, r.resultHeatPct), km)
        }.minByOrNull { it.thresholdSec }?.let { return it }

        activities.filter { a ->
            DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN && TEST.containsMatchIn(a.title) &&
                (a.distanceKm ?: 0.0) >= TEST_MIN_KM && (a.durationSeconds ?: 0) > 0 && recent(LocalDate.parse(a.date))
        }.map { a ->
            val km = a.distanceKm!!
            set(Source.TEST, "test « ${a.title} » du ${LocalDate.parse(a.date).format(DAY)} : ${km.fr(1)} km en ${RaceResults.format(a.durationSeconds!!)}", LocalDate.parse(a.date), a.durationSeconds, km)
        }.minByOrNull { it.thresholdSec }?.let { return it }

        return corosThresholdSec?.let { PaceSet(Source.COROS, "seuil COROS", today, it, riegel, personalRiegel != null, it) }
    }

    /**
     * Recalage accepté ([PaceDrift]) appliqué au seuil : sur le seuil COROS, ou sur une course ou un test antérieurs à
     * son acceptation ; une référence plus récente le remplace.
     */
    fun withOffset(set: PaceSet, offsetSec: Int?, since: LocalDate?): PaceSet {
        if (offsetSec == null || offsetSec == 0 || since == null) return set
        if (set.source != Source.COROS && set.date.isAfter(since)) return set
        return set.copy(thresholdSec = set.thresholdSec + offsetSec, offsetSec = offsetSec)
    }

    /** Test à placer : pas de course ni de test depuis 7 semaines, hors affûtage et hors récupération d'une course. */
    fun testDue(set: PaceSet?, races: List<RaceEntity>, today: LocalDate): Boolean {
        if (set != null && set.source != Source.COROS && !set.date.isBefore(today.minusDays(TEST_DUE_DAYS))) return false
        val active = races.filter { !it.dismissed }.mapNotNull { r -> runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { r to it } }
        val taper = active.any { (r, d) -> r.priority != RacePriority.C && d.isAfter(today) && !d.isAfter(today.plusDays(TAPER_DAYS)) }
        val recovery = active.any { (_, d) -> !d.isAfter(today) && !d.isBefore(today.minusDays(RECOVERY_DAYS)) }
        return !taper && !recovery
    }

    /** Texte du contexte du coach. */
    fun describe(set: PaceSet, testDue: Boolean): String = buildString {
        val t = Pace.format(set.thresholdSec)
        when (set.source) {
            Source.COROS -> append("Seuil $t/km : seuil COROS (aucune course ni test de moins de 8 semaines).")
            else -> {
                append("Seuil $t/km (allure tenable environ 1 h, Daniels) d'après ${set.reference}")
                set.corosThresholdSec?.let { append(" ; seuil COROS ${Pace.format(it)}/km") }
                append(".")
            }
        }
        if (set.offsetSec != 0) append(" Recalé de ${if (set.offsetSec > 0) "+" else "−"}${kotlin.math.abs(set.offsetSec)} s/km d'après les séances clés (accepté par l'athlète).")
        appendLine()
        appendLine("Zones (Friel) : ${ZoneUpdate.zones(set.thresholdSec)}")
        append("Allures de course (Riegel ${set.riegel.fr(2)}${if (set.personalRiegel) ", exposant perso" else ""}) : ")
        append(
            RaceResults.Standard.entries.joinToString(" · ") { s ->
                val seconds = set.raceSeconds(s.km)
                "${s.label} ${Pace.format(seconds / s.km)} (${RaceResults.format(seconds)})"
            },
        )
        appendLine()
        append("Au-delà du semi, Riegel surestime l'amateur (Vickers et Vertosick 2016) : allure marathon optimiste sans volume spécifique, à corriger d'après les sorties longues.")
        if (testDue) {
            appendLine()
            append("Aucune course ni test depuis 7 semaines : un test de 5 km à fond, hors affûtage, recalerait ces allures.")
        }
    }
}
