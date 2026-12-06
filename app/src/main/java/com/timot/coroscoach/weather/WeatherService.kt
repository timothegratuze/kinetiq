package com.timot.coroscoach.weather

import com.timot.coroscoach.data.retryWhileOffline
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** Lieu de référence pour la météo (réglable). */
data class WeatherPlace(val name: String, val latitude: Double, val longitude: Double)

@Serializable
data class GeoResult(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val country: String? = null,
    val admin1: String? = null,
) {
    fun label(): String = listOfNotNull(name, admin1, country).distinct().joinToString(", ")
}

@Serializable
private data class GeoResponse(val results: List<GeoResult> = emptyList())

@Serializable
data class Daily(
    val time: List<String>,
    @SerialName("temperature_2m_max") val tMax: List<Double?>,
    @SerialName("temperature_2m_min") val tMin: List<Double?>,
    @SerialName("apparent_temperature_max") val feelsMax: List<Double?>,
    @SerialName("precipitation_sum") val rain: List<Double?>,
    @SerialName("precipitation_probability_max") val rainProb: List<Int?>,
    @SerialName("wind_speed_10m_max") val wind: List<Double?>,
    @SerialName("wind_gusts_10m_max") val gusts: List<Double?>,
    @SerialName("wind_direction_10m_dominant") val windDir: List<Int?>,
    @SerialName("uv_index_max") val uv: List<Double?>,
    @SerialName("relative_humidity_2m_mean") val humidity: List<Int?>,
)

@Serializable
data class Hourly(
    val time: List<String>,
    @SerialName("temperature_2m") val temp: List<Double?>,
    @SerialName("apparent_temperature") val feels: List<Double?>,
    @SerialName("relative_humidity_2m") val humidity: List<Int?>,
    @SerialName("precipitation_probability") val rainProb: List<Int?>,
    @SerialName("wind_speed_10m") val wind: List<Double?>,
    @SerialName("wind_gusts_10m") val gusts: List<Double?>,
    @SerialName("wind_direction_10m") val windDir: List<Int?>,
)

@Serializable
data class Forecast(val daily: Daily, val hourly: Hourly)

/** Météo du jour pour la notification du matin : ligne courte (en-tête) et phrase complète. */
data class MorningWeather(val short: String, val long: String)

/**
 * Open-Meteo (gratuit, sans clé) : géocodage et prévisions jusqu'à 16 jours.
 * Cache mémoire d'une heure par lieu pour ne pas réinterroger à chaque tour du coach.
 */
class WeatherService(
    private val http: HttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, Forecast>>()

    suspend fun geocode(name: String, count: Int = 5): List<GeoResult> {
        val response = retryWhileOffline(30_000) {
            http.get("https://geocoding-api.open-meteo.com/v1/search") {
                parameter("name", name)
                parameter("count", count)
                parameter("language", "fr")
                parameter("format", "json")
            }
        }
        check(response.status.isSuccess()) { "Géocodage indisponible (${response.status.value})" }
        return json.decodeFromString(GeoResponse.serializer(), response.bodyAsText()).results
    }

    /** [pastDays] : heures passées en plus (92 jours au plus), dans la même réponse. */
    suspend fun forecast(place: WeatherPlace, days: Int = 7, pastDays: Int = 0): Forecast {
        val forecastDays = days.coerceIn(1, 16)
        val past = pastDays.coerceIn(0, 92)
        val key = "%.3f,%.3f,%d,%d".format(Locale.US, place.latitude, place.longitude, forecastDays, past)
        cache[key]?.let { (at, data) -> if (clock() - at < CACHE_MS) return data }
        val response = retryWhileOffline(30_000) {
            http.get("https://api.open-meteo.com/v1/forecast") {
                parameter("latitude", place.latitude)
                parameter("longitude", place.longitude)
                parameter("daily", DAILY)
                parameter("hourly", HOURLY)
                parameter("timezone", "auto")
                parameter("forecast_days", forecastDays)
                if (past > 0) parameter("past_days", past)
                parameter("wind_speed_unit", "kmh")
            }
        }
        check(response.status.isSuccess()) { "Météo indisponible (${response.status.value})" }
        val data = json.decodeFromString(Forecast.serializer(), response.bodyAsText())
        cache[key] = clock() to data
        return data
    }

    companion object {
        const val CACHE_MS = 60 * 60_000L
        private const val DAILY = "temperature_2m_max,temperature_2m_min,apparent_temperature_max,precipitation_sum," +
            "precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,uv_index_max,relative_humidity_2m_mean"
        private const val HOURLY = "temperature_2m,apparent_temperature,relative_humidity_2m,precipitation_probability," +
            "wind_speed_10m,wind_gusts_10m,wind_direction_10m"
    }
}

/** Mise en forme compacte pour le LLM (peu de tokens, unités explicites). */
object WeatherFormat {
    private val DAYS = listOf("lun", "mar", "mer", "jeu", "ven", "sam", "dim")

    fun direction(deg: Int?): String {
        if (deg == null) return "?"
        val names = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        return names[((deg % 360 + 22.5) / 45).toInt() % 8]
    }

