package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.weather.Forecast
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Chaleur le jour d'une course passée, pour ne pas prendre un résultat ralenti par la chaleur pour une baisse de forme :
 * allures de référence ([PaceCalibration]), écart aux prédictions COROS et exposant de Riegel ([PredictionCheck]).
 * Table de Hadley ([HeatPace]) sur la température et le point de rosée moyens pendant la course, au lieu des réglages
 * météo (le lieu de la course n'est pas gardé) et pour un départ supposé à 9 h (l'heure non plus). Heures passées
 * d'Open-Meteo : 92 jours au plus, donc évaluée dans les 90 jours qui suivent la course (tâche du soir).
 */
object RaceHeat {
    const val START_HOUR = 9
    const val MAX_PAST_DAYS = 90

    /** Courses sur route avec un résultat, pas encore évaluées, des [MAX_PAST_DAYS] derniers jours. */
    fun pending(races: List<RaceEntity>, today: LocalDate): List<RaceEntity> = races.filter { r ->
        r.resultHeatPct == null && !r.dismissed && RaceHistory.time(r) != null && GoalSuggestion.isRoadRun(r) &&
            runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { !it.isAfter(today) && !it.isBefore(today.minusDays(MAX_PAST_DAYS.toLong())) } == true
    }

    /** Ralentissement estimé (%, 0 si négligeable) ; null sans heures connues pour ce jour dans [forecast]. */
    fun pct(race: RaceEntity, forecast: Forecast): Double? {
        val date = runCatching { LocalDate.parse(race.date) }.getOrNull() ?: return null
        val seconds = RaceHistory.time(race) ?: return null
        val hours = KeyWeather.hours(forecast, date)
        val span = ceil(seconds / 3600.0).toInt().coerceAtLeast(1)
        return HeatPace.of((START_HOUR until START_HOUR + span).mapNotNull { hours[it] })?.pct
    }

    /** Temps équivalent au frais : [seconds] ÷ (1 + [pct] / 100). */
    fun neutral(seconds: Int, pct: Double?): Int = if (pct == null || pct <= 0) seconds else (seconds / (1 + pct / 100)).roundToInt()

    /** « (≈ 20:35 au frais : chaleur +4,5 %) », vide sans correction. */
    fun note(seconds: Int, pct: Double?): String {
        val neutral = neutral(seconds, pct)
        return if (neutral == seconds) "" else " (≈ ${RaceResults.format(neutral)} au frais : chaleur +${pct!!.fr(1).removeSuffix(",0")} %)"
    }
}
