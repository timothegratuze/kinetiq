package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Historique de forme COROS, jusqu'à un an : `queryEvoLab`, section « overview », avec des dates (constaté le
 * 17/12/2026), un jour par ligne, sans les prédictions de course. Un jour peut n'avoir qu'une partie des valeurs.
 * ```
 * 2026-11-18: VO2max 52, running level 80.4, threshold pace 4:30 /km, threshold HR 170 bpm, load 6-week 60, load 7-day 55, ratio 0.92
 * 2026-11-17: load 6-week 59, load 7-day 48, ratio 0.81
 * ```
 */
object FitnessHistory {
    /** Jours d'historique lus et affichés (COROS en donne 366 au plus). */
    const val DAYS = 365L

    /** Semaines renseignées à partir desquelles la courbe apprend plus que les cartes sur 8 semaines. */
    const val MIN_WEEKS = 10

    /** Mesure suivie ; [lowerIsBetter] : une allure progresse en baissant. */
    enum class Measure(val label: String, val lowerIsBetter: Boolean = false) {
        VO2MAX("VO2max"), THRESHOLD("Allure seuil", lowerIsBetter = true), LOAD("Condition");

        fun format(value: Float): String =
            if (this == THRESHOLD) value.roundToInt().let { "%d:%02d".format(Locale.FRENCH, it / 60, it % 60) } else "${value.roundToInt()}"
    }

    /** Valeurs d'un jour ; [fitness] et [load] séparés, car ils vont dans deux tables. */
    data class Day(val date: LocalDate, val fitness: RacePredictionEntity?, val load: DailyMetricEntity?)

    /** Dernière valeur connue de la semaine commençant le [start] ; null : COROS n'a rien donné. */
    data class Week(val start: LocalDate, val value: Float?) {
        /** Mois du jeudi, où tombent la plupart de ses jours : la semaine du 29 décembre au 4 janvier compte pour janvier. */
        val month: LocalDate get() = start.plusDays(3).withDayOfMonth(1)
    }

