package com.timot.coroscoach.weather

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Formats Open-Meteo constatés le 14/10/2026 (valeurs d'exemple). */
class WeatherTest {
    private val forecastJson = """
        {"timezone":"Europe/Madrid",
         "daily":{"time":["2026-10-14","2026-10-15"],"temperature_2m_max":[26.3,22.3],"temperature_2m_min":[19.9,18.0],
           "apparent_temperature_max":[28.3,23.8],"precipitation_sum":[0.0,1.2],"precipitation_probability_max":[0,40],
           "wind_speed_10m_max":[13.0,31.6],"wind_gusts_10m_max":[21.2,52.0],"wind_direction_10m_dominant":[15,250],
           "uv_index_max":[4.35,4.25],"relative_humidity_2m_mean":[78,83]},
         "hourly":{"time":["2026-10-14T06:00","2026-10-14T07:00","2026-10-14T08:00","2026-10-15T06:00"],
           "temperature_2m":[20.2,20.2,20.1,17.0],"apparent_temperature":[21.8,21.7,21.4,16.0],
           "relative_humidity_2m":[85,83,82,90],"precipitation_probability":[0,0,0,30],
           "wind_speed_10m":[7.7,7.9,7.9,20.0],"wind_gusts_10m":[11.9,12.2,12.6,35.0],"wind_direction_10m":[311,313,313,250]}}
    """.trimIndent()

    private fun service(counter: IntArray = IntArray(1)) = WeatherService(
        HttpClient(
            MockEngine { request ->
                counter[0]++
                val body = if (request.url.host.startsWith("geocoding")) {
                    """{"results":[{"name":"Gérone","latitude":41.98,"longitude":2.82,"country":"Espagne","admin1":"Catalogne"}]}"""
                } else {
                    forecastJson
                }
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            },
        ),
    )

    @Test
    fun `resume journalier compact`() = runBlocking {
        val data = service().forecast(WeatherPlace("Barcelone", 41.39, 2.16), 2)
        val lines = WeatherFormat.daily(data).lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("mer 14/10 : 20-26 °C (ressenti 28), humidité 78 %"))
        assertTrue(lines[1], lines[1].contains("vent O 32 km/h rafales 52"))
    }

    @Test
    fun `detail horaire sur un creneau`() = runBlocking {
        val data = service().forecast(WeatherPlace("Barcelone", 41.39, 2.16), 2)
        val text = WeatherFormat.hourly(data, LocalDate.of(2026, 10, 14), 6, 7)
        assertEquals(2, text.lines().size)
        assertTrue(text, text.startsWith("06:00 : 20 °C (ressenti 22), humidité 85 %"))
        assertTrue(text, text.contains("vent NO 8 km/h"))
    }

    @Test
    fun `cache une heure par lieu`() = runBlocking {
        val calls = IntArray(1)
        val s = service(calls)
        val place = WeatherPlace("Barcelone", 41.39, 2.16)
        s.forecast(place, 3)
        s.forecast(place, 3)
        assertEquals(1, calls[0])
        s.forecast(WeatherPlace("Gérone", 41.98, 2.82), 3)
        assertEquals(2, calls[0])
    }

    @Test
    fun `geocodage`() = runBlocking {
        val result = service().geocode("Gérone").single()
        assertEquals("Gérone, Catalogne, Espagne", result.label())
    }

    @Test
    fun `points cardinaux`() {
        assertEquals("N", WeatherFormat.direction(5))
        assertEquals("NE", WeatherFormat.direction(40))
        assertEquals("SO", WeatherFormat.direction(225))
        assertEquals("N", WeatherFormat.direction(350))
    }

    @Test
    fun `meteo du matin, temperatures et pluie`() = runBlocking {
        val data = service().forecast(WeatherPlace("Barcelone", 41.39, 2.16), 2)
        val dry = WeatherFormat.morning(data, LocalDate.of(2026, 10, 14), "Barcelone")!!
        assertEquals("20–26 °C · pas de pluie", dry.short)
        assertEquals("Météo Barcelone : 20 à 26 °C (ressenti 28). Pas de pluie prévue.", dry.long)
        val showers = WeatherFormat.morning(data, LocalDate.of(2026, 10, 15), "Barcelone")!!
        assertEquals("18–22 °C · pluie possible 40 %", showers.short)
        assertTrue(showers.long, showers.long.startsWith("Météo Barcelone : 18 à 22 °C (ressenti 24). Pluie possible (jusqu'à 40 %"))
        assertEquals(null, WeatherFormat.morning(data, LocalDate.of(2026, 10, 20), "Barcelone"))
    }

    @Test
    fun `creneau de pluie dans la journee`() {
        val hours = (0..23).map { "2026-10-16T%02d:00".format(it) }
        val prob = (0..23).map { if (it in 15..17) 70 else 10 }
        val forecast = Forecast(
            Daily(
                time = listOf("2026-10-16"), tMax = listOf(19.4), tMin = listOf(12.6), feelsMax = listOf(18.0), rain = listOf(4.0),
                rainProb = listOf(70), wind = listOf(10.0), gusts = listOf(20.0), windDir = listOf(200), uv = listOf(2.0), humidity = listOf(80),
            ),
            Hourly(
                time = hours, temp = hours.map { 15.0 }, feels = hours.map { 15.0 }, humidity = hours.map { 80 }, rainProb = prob,
                wind = hours.map { 10.0 }, gusts = hours.map { 20.0 }, windDir = hours.map { 200 },
            ),
        )
        val w = WeatherFormat.morning(forecast, LocalDate.of(2026, 10, 16), "Barcelone")!!
        assertEquals("13–19 °C · pluie probable 70 %", w.short)
        assertTrue(w.long, w.long.contains("Pluie probable de 15 h à 18 h (jusqu'à 70 %"))
    }
}
