package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lit `queryEvoLab`, section « overview » (`queryFitnessAssessmentOverview` avant le 17/12/2026 ; format constaté le 14/10/2026) :
 * ```
 * VO2max: 55
 * Running Level: 86
 * Threshold Pace: 4:10 /km
 * 5 km Prediction: 19:59
 * 10 km Prediction: 41:24
 * Half Marathon Prediction: 1:32:48
 * Marathon Prediction: 3:23:34
 * ```
 */
object FitnessParser {
    private fun time(text: String, label: String): Int? =
        Regex("""(?m)^\s*$label Prediction:\s*([\d:]+)""").find(text)?.groupValues?.get(1)?.let(::seconds)

    /** « 19:59 » → 1199 s ; « 1:32:48 » → 5568 s. */
    fun seconds(value: String): Int? {
        val parts = value.split(':').map { it.toIntOrNull() ?: return null }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    fun parse(text: String, date: LocalDate): RacePredictionEntity? {
        val entity = RacePredictionEntity(
            date = date.toString(),
            fiveKSec = time(text, "5 km"),
            tenKSec = time(text, "10 km"),
            halfSec = time(text, "Half Marathon"),
            marathonSec = time(text, "Marathon"), // ancré en début de ligne : « Half Marathon » ne correspond pas
            vo2max = Regex("""VO[2₂]\s?max:\s*(\d+)""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toIntOrNull(),
            runningLevel = Regex("""Running Level:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull(),
            thresholdPace = Regex("""Threshold Pace:\s*([\d:]+)\s*/km""").find(text)?.groupValues?.get(1),
        )
        return entity.takeIf { it.fiveKSec != null || it.tenKSec != null || it.halfSec != null || it.marathonSec != null }
    }
}

/**
 * Trajectoire vers la course objectif : prédiction COROS du jour pour la distance de la course,
 * évolution sur 7 et 28 jours, écart à l'objectif et gain à trouver par semaine d'ici la course.
 */
object Trajectory {
    enum class Status(val label: String) { AHEAD("En avance"), ON_TRACK("Dans l'objectif"), BEHIND("En retard"), NO_GOAL("Sans objectif chiffré") }

    data class Point(val date: LocalDate, val seconds: Int)

    data class Result(
        val race: RaceEntity,
        val standard: RaceResults.Standard,
        val points: List<Point>,
        val current: Int,
        val change7: Int?,
        val change28: Int?,
        val goal: Int?,
        val status: Status,
        val weeksLeft: Double,
        /** Secondes à gagner par semaine pour atteindre l'objectif (null si déjà atteint ou sans objectif). */
        val perWeek: Int?,
    )

    fun seconds(p: RacePredictionEntity, standard: RaceResults.Standard): Int? = when (standard) {
        RaceResults.Standard.FIVE -> p.fiveKSec
        RaceResults.Standard.TEN -> p.tenKSec
        RaceResults.Standard.HALF -> p.halfSec
        RaceResults.Standard.MARATHON -> p.marathonSec
    }

    /** Course visée : la prochaine course A à distance standard, sinon la prochaine course B (6 mois). */
    fun target(races: List<RaceEntity>, today: LocalDate): RaceEntity? {
        val upcoming = races.filter { !it.dismissed && it.date >= today.toString() && it.date <= today.plusMonths(6).toString() && RaceResults.Standard.of(it.distanceKm) != null }
            .sortedBy { it.date }
        return upcoming.firstOrNull { it.priority == "A" } ?: upcoming.firstOrNull { it.priority == "B" }
    }

    /** Évolution de la prédiction COROS pour une distance, sans course visée (suivi de la forme). */
    data class Trend(val standard: RaceResults.Standard, val points: List<Point>, val current: Int, val change7: Int?, val change28: Int?)

    /** Distance suivie quand aucune course A ou B n'est à venir. */
    val DEFAULT_STANDARD = RaceResults.Standard.TEN

    fun trend(predictions: List<RacePredictionEntity>, standard: RaceResults.Standard): Trend? {
        val points = predictions.sortedBy { it.date }.mapNotNull { p ->
            val s = seconds(p, standard) ?: return@mapNotNull null
            runCatching { Point(LocalDate.parse(p.date), s) }.getOrNull()
        }
        val last = points.lastOrNull() ?: return null
        fun changeSince(days: Long): Int? = points.lastOrNull { !it.date.isAfter(last.date.minusDays(days)) }?.let { last.seconds - it.seconds }
        return Trend(standard, points, last.seconds, changeSince(7), changeSince(28))
    }

    fun compute(predictions: List<RacePredictionEntity>, races: List<RaceEntity>, today: LocalDate): Result? {
        val race = target(races, today) ?: return null
        val standard = RaceResults.Standard.of(race.distanceKm) ?: return null
        val trend = trend(predictions, standard) ?: return null
        val points = trend.points
        val last = points.last()
        val goal = RaceResults.goalSeconds(race.goal, race.distanceKm)
        val raceDate = LocalDate.parse(race.date)
        val weeksLeft = (ChronoUnit.DAYS.between(today, raceDate).coerceAtLeast(0) / 7.0)
        val status = when {
            goal == null -> Status.NO_GOAL
            last.seconds <= goal -> Status.AHEAD
            last.seconds <= goal * 1.01 -> Status.ON_TRACK
            else -> Status.BEHIND
        }
        val perWeek = if (goal != null && last.seconds > goal && weeksLeft >= 1.0) ((last.seconds - goal) / weeksLeft).roundToInt() else null
        return Result(race, standard, points, last.seconds, trend.change7, trend.change28, goal, status, weeksLeft, perWeek)
    }

    private val RACE_DAY = java.time.format.DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.FRENCH)

    private fun signed(seconds: Int): String = (if (seconds < 0) "−" else if (seconds > 0) "+" else "±") + RaceResults.format(abs(seconds))

    private fun changes(change7: Int?, change28: Int?): String? =
        listOfNotNull(change7?.let { "${signed(it)} en 7 j" }, change28?.let { "${signed(it)} en 4 sem." }).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** Écran Suivi, sans course visée : prédiction du jour et évolution. */
    fun lines(t: Trend): String = listOfNotNull("Prédiction ${RaceResults.format(t.current)}", changes(t.change7, t.change28)).joinToString("\n")

    /** Contexte du coach, sans course visée. */
    fun describe(t: Trend): String =
        "Prédiction COROS ${t.standard.label} : ${RaceResults.format(t.current)}" + (changes(t.change7, t.change28)?.let { " ($it)" } ?: "") + "."

    /** Écran Suivi : quelques lignes courtes (statut, prédiction et objectif, évolution, à gagner). */
    fun lines(r: Result): String = buildList {
        add(r.status.label)
        add("Prédiction ${RaceResults.format(r.current)}" + (r.goal?.let { " · objectif ${RaceResults.format(it)}" } ?: ""))
        changes(r.change7, r.change28)?.let { add(it) }
        when (r.status) {
            Status.BEHIND -> r.perWeek?.let { add("≈ $it s à gagner par semaine d'ici le ${runCatching { LocalDate.parse(r.race.date).format(RACE_DAY) }.getOrDefault(r.race.date)}") }
            Status.AHEAD -> add("Objectif déjà dans les prédictions.")
            Status.ON_TRACK -> add("Objectif à portée.")
            Status.NO_GOAL -> Unit
        }
    }.joinToString("\n")

    /** Phrase pour l'écran Suivi et le contexte du coach. */
    fun describe(r: Result): String = buildString {
        append("Prédiction COROS ${r.standard.label} : ${RaceResults.format(r.current)}")
        val changes = listOfNotNull(r.change7?.let { "${signed(it)} en 7 j" }, r.change28?.let { "${signed(it)} en 4 sem." })
        if (changes.isNotEmpty()) append(" (${changes.joinToString(", ")})")
        append(". ")
        when (r.status) {
            Status.NO_GOAL -> append("Pas d'objectif chiffré pour ${r.race.name}.")
            Status.AHEAD -> append("Objectif ${RaceResults.format(r.goal!!)} déjà dans les prédictions (${signed(r.current - r.goal)}).")
            Status.ON_TRACK -> append("Objectif ${RaceResults.format(r.goal!!)} à portée (${signed(r.current - r.goal)}).")
            Status.BEHIND -> {
                append("Objectif ${RaceResults.format(r.goal!!)} : encore ${RaceResults.format(r.current - r.goal)} à gagner")
                r.perWeek?.let { append(", soit ≈ $it s par semaine d'ici le ${runCatching { LocalDate.parse(r.race.date).format(RACE_DAY) }.getOrDefault(r.race.date)}") }
                append(".")
            }
        }
    }
}