    private fun Double?.r() = this?.roundToInt()?.toString() ?: "?"

    /** Une ligne par jour : « mer 14/10 : 20-26 °C (ressenti 28), humidité 78 %, pluie 0 mm (0 %), vent N 13 km/h rafales 21, UV 4 ». */
    fun daily(forecast: Forecast, from: LocalDate? = null, days: Int = forecast.daily.time.size): String {
        val d = forecast.daily
        return d.time.indices
            .filter { from == null || d.time[it] >= from.toString() }
            .take(days)
            .joinToString("\n") { i ->
                val date = LocalDate.parse(d.time[i])
                val label = "${DAYS[date.dayOfWeek.value - 1]} ${"%02d/%02d".format(Locale.FRENCH, date.dayOfMonth, date.monthValue)}"
                "$label : ${d.tMin.getOrNull(i).r()}-${d.tMax.getOrNull(i).r()} °C (ressenti ${d.feelsMax.getOrNull(i).r()})" +
                    ", humidité ${d.humidity.getOrNull(i) ?: "?"} %" +
                    ", pluie ${d.rain.getOrNull(i)?.let { "%.1f".format(Locale.FRENCH, it) } ?: "?"} mm (${d.rainProb.getOrNull(i) ?: "?"} %)" +
                    ", vent ${direction(d.windDir.getOrNull(i))} ${d.wind.getOrNull(i).r()} km/h rafales ${d.gusts.getOrNull(i).r()}" +
                    ", UV ${d.uv.getOrNull(i).r()}"
            }
    }

    /**
     * Météo de la notification du matin : températures du jour et risque de pluie (6 h-22 h).
     * [short] pour l'en-tête de la notification, [long] pour le texte déplié.
     */
    fun morning(forecast: Forecast, date: LocalDate, place: String): MorningWeather? {
        val d = forecast.daily
        val i = d.time.indexOf(date.toString()).takeIf { it >= 0 } ?: return null
        val min = d.tMin.getOrNull(i)?.roundToInt() ?: return null
        val max = d.tMax.getOrNull(i)?.roundToInt() ?: return null
        val feels = d.feelsMax.getOrNull(i)?.roundToInt()
        val h = forecast.hourly
        val wet = h.time.indices.mapNotNull { k ->
            val t = h.time[k]
            val hour = t.substringAfter('T').substringBefore(':').toIntOrNull() ?: return@mapNotNull null
            val prob = h.rainProb.getOrNull(k) ?: return@mapNotNull null
            if (t.startsWith(date.toString()) && hour in 6..22 && prob >= RAIN_HOUR_PROB) hour to prob else null
        }
        val peak = maxOf(d.rainProb.getOrNull(i) ?: 0, wet.maxOfOrNull { it.second } ?: 0)
        val mm = d.rain.getOrNull(i) ?: 0.0
        val temps = "$min–$max °C"
        val rain = when {
            peak < 20 && mm < 0.2 -> null
            peak >= 50 -> "pluie probable"
            else -> "pluie possible"
        }
        val window = wet.takeIf { it.isNotEmpty() }?.let { w ->
            val first = w.first().first
            val last = w.last().first
            if (first == last) "vers $first h" else "de $first h à ${last + 1} h"
        }
        val short = temps + " · " + (rain?.let { "$it $peak %" } ?: "pas de pluie")
        val long = buildString {
            append("Météo $place : $min à $max °C")
            if (feels != null && feels > max) append(" (ressenti $feels)")
            append(". ")
            if (rain == null) {
                append("Pas de pluie prévue.")
            } else {
                append(rain.replaceFirstChar { it.uppercase() })
                window?.let { append(" $it") }
                append(" (jusqu'à $peak %")
                if (mm >= 0.2) append(", ${"%.1f".format(Locale.FRENCH, mm)} mm")
                append(").")
            }
        }
        return MorningWeather(short, long)
    }

    /** Heure comptée comme pluvieuse au-delà de cette probabilité. */
    private const val RAIN_HOUR_PROB = 40

    /** Détail heure par heure d'une journée sur un créneau (ex. 6-10 h). */
    fun hourly(forecast: Forecast, date: LocalDate, fromHour: Int, toHour: Int, step: Int = 1): String {
        val h = forecast.hourly
        val prefix = date.toString()
        val lines = h.time.indices.filter { i ->
            val t = h.time[i]
            val hour = t.substringAfter('T').substringBefore(':').toIntOrNull() ?: -1
            t.startsWith(prefix) && hour in fromHour..toHour && (hour - fromHour) % step.coerceAtLeast(1) == 0
        }.map { i ->
            "${h.time[i].substringAfter('T')} : ${h.temp.getOrNull(i).r()} °C (ressenti ${h.feels.getOrNull(i).r()}), " +
                "humidité ${h.humidity.getOrNull(i) ?: "?"} %, pluie ${h.rainProb.getOrNull(i) ?: "?"} %, " +
                "vent ${direction(h.windDir.getOrNull(i))} ${h.wind.getOrNull(i).r()} km/h rafales ${h.gusts.getOrNull(i).r()}"
        }
        return lines.joinToString("\n").ifEmpty { "Pas de données horaires pour $date." }
    }
}
