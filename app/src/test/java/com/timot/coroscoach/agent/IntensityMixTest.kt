package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class IntensityMixTest {
    private fun lap(meters: Double, seconds: Double, adjusted: Double? = null) =
        LapAnalysis.Lap(meters, seconds, if (meters > 0) seconds / meters * 1000 else null, adjusted, null, null, null, null, null, null)

    @Test
    fun `tours classes selon l'allure au seuil`() {
        // Seuil 4:20 (260 s/km) : facile à partir de 5:17 (122 %), dur plus vite que 4:17.
        val laps = listOf(
            lap(2000.0, 640.0), // 5:20 : facile
            lap(2000.0, 560.0), // 4:40 : tempo, modéré
            lap(1000.0, 300.0), // 5:00 : modéré (Z3, sous 122 %)
            lap(1000.0, 250.0), // 4:10 : dur
            lap(1000.0, 250.0),
            lap(10.0, 90.0), // récupération à l'arrêt : ignorée
            lap(1000.0, 280.0, adjusted = 320.0), // côte : 4:40 brut, 5:20 corrigé, facile
        )
        val mix = IntensityMix.of(laps, 260)
        assertEquals(listOf(920.0, 860.0, 500.0), listOf(mix.easySec, mix.moderateSec, mix.hardSec))
        assertEquals(1, mix.runs)
        assertEquals(100, mix.easyPct + mix.moderatePct + mix.hardPct)
    }

    @Test
    fun `seuil en vigueur a la date de la sortie`() {
        val predictions = listOf(
            RacePredictionEntity("2026-10-01", thresholdPace = "4:25"),
            RacePredictionEntity("2026-10-10", thresholdPace = "4:20 /km"),
            RacePredictionEntity("2026-10-12"),
        )
        assertEquals(265, IntensityMix.threshold(predictions, "2026-09-20"))
        assertEquals(265, IntensityMix.threshold(predictions, "2026-10-05"))
        assertEquals(260, IntensityMix.threshold(predictions, "2026-10-15"))
        assertEquals(null, IntensityMix.threshold(emptyList(), "2026-10-15"))
    }

    @Test
    fun `semaines de course a pied seulement, sorties sans tours comptees a part`() {
        val today = LocalDate.of(2026, 10, 16)
        val activities = listOf(
            ActivityLogEntity("r1", "2026-10-13", "Outdoor Run", "EF", 3000),
            ActivityLogEntity("r2", "2026-10-15", "Outdoor Run", "VMA", 3000),
            ActivityLogEntity("b1", "2026-10-14", "Road Bike", "Vélo", 5400),
            ActivityLogEntity("r3", "2026-10-06", "Outdoor Run", "EF", 3000),
        )
        val easy = LapAnalysis.encode(List(10) { lap(1000.0, 320.0) })
        val hard = LapAnalysis.encode(List(4) { lap(1000.0, 320.0) } + List(5) { lap(1000.0, 240.0) })
        val details = listOf(
            ActivityDetailEntity("r1", "2026-10-13", laps = easy),
            ActivityDetailEntity("r2", "2026-10-15", laps = hard),
            ActivityDetailEntity("b1", "2026-10-14", laps = easy),
            ActivityDetailEntity("r3", "2026-10-06"),
        )
        val predictions = listOf(RacePredictionEntity("2026-10-01", thresholdPace = "4:20"))
        val weekly = IntensityMix.weekly(activities, details, predictions, 2, today)
        assertEquals(listOf(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 12)), weekly.map { it.first })
        assertEquals(0.0, weekly[0].second.totalSec, 0.0)
        val week = weekly[1].second
        assertEquals(2, week.runs)
        assertEquals(4480.0 to 1200.0, week.easySec to week.hardSec)
        assertEquals(1, IntensityMix.missing(activities, details, "2026-10-05", today.toString()))
        assertTrue(IntensityMix.verdict(week), IntensityMix.verdict(week).startsWith("79 % du temps en facile, 0 % en modéré, 21 % en dur : dans le repère"))
    }

    @Test
    fun `verdicts`() {
        assertTrue(IntensityMix.verdict(IntensityMix.Mix(easySec = 1800.0)).startsWith("Pas encore assez"))
        assertTrue(IntensityMix.verdict(IntensityMix.Mix(6500.0, 2500.0, 1000.0)).contains("nettement sous le repère"))
        assertTrue(IntensityMix.verdict(IntensityMix.Mix(7200.0, 2000.0, 800.0)).contains("un peu sous le repère"))
        assertTrue(IntensityMix.verdict(IntensityMix.Mix(9500.0, 300.0, 200.0)).contains("presque tout en facile"))
    }
}
