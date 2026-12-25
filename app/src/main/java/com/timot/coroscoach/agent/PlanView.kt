package com.timot.coroscoach.agent

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Présentation de l'onglet Plan, sans IA : sport de chaque séance (d'après son nom, COROS ne le donne pas dans le
 * calendrier), séance clé, faits lisibles (distance, durée, charge), regroupement par semaine et par jour.
 * Les sports reprennent les catégories et les couleurs de l'écran Suivi.
 */
object PlanView {
    // Début de mot seulement : « mobilité », « étirements », « renforcement » sans dépendre de \w (ASCII sur la JVM).
    private val SWIM = Regex("""\b(natation|nage|swim|piscine)""", RegexOption.IGNORE_CASE)
    private val STRENGTH = Regex("""\b(muscu|strength|renfo|gainage|whole body|haut du corps|bas du corps|full body|pompes)""", RegexOption.IGNORE_CASE)
    private val OTHER = Regex("""\b(padel|yoga|mobilit|étirement|stretching|marche|walk)""", RegexOption.IGNORE_CASE)
    private val DISTANCE = Regex("""^Distance:\s*([\d.]+)\s*km$""")
    private val TIME = Regex("""^Estimated Time:\s*([\d:]+)$""")
    private val LOAD = Regex("""^Load:\s*(\d+)\s*TL$""")
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)
    private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    fun category(row: PlanRow): DashboardStats.SportCategory = category(row.title)

    fun category(title: String): DashboardStats.SportCategory = when {
        SWIM.containsMatchIn(title) -> DashboardStats.SportCategory.SWIM
        STRENGTH.containsMatchIn(title) -> DashboardStats.SportCategory.STRENGTH
        OTHER.containsMatchIn(title) -> DashboardStats.SportCategory.OTHER
        KeyWeather.sport(title) == KeyWeather.Sport.BIKE -> DashboardStats.SportCategory.BIKE
        else -> DashboardStats.SportCategory.RUN
    }

    /** Séance clé (fractionné, seuil, sortie longue, course, ou 90 min et plus) d'un sport d'endurance. */
    fun isKey(row: PlanRow): Boolean {
        val c = category(row)
        val runOrBike = c.runOrBike
        return runOrBike && KeySession.matches(row.title, KeyWeather.estimatedSeconds(row), runOrBike = true)
    }

    /** « 1 h 35 », « 45 min ». */
    fun duration(seconds: Int): String = Durations.short((seconds / 60.0).roundToInt())

    /** « Distance: 7.43 km · Estimated Time: 45:16 · Load: 49 TL » → « 7,4 km · 45 min · charge 49 » (le reste tel quel). */
    fun facts(details: String): String = details.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ") { item ->
        DISTANCE.find(item)?.groupValues?.get(1)?.toDoubleOrNull()?.let { km ->
            String.format(Locale.FRENCH, "%.1f", km).removeSuffix(",0") + " km"
        } ?: TIME.find(item)?.groupValues?.get(1)?.let(FitnessParser::seconds)?.let(::duration)
            ?: LOAD.find(item)?.groupValues?.get(1)?.let { "charge $it" }
            ?: item
    }

    /** En-tête d'un jour : « Aujourd'hui · vendredi 16 oct. », « Demain · … », sinon « Samedi 24 oct. ». */
    fun dayLabel(date: LocalDate, today: LocalDate): String {
        val text = date.format(DAY)
        return when (ChronoUnit.DAYS.between(today, date)) {
            0L -> "Aujourd'hui · $text"
            1L -> "Demain · $text"
            else -> text.replaceFirstChar { it.uppercase() }
        }
    }

    data class Day(val date: LocalDate, val rows: List<PlanRow>)

    /** Semaine (du lundi) : séances, durée estimée totale. */
    data class Week(val start: LocalDate, val days: List<Day>) {
        val sessions: Int get() = days.sumOf { it.rows.size }
        val seconds: Int get() = days.sumOf { d -> d.rows.sumOf { KeyWeather.estimatedSeconds(it) ?: 0 } }

        /** Charge COROS prévue (somme des « Load » des séances) ; 0 si COROS n'en donne pas. */
        val load: Int get() = days.sumOf { d -> d.rows.sumOf { load(it) ?: 0 } }
    }

    /** Charge COROS prévue d'une séance (« Load: 49 TL ») ; null si absente. */
    fun load(row: PlanRow): Int? = row.details.split(" · ").firstNotNullOfOrNull { LOAD.find(it.trim())?.groupValues?.get(1)?.toIntOrNull() }

    /** Distance prévue par COROS (« Distance: 7.43 km ») ; null si absente. */
    fun km(row: PlanRow): Double? = row.details.split(" · ").firstNotNullOfOrNull { DISTANCE.find(it.trim())?.groupValues?.get(1)?.toDoubleOrNull() }

    /** « +35 % » face à la semaine précédente ; null sans charge des deux côtés. */
    fun loadChange(week: Week, previous: Week?): String? {
        val before = previous?.load?.takeIf { it > 0 } ?: return null
        if (week.load <= 0) return null
        val pct = ((week.load - before) * 100.0 / before).roundToInt()
        return (if (pct > 0) "+" else if (pct < 0) "−" else "±") + "${kotlin.math.abs(pct)} %"
    }

    /** Séances datées, regroupées par semaine puis par jour, dans l'ordre du calendrier. */
    fun weeks(rows: List<PlanRow>): List<Week> = rows
        .mapNotNull { r -> r.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { it to r } }
        .groupBy({ it.first }, { it.second })
        .toSortedMap()
        .map { (date, list) -> Day(date, list) }
        .groupBy { DashboardStats.weekStart(it.date) }
        .map { (start, days) -> Week(start, days) }

    /** « Semaine du 19 oct. · 5 séances · 6 h 10 ». */
    fun weekLabel(week: Week, today: LocalDate): String {
        val head = if (week.start == DashboardStats.weekStart(today)) "Cette semaine" else "Semaine du ${week.start.format(SHORT)}"
        val sessions = if (week.sessions > 1) "${week.sessions} séances" else "1 séance"
        return listOfNotNull(head, sessions, week.seconds.takeIf { it > 0 }?.let(::duration)).joinToString(" · ")
    }
}
