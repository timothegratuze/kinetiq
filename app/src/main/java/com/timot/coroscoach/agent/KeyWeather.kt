package com.timot.coroscoach.agent

import com.timot.coroscoach.weather.Forecast
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Météo la veille d'une séance clé (course ou vélo) : chaleur, vent ou pluie sur le créneau habituel, allures corrigées
 * de la chaleur ([HeatPace], course à pied) et meilleur créneau repéré le jour même ou le lendemain. Règles locales ;
 * le coach n'est appelé que si l'athlète le demande.
 */
object KeyWeather {
    enum class Sport { RUN, BIKE }

    /** Ressenti à partir duquel une séance clé souffre de la chaleur. */
    const val HEAT_FEELS = 27.0

    /** Probabilité de pluie retenue (sur une heure du créneau). */
    const val RAIN_PROB = 60

    fun gustLimit(sport: Sport) = if (sport == Sport.BIKE) 40.0 else 50.0

    fun windLimit(sport: Sport) = if (sport == Sport.BIKE) 30.0 else 40.0

    private val BIKE = Regex("""\b(v[ée]lo|bike|cycl\w*|ride|home ?trainer|ht|zwift)\b""", RegexOption.IGNORE_CASE)
    private val OTHER = Regex("""\b(muscu\w*|strength|renfo\w*|gainage|padel|natation|swim\w*|yoga|mobilit\w*|whole body|corps)\b""", RegexOption.IGNORE_CASE)
    private val ESTIMATED = Regex("""Estimated Time:\s*([\d:]+)""")

    /** Sport d'une séance prévue (null : ni course ni vélo). */
    fun sport(title: String): Sport? = when {
        OTHER.containsMatchIn(title) -> null
        BIKE.containsMatchIn(title) -> Sport.BIKE
        else -> Sport.RUN
    }

    /** Durée estimée par COROS (« Estimated Time: 1:45:00 »), en secondes. */
    fun estimatedSeconds(row: PlanRow): Int? = ESTIMATED.find(row.details)?.groupValues?.get(1)?.let(FitnessParser::seconds)

    data class Planned(val row: PlanRow, val date: LocalDate, val sport: Sport, val hours: Int)

    /** Séances clés course/vélo prévues le [date]. */
    fun keySessions(plan: List<PlanRow>, date: LocalDate): List<Planned> = plan.filter { it.isoDate == date.toString() }.mapNotNull { row ->
        val sport = sport(row.title) ?: return@mapNotNull null
        val seconds = estimatedSeconds(row)
        if (!KeySession.matches(row.title, seconds, runOrBike = true)) return@mapNotNull null
        val hours = ceil((seconds ?: if (sport == Sport.BIKE) 5400 else 3600) / 3600.0).toInt().coerceIn(1, 6)
        Planned(row, date, sport, hours)
    }

    data class Hour(val hour: Int, val temp: Double?, val feels: Double?, val rainProb: Int?, val wind: Double?, val gusts: Double?, val humidity: Int? = null)

    fun hours(forecast: Forecast, date: LocalDate): Map<Int, Hour> {
        val h = forecast.hourly
        val prefix = date.toString()
        return h.time.indices.filter { h.time[it].startsWith(prefix) }.associate { i ->
            val hour = h.time[i].substringAfter('T').substringBefore(':').toInt()
            hour to Hour(hour, h.temp.getOrNull(i), h.feels.getOrNull(i), h.rainProb.getOrNull(i), h.wind.getOrNull(i), h.gusts.getOrNull(i), h.humidity.getOrNull(i))
        }
    }

    /** [heat] : correction d'allure due à la chaleur (course à pied), null à vélo ou sans humidité prévue. */
    data class Slot(val date: LocalDate, val start: Int, val hours: Int, val issues: List<String>, val conditions: String, val heat: HeatPace.Adjustment? = null)

    /** Créneau [start, start + hours[ ; null si les prévisions ne le couvrent pas. */
    fun slot(byHour: Map<Int, Hour>, date: LocalDate, start: Int, hours: Int, sport: Sport): Slot? {
        val slice = (start until start + hours).map { byHour[it] ?: return null }
        val feels = slice.mapNotNull { it.feels ?: it.temp }.maxOrNull()
        val probs = slice.mapNotNull { it.rainProb }
        val gusts = slice.mapNotNull { it.gusts }.maxOrNull()
        val wind = slice.mapNotNull { it.wind }.maxOrNull()
        val heat = if (sport == Sport.RUN) HeatPace.of(slice) else null
        val issues = buildList {
            when {
                feels != null && feels >= HEAT_FEELS -> add("chaleur (ressenti jusqu'à ${feels.roundToInt()} °C)")
                heat != null && (heat.tooHot || heat.pct >= HeatPace.ISSUE_PCT) -> add("chaleur humide (point de rosée ${heat.dewPointC.roundToInt()} °C)")
            }
            val wet = probs.count { it >= RAIN_PROB }
            if (probs.isNotEmpty() && (probs.max() >= 80 || wet * 2 >= probs.size && wet > 0)) add("pluie probable (${probs.max()} %)")
            if (gusts != null && gusts >= gustLimit(sport) || wind != null && wind >= windLimit(sport)) {
                add("vent fort (" + listOfNotNull(wind?.let { "${it.roundToInt()} km/h" }, gusts?.let { "rafales ${it.roundToInt()}" }).joinToString(", ") + ")")
            }
        }
        val temps = slice.mapNotNull { it.temp }
        val conditions = listOfNotNull(
            temps.takeIf { it.isNotEmpty() }?.let { t -> if (t.min().roundToInt() == t.max().roundToInt()) "${t.max().roundToInt()} °C" else "${t.min().roundToInt()}–${t.max().roundToInt()} °C" },
            wind?.let { "vent ${it.roundToInt()} km/h" },
            probs.takeIf { it.isNotEmpty() }?.let { "pluie ${it.max()} %" },
        ).joinToString(", ")
        return Slot(date, start, hours, issues, conditions, heat)
    }

