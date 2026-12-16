package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.DashboardStats.SportCategory
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bilan de fin de bloc : chiffres calculés sur le téléphone, commentés par le coach (mode du bilan mensuel).
 * Un bloc se termine à une course A, ou à une course B qu'aucune course A ne suit dans les 4 semaines (une course
 * de préparation proche de l'objectif reste dans son bloc). Il commence le lendemain de la course qui
 * a clos le bloc précédent, 16 semaines avant au plus ; moins de 4 semaines : pas de bilan.
 * Le début et la fin du bloc sont comparés, semaine de course exclue : 4 premières et 4 dernières semaines, ou les
 * deux moitiés d'un bloc de moins de 8 semaines.
 */
object BlockReview {
    const val MIN_DAYS = 28L
    const val MAX_WEEKS = 16L
    private const val WINDOW_DAYS = 28L

    /** Bilan lancé du lendemain de la course jusqu'à 7 jours après, une fois le résultat lu (ou 3 jours après). */
    const val MAX_DELAY_DAYS = 7L
    const val RESULT_WAIT_DAYS = 3L

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    /** Titre de la discussion du bilan (mode du bilan mensuel). */
    const val TITLE_PREFIX = "Bilan de bloc : "

    fun isBlockTitle(title: String): Boolean = title.startsWith(TITLE_PREFIX)

    private fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()

    private fun counts(r: RaceEntity) = !r.dismissed && (r.priority == RacePriority.A || r.priority == RacePriority.B)

    /** La course clôt-elle un bloc ? */
    fun closes(race: RaceEntity, races: List<RaceEntity>): Boolean {
        if (!counts(race)) return false
        if (race.priority == RacePriority.A) return true
        val limit = date(race.date)?.plusDays(MIN_DAYS)?.toString() ?: return false
        return races.none { it.id != race.id && !it.dismissed && it.priority == RacePriority.A && it.date > race.date && it.date <= limit }
    }

    /** Période du bloc clos par [race] ; null si elle n'en clôt pas, ou si le bloc fait moins de 4 semaines. */
    fun period(race: RaceEntity, races: List<RaceEntity>): MonthlyReview.Period? {
        if (!closes(race, races)) return null
        val end = date(race.date) ?: return null
        val cap = end.minusWeeks(MAX_WEEKS).plusDays(1)
        val previous = races.filter { it.id != race.id && it.date < race.date && closes(it, races) }.maxByOrNull { it.date }
        val from = maxOf(previous?.let { date(it.date)?.plusDays(1) } ?: cap, cap)
        val days = ChronoUnit.DAYS.between(from, end) + 1
        if (days < MIN_DAYS) return null
        val weeks = (days / 7.0).roundToInt()
        return MonthlyReview.Period(from, end, "bloc de $weeks semaines du ${from.format(DAY)} au ${end.format(DAY)}", "bloc ${race.name}")
    }

    /**
     * Course dont le bilan se lance aujourd'hui : passée depuis 1 à 7 jours, résultat lu ou attendu 3 jours, bloc d'au
     * moins 4 semaines. S'il est déjà fait (réponse du coach dans la discussion liée), RaceFlow le saute.
     */
    fun due(race: RaceEntity, races: List<RaceEntity>, today: LocalDate): Boolean {
        val day = date(race.date) ?: return false
        val since = ChronoUnit.DAYS.between(day, today)
        if (since !in 1..MAX_DELAY_DAYS) return false
        if (RaceHistory.time(race) == null && since < RESULT_WAIT_DAYS) return false
        return period(race, races) != null
    }

    /**
     * Bilan de bloc fait ou attendu pour une course de ces 7 derniers jours : il couvre déjà le mois écoulé, le bilan
     * mensuel du même moment raconterait la même chose.
     */
    fun coversMonth(races: List<RaceEntity>, today: LocalDate): Boolean = races.any { race ->
        val day = date(race.date) ?: return@any false
        ChronoUnit.DAYS.between(day, today) in 0..MAX_DELAY_DAYS && period(race, races) != null
    }