    private val LINE = Regex("""(?m)^\s*(\d{4}-\d{2}-\d{2}):(.*)$""")
    private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.FRENCH)

    private fun number(line: String, label: String): Double? =
        Regex("""$label\s+(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toDoubleOrNull()

    fun parse(text: String): List<Day> = LINE.findAll(text).mapNotNull { m ->
        val date = runCatching { LocalDate.parse(m.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
        val line = m.groupValues[2]
        val fitness = RacePredictionEntity(
            date = date.toString(),
            vo2max = number(line, "VO[2₂]\\s?max")?.roundToInt(),
            runningLevel = number(line, "running level")?.roundToInt(),
            thresholdPace = Regex("""threshold pace\s+(\d+:\d{2})""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1),
        )
        val load = DailyMetricEntity(
            date = date.toString(),
            shortLoad = number(line, "load 7-day")?.roundToInt(),
            longLoad = number(line, "load 6-week")?.roundToInt(),
            loadRatio = number(line, "ratio"),
        )
        Day(
            date,
            fitness.takeIf { it.vo2max != null || it.runningLevel != null || it.thresholdPace != null },
            load.takeIf { it.shortLoad != null || it.longLoad != null },
        ).takeIf { it.fitness != null || it.load != null }
    }.toList()

    /** [known] complété par l'historique : une valeur déjà en base n'est jamais remplacée. Null : rien à ajouter. */
    fun fill(known: RacePredictionEntity?, history: RacePredictionEntity): RacePredictionEntity? {
        if (known == null) return history
        return known.copy(
            vo2max = known.vo2max ?: history.vo2max,
            runningLevel = known.runningLevel ?: history.runningLevel,
            thresholdPace = known.thresholdPace ?: history.thresholdPace,
        ).takeIf { it != known }
    }

    fun fill(known: DailyMetricEntity?, history: DailyMetricEntity): DailyMetricEntity? {
        if (known == null) return history
        return known.copy(
            shortLoad = known.shortLoad ?: history.shortLoad,
            longLoad = known.longLoad ?: history.longLoad,
            loadRatio = known.loadRatio ?: history.loadRatio,
        ).takeIf { it != known }
    }

    /** Valeurs de [measure] par jour. */
    fun values(measure: Measure, predictions: List<RacePredictionEntity>, metrics: List<DailyMetricEntity>): Map<LocalDate, Float> {
        fun <T> byDay(rows: List<T>, date: (T) -> String, value: (T) -> Float?): Map<LocalDate, Float> = rows.mapNotNull { row ->
            val v = value(row) ?: return@mapNotNull null
            runCatching { LocalDate.parse(date(row)) to v }.getOrNull()
        }.toMap()
        return when (measure) {
            Measure.VO2MAX -> byDay(predictions, { it.date }) { it.vo2max?.toFloat() }
            Measure.THRESHOLD -> byDay(predictions, { it.date }) { p -> p.thresholdPace?.let(FitnessParser::seconds)?.takeIf { it > 0 }?.toFloat() }
            Measure.LOAD -> byDay(metrics, { it.date }) { it.longLoad?.toFloat() }
        }
    }

    /** Une valeur par semaine sur un an, de la première semaine renseignée à la semaine en cours. */
    fun weekly(values: Map<LocalDate, Float>, today: LocalDate): List<Week> {
        val first = DashboardStats.weekStart(today.minusDays(DAYS))
        val last = values.filterKeys { !it.isBefore(first) && !it.isAfter(today) }.entries
            .groupBy { DashboardStats.weekStart(it.key) }.mapValues { (_, days) -> days.maxBy { it.key }.value }
        val start = last.keys.minOrNull() ?: return emptyList()
        return generateSequence(start) { it.plusWeeks(1) }.takeWhile { !it.isAfter(today) }.map { Week(it, last[it]) }.toList()
    }

    /** « 55, contre 52 en déc. 2025. Plus haut : 56 en juin 2026. » */
    fun verdict(measure: Measure, weeks: List<Week>): String {
        val known = weeks.mapNotNull { w -> w.value?.let { w.month to it } }
        val (firstMonth, first) = known.firstOrNull() ?: return "Pas encore d'historique."
        val last = known.last().second
        val unit = if (measure == Measure.THRESHOLD) " /km" else ""
        val since = firstMonth.format(MONTH)
        val change = when {
            measure.format(last) == measure.format(first) -> "${measure.format(last)}$unit, comme en $since."
            measure == Measure.THRESHOLD ->
                "${measure.format(last)}$unit, contre ${measure.format(first)} en $since (${abs(last - first).roundToInt()} s plus ${if (last < first) "rapide" else "lente"})."
            else -> "${measure.format(last)}, contre ${measure.format(first)} en $since."
        }
        // Le plus récent en cas d'égalité : « plus haut » ne doit pas cacher qu'il vient d'être retrouvé.
        val best = if (measure.lowerIsBetter) known.minOf { it.second } else known.maxOf { it.second }
        if (measure.format(best) == measure.format(last)) {
            return "$change C'est ${if (measure.lowerIsBetter) "ta plus rapide" else "le plus haut"} de la période."
        }
        val month = known.last { it.second == best }.first
        return "$change ${if (measure.lowerIsBetter) "Plus rapide" else "Plus haut"} : ${measure.format(best)} en ${month.format(MONTH)}."
    }

    /** Pour le coach : dernière valeur connue de chaque mois. Null sous [MIN_WEEKS] semaines d'historique. */
    fun describe(predictions: List<RacePredictionEntity>, metrics: List<DailyMetricEntity>, today: LocalDate): String? {
        val series = Measure.entries.associateWith { weekly(values(it, predictions, metrics), today).filter { w -> w.value != null } }
        if (series.values.none { it.size >= MIN_WEEKS }) return null
        val months = series.values.flatten().map { it.month }.distinct().sorted()
        return "Forme COROS sur un an, dernière valeur de chaque mois (condition = charge sur 6 semaines) :\n" + months.joinToString("\n") { month ->
            "- ${month.format(MONTH)} : " + series.mapNotNull { (measure, weeks) ->
                weeks.lastOrNull { it.month == month }?.value?.let {
                    "${measure.label} ${measure.format(it)}" + if (measure == Measure.THRESHOLD) " /km" else ""
                }
            }.joinToString(", ")
        }
    }
}
