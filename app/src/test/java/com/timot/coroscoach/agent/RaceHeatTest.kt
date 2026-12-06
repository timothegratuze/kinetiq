package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.weather.Daily
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.Hourly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RaceHeatTest {
    private val today = LocalDate.of(2026, 8, 10)

    /** 5 km du 19/07 en 21:30, couru par 26 °C et 74 % d'humidité. */
    private val hot = RaceEntity(id = 1, name = "Cursa d'estiu", date = "2026-07-19", distanceKm = 5.0, priority = RacePriority.B, officialSeconds = 1290)

    private fun forecast(date: String, temp: (Int) -> Double, humidity: Int): Forecast {
        val hours = (0..23).map { "${date}T%02d:00".format(it) }
        return Forecast(
            Daily(
                time = listOf(date), tMax = listOf(28.0), tMin = listOf(20.0), feelsMax = listOf(30.0), rain = listOf(0.0),
                rainProb = listOf(0), wind = listOf(5.0), gusts = listOf(10.0), windDir = listOf(0), uv = listOf(7.0), humidity = listOf(humidity),
            ),
            Hourly(
                time = hours, temp = (0..23).map(temp), feels = (0..23).map(temp), humidity = hours.map { humidity }, rainProb = hours.map { 0 },
                wind = hours.map { 5.0 }, gusts = hours.map { 10.0 }, windDir = hours.map { 0 },
            ),
        )
    }

    @Test
    fun `chaleur pendant la course, departs suppose a 9 h`() {
        // 26,1 °C à 9 h, bien plus chaud l'après-midi : seule l'heure de course compte (21:30, une heure entamée).
        val f = forecast("2026-07-19", { h -> if (h == 9) 26.1 else 35.0 }, 74)
        val pct = RaceHeat.pct(hot, f)!!
        assertEquals(HeatPace.of(26.1, 74)!!.pct, pct, 0.0)
        assertTrue(pct >= 4.0)
        // Jour absent de la prévision : pas d'évaluation.
        assertNull(RaceHeat.pct(hot.copy(date = "2026-07-20"), f))
        // Par temps frais : aucune correction.
        assertEquals(0.0, RaceHeat.pct(hot, forecast("2026-07-19", { 12.0 }, 70))!!, 0.0)
    }

    @Test
    fun `temps equivalent au frais`() {
        assertEquals(1234, RaceHeat.neutral(1290, 4.5))
        assertEquals(1290, RaceHeat.neutral(1290, 0.0))
        assertEquals(1290, RaceHeat.neutral(1290, null))
        assertEquals(" (≈ 20:34 au frais : chaleur +4,5 %)", RaceHeat.note(1290, 4.5))
        assertEquals(" (≈ 21:05 au frais : chaleur +2 %)", RaceHeat.note(1290, 2.0))
        assertEquals("", RaceHeat.note(1290, 0.0))
    }

    @Test
    fun `courses a evaluer`() {
        val races = listOf(
            hot,
            hot.copy(id = 2, resultHeatPct = 0.0),
            hot.copy(id = 3, date = "2026-04-26"),
            hot.copy(id = 4, date = "2026-08-20"),
            hot.copy(id = 5, officialSeconds = null),
            hot.copy(id = 6, name = "MurTrail Llarga", sport = "trail"),
            hot.copy(id = 7, dismissed = true),
        )
        assertEquals(listOf(1L), RaceHeat.pending(races, today).map { it.id })
    }

    @Test
    fun `allures de reference et predictions sur le temps au frais`() {
        val heated = hot.copy(resultHeatPct = 4.5)
        val set = PaceCalibration.calibrate(listOf(heated), emptyList(), null, null, today)!!
        assertEquals(PaceCalibration.thresholdFrom(1234, 5.0, GoalSuggestion.RIEGEL), set.thresholdSec)
        assertEquals("Cursa d'estiu du 19/07 : 5 km en 21:30 (≈ 20:34 au frais : chaleur +4,5 %)", set.reference)

        val report = PredictionCheck.compute(listOf(heated), listOf(RacePredictionEntity("2026-07-18", fiveKSec = 1230)))
        val entry = report.entries.single()
        assertEquals(1290, entry.result)
        assertEquals((1234 - 1230) / 1230.0, entry.predictionGap!!, 1e-9)
        assertTrue(PredictionCheck.line(entry), "21:30 (≈ 20:34 au frais" in PredictionCheck.line(entry))
    }
}