    /** Fenêtre du bilan passée depuis moins de 30 jours : une discussion de bilan restée vide peut être retirée. */
    fun expired(race: RaceEntity, today: LocalDate): Boolean {
        val day = date(race.date) ?: return false
        return ChronoUnit.DAYS.between(day, today) in (MAX_DELAY_DAYS + 1)..(MAX_DELAY_DAYS + EXPIRED_CHECK_DAYS)
    }

    private const val EXPIRED_CHECK_DAYS = 30L

    /** Début et fin du bloc comparés (semaine de course exclue). */
    fun windows(period: MonthlyReview.Period): Pair<MonthlyReview.Period, MonthlyReview.Period> {
        val bodyEnd = period.to.minusDays(7)
        val days = ChronoUnit.DAYS.between(period.from, bodyEnd) + 1
        return if (days >= 2 * WINDOW_DAYS) {
            MonthlyReview.Period(period.from, period.from.plusDays(WINDOW_DAYS - 1), "début") to
                MonthlyReview.Period(bodyEnd.minusDays(WINDOW_DAYS - 1), bodyEnd, "fin")
        } else {
            val mid = period.from.plusDays(days / 2 - 1)
            MonthlyReview.Period(period.from, mid, "début") to MonthlyReview.Period(mid.plusDays(1), bodyEnd, "fin")
        }
    }


    private fun arrow(before: Double?, after: Double?, decimals: Int = 0, unit: String = ""): String? =
        if (before == null && after == null) null else "${before?.fr(decimals) ?: "—"} → ${after?.fr(decimals) ?: "—"}$unit"

    private fun range(p: MonthlyReview.Period) = "du ${p.from.format(DAY)} au ${p.to.format(DAY)}"