    /** Heure habituelle de début : week-end ou semaine (réglages). */
    fun usualStart(date: LocalDate, weekdayHour: Int, weekendHour: Int): Int =
        if (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) weekendHour else weekdayHour

    /**
     * Meilleur créneau sans gêne, de 6 h à 21 h : le jour prévu d'abord, au plus près de l'heure habituelle,
     * puis le lendemain. Null si aucun.
     */
    fun bestSlot(forecast: Forecast, planned: Planned, preferred: (LocalDate) -> Int): Slot? =
        listOf(planned.date, planned.date.plusDays(1)).firstNotNullOfOrNull { day ->
            val byHour = hours(forecast, day)
            (6..(22 - planned.hours)).mapNotNull { slot(byHour, day, it, planned.hours, planned.sport) }
                .filter { it.issues.isEmpty() }
                .minByOrNull { abs(it.start - preferred(day)) }
        }

    /** [threshold] : allure au seuil (s/km), repère de la correction de chaleur quand le titre ne donne pas d'allure. */
    data class Warning(val planned: Planned, val usual: Slot, val best: Slot?, val threshold: Int? = null) {
        val key: String get() = "weather:${planned.date}:${planned.row.title}"
    }

    fun warnings(forecast: Forecast, plan: List<PlanRow>, date: LocalDate, weekdayHour: Int, weekendHour: Int, threshold: Int? = null): List<Warning> {
        val preferred = { d: LocalDate -> usualStart(d, weekdayHour, weekendHour) }
        val byHour = hours(forecast, date)
        return keySessions(plan, date).mapNotNull { planned ->
            val start = preferred(date).coerceAtMost(23 - planned.hours)
            val usual = slot(byHour, date, start, planned.hours, planned.sport) ?: return@mapNotNull null
            if (usual.issues.isEmpty()) null else Warning(planned, usual, bestSlot(forecast, planned, preferred), threshold)
        }
    }

    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)

    fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today.minusDays(1) -> "hier"
        today -> "aujourd'hui"
        today.plusDays(1) -> "demain"
        today.plusDays(2) -> "après-demain"
        else -> date.format(DAY)
    }

    fun window(slot: Slot) = "${slot.start}–${slot.start + slot.hours} h"

    /** Correction de chaleur du créneau habituel : allures du titre, sinon celle du seuil. */
    fun heatAdvice(w: Warning): String? {
        val heat = w.usual.heat?.takeIf { it.shown } ?: return null
        val paces = HeatPace.paces(w.planned.row.title)
        return if (paces.isNotEmpty()) HeatPace.advice(heat, paces) else HeatPace.advice(heat, listOfNotNull(w.threshold), "au seuil")
    }

    /** Texte de la notification : séance, gêne prévue, allures corrigées de la chaleur, meilleur créneau. */
    fun describe(w: Warning, today: LocalDate): String = buildString {
        append("« ${w.planned.row.title} » vers ${w.usual.start} h : ${w.usual.issues.joinToString(", ")}.")
        heatAdvice(w)?.let { append(" À cette heure, ${it}.") }
        if (w.best != null) {
            append(" Meilleur créneau : ${dayLabel(w.best.date, today)} ${window(w.best)} (${w.best.conditions}).")
        } else {
            append(" Pas de créneau favorable d'ici le lendemain.")
        }
    }

    /** Message prérempli pour le coach (modifiable ; rien n'est envoyé sans validation). */
    fun draft(warnings: List<Warning>, today: LocalDate): String = buildString {
        appendLine("Météo défavorable pour ma séance clé :")
        warnings.forEach { w ->
            appendLine("- ${dayLabel(w.planned.date, today)} (${w.planned.date.format(DAY)}) : ${describe(w, today)}")
        }
        append("Propose-moi une autre heure ou un autre jour, ou une adaptation (allures ralenties, intensité, parcours abrité, home trainer), en préservant l'essentiel.")
    }
}
