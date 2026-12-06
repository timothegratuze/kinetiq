package com.timot.coroscoach.weather

import com.timot.coroscoach.data.SettingsRepository
import com.timot.coroscoach.data.runCatchingCancellable
import java.time.LocalDate

/** Ce dont le coach a besoin côté météo (interface pour pouvoir la simuler en test). */
interface WeatherTool {
    /** Résumé court (aujourd'hui + 2 jours) pour le prompt système ; null si indisponible. */
    suspend fun summary(): String?

    /** Prévisions jusqu'à 16 j ; détail horaire si [date] est fourni. [location] = autre lieu que celui des réglages. */
    suspend fun forecast(location: String?, days: Int, date: String?, fromHour: Int?, toHour: Int?): String

    /** Météo du jour au lieu des réglages, pour la notification du matin ; null si indisponible. */
    suspend fun today(): MorningWeather? = null
}

class OpenMeteoWeatherTool(
    private val service: WeatherService,
    private val settings: SettingsRepository,
) : WeatherTool {

    private suspend fun defaultPlace(): WeatherPlace {
        val s = settings.current()
        return WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude)
    }

    override suspend fun today(): MorningWeather? = runCatchingCancellable {
        val place = defaultPlace()
        WeatherFormat.morning(service.forecast(place, 1), LocalDate.now(), place.name)
    }.getOrNull()

    override suspend fun summary(): String? = runCatchingCancellable {
        val place = defaultPlace()
        "${place.name} :\n" + WeatherFormat.daily(service.forecast(place, 3), LocalDate.now(), 3)
    }.getOrNull()

    override suspend fun forecast(location: String?, days: Int, date: String?, fromHour: Int?, toHour: Int?): String {
        val place = location?.takeIf { it.isNotBlank() }?.let { name ->
            service.geocode(name, 1).firstOrNull()?.let { WeatherPlace(it.label(), it.latitude, it.longitude) }
                ?: return "Lieu introuvable : $name."
        } ?: defaultPlace()
        val target = date?.let { runCatchingCancellable { LocalDate.parse(it) }.getOrNull() }
        val today = LocalDate.now()
        val horizon = maxOf(days.coerceIn(1, 16), target?.let { (it.toEpochDay() - today.toEpochDay() + 1).toInt() } ?: 0)
        if (horizon > 16) return "Prévisions disponibles à 16 jours maximum (date demandée : $date)."
        val data = service.forecast(place, horizon)
        return buildString {
            appendLine("Lieu : ${place.name} (Open-Meteo)")
            appendLine(WeatherFormat.daily(data, today, days.coerceIn(1, 16)))
            if (target != null) {
                val from = (fromHour ?: 6).coerceIn(0, 23)
                val to = (toHour ?: 21).coerceIn(from, 23)
                appendLine()
                appendLine("Détail du $target ($from h-$to h) :")
                append(WeatherFormat.hourly(data, target, from, to, step = if (to - from > 8) 2 else 1))
            }
        }.trim()
    }
}