    /** Bloc « Bilan chiffré » du contexte du coach. */
    fun facts(
        race: RaceEntity,
        period: MonthlyReview.Period,
        activities: List<ActivityLogEntity>,
        metrics: List<DailyMetricEntity>,
        debriefs: List<ActivityDebriefEntity>,
        strength: List<StrengthSessionEntity>,
        details: List<ActivityDetailEntity>,
        predictions: List<RacePredictionEntity>,
    ): String = buildString {
        val (start, end) = windows(period)
        val a = MonthlyReview.totals(start, activities, metrics, debriefs, strength)
        val b = MonthlyReview.totals(end, activities, metrics, debriefs, strength)
        val wa = start.days / 7.0
        val wb = end.days / 7.0
        appendLine("Bloc : ${period.label}, clos par « ${race.name} » (priorité ${race.priority}, ${race.date}).")
        appendLine(
            "Course : " + (RaceResults.summary(race) ?: "pas encore de résultat enregistré") +
                (race.goal.takeIf { it.isNotBlank() && RaceHistory.time(race) == null }?.let { " ; objectif : $it" } ?: "") + ".",
        )
        appendLine("Début (${range(start)}) → fin (${range(end)}), semaine de course exclue ; moyennes par semaine :")
        appendLine("- Volume : ${arrow(a.totalHours / wa, b.totalHours / wb, 1, " h")} ; séances ${arrow(a.sessions / wa, b.sessions / wb, 1)}")
        listOf(SportCategory.RUN, SportCategory.BIKE, SportCategory.SWIM).forEach { c ->
            if (a.hours[c] == null && b.hours[c] == null) return@forEach
            append("- ${c.label} : ${arrow((a.km[c] ?: 0.0) / wa, (b.km[c] ?: 0.0) / wb, unit = " km")}")
            if (c == SportCategory.RUN) arrow(a.longestRunKm, b.longestRunKm, 1, " km")?.let { append(" ; plus longue sortie $it") }
            if (c == SportCategory.BIKE) arrow(a.longestRideKm, b.longestRideKm, unit = " km")?.let { append(" ; plus longue sortie $it") }
            appendLine()
        }
        fun keySessions(p: MonthlyReview.Period) = activities.count { act ->
            val c = DashboardStats.category(act.sport)
            p.contains(act.date) && c.runOrBike && KeySession.matches(act.title, act.durationSeconds, true)
        }
        appendLine("- Séances clés (course et vélo) : ${arrow(keySessions(start) / wa, keySessions(end) / wb, 1)}")
        if (a.strengthSessions + b.strengthSessions > 0) {
            append("- Muscu : ${arrow(a.strengthSessions / wa, b.strengthSessions / wb, 1)} séance")
            if (a.tonnageKg + b.tonnageKg > 0) append(" ; tonnage ${arrow(a.tonnageKg / wa / 1000, b.tonnageKg / wb / 1000, 1, " t")}")
            appendLine()
        }
        appendLine("- Charge de séance (durée × RPE) : ${arrow(a.sessionLoad / wa, b.sessionLoad / wb)}")
        val mixA = IntensityMix.period(activities, details, predictions, start.from.toString(), start.to.toString())
        val mixB = IntensityMix.period(activities, details, predictions, end.from.toString(), end.to.toString())
        if (mixA.totalSec >= 3600 && mixB.totalSec >= 3600) {
            appendLine("- Intensité des courses (temps en facile, repère ${IntensityMix.TARGET_LOW} à ${IntensityMix.TARGET_HIGH} %) : ${mixA.easyPct} → ${mixB.easyPct} %")
        }
        fun efficiency(p: MonthlyReview.Period) = details.filter { p.contains(it.date) }.mapNotNull { it.efficiency }.takeIf { it.isNotEmpty() }?.average()
        val ea = efficiency(start)
        val eb = efficiency(end)
        if (ea != null && eb != null) {
            appendLine("- Efficacité des footings stables : ${arrow(ea, eb, 2)} m/min par battement (${((eb / ea - 1) * 100).fr(1)} %)")
        }
        listOfNotNull(
            arrow(a.hrv, b.hrv, unit = " ms")?.let { "VFC $it" },
            arrow(a.restingHr, b.restingHr, unit = " bpm")?.let { "FC repos $it" },
            if (a.sleepMinutes != null || b.sleepMinutes != null) {
                "sommeil ${a.sleepMinutes?.let { DashboardStats.hm(it) } ?: "—"} → ${b.sleepMinutes?.let { DashboardStats.hm(it) } ?: "—"}"
            } else null,
        ).takeIf { it.isNotEmpty() }?.let { appendLine("- Récupération : ${it.joinToString(" ; ")}") }
        // Prédictions COROS : première du bloc, dernière avant la course.
        val sorted = predictions.filter { it.date >= period.from.toString() && it.date < race.date }.sortedBy { it.date }
        val standard = RaceResults.Standard.of(race.distanceKm) ?: RaceResults.Standard.TEN
        val coros = listOfNotNull(
            sorted.firstNotNullOfOrNull { Trajectory.seconds(it, standard) }?.let { first ->
                sorted.lastOrNull { Trajectory.seconds(it, standard) != null }?.let { last ->
                    "prédiction ${standard.label} ${RaceResults.format(first)} → ${RaceResults.format(Trajectory.seconds(last, standard)!!)}"
                }
            },
            sorted.firstNotNullOfOrNull { it.thresholdPace }?.let { first -> sorted.lastOrNull { it.thresholdPace != null }?.let { "seuil $first → ${it.thresholdPace} /km" } },
            sorted.firstNotNullOfOrNull { it.vo2max }?.let { first -> sorted.lastOrNull { it.vo2max != null }?.let { "VO2max $first → ${it.vo2max}" } },
        )
        if (coros.isNotEmpty()) appendLine("- COROS, début → veille de la course : ${coros.joinToString(" ; ")}")
    }.trim()
}
