package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TrajectoryTest {
    private val today = LocalDate.of(2026, 10, 15)
    private val text = """
        Fitness Assessment Overview
        ========================

        VO2max: 55
        Running Level: 86
        Threshold Pace: 4:10 /km
        5 km Prediction: 19:59
        10 km Prediction: 41:24
        Half Marathon Prediction: 1:32:48
        Marathon Prediction: 3:23:34
    """.trimIndent()

    @Test
    fun `predictions COROS lues`() {
        val p = FitnessParser.parse(text, today)!!
        assertEquals(19 * 60 + 59, p.fiveKSec)
        assertEquals(41 * 60 + 24, p.tenKSec)
        assertEquals(3600 + 32 * 60 + 48, p.halfSec)
        assertEquals(3 * 3600 + 23 * 60 + 34, p.marathonSec)
        assertEquals(55, p.vo2max)
        assertEquals("4:10", p.thresholdPace)
        assertNull(FitnessParser.parse("rien", today))
    }

    private fun pred(daysAgo: Long, tenK: Int) = RacePredictionEntity(today.minusDays(daysAgo).toString(), tenKSec = tenK)

    @Test
    fun `sans course A ou B, la prediction 10 km reste suivie`() {
        val predictions = listOf(pred(28, 2520), pred(7, 2496), pred(0, 2484))
        // Course à allure imposée en C : pas de trajectoire vers elle.
        val paced = RaceEntity(name = "Cros de Sants 10 km", date = today.plusDays(1).toString(), distanceKm = 10.0, priority = "C", goal = "44:00")
        assertNull(Trajectory.compute(predictions, listOf(paced), today))
        val t = Trajectory.trend(predictions, Trajectory.DEFAULT_STANDARD)!!
        assertEquals(2484, t.current)
        assertEquals(-12, t.change7)
        assertEquals(-36, t.change28)
        assertEquals("Prédiction 41:24\n−0:12 en 7 j · −0:36 en 4 sem.", Trajectory.lines(t))
        assertEquals("Prédiction COROS 10 km : 41:24 (−0:12 en 7 j · −0:36 en 4 sem.).", Trajectory.describe(t))
        assertNull(Trajectory.trend(emptyList(), Trajectory.DEFAULT_STANDARD))
    }

    @Test
    fun `en retard sur l'objectif, gain par semaine`() {
        val races = listOf(
            RaceEntity(name = "Sortie C", date = "2026-11-01", distanceKm = 10.0, priority = "C"),
            RaceEntity(name = "10 km de Barcelone", date = "2026-12-13", distanceKm = 10.0, priority = "A", goal = "sub 40"),
        )
        val r = Trajectory.compute(listOf(pred(28, 2520), pred(7, 2500), pred(0, 2484)), races, today)!!
        assertEquals("10 km de Barcelone", r.race.name)
        assertEquals(2484, r.current)
        assertEquals(-16, r.change7)
        assertEquals(-36, r.change28)
        assertEquals(Trajectory.Status.BEHIND, r.status)
        assertEquals(10, r.perWeek) // 84 s à gagner en 8,3 semaines
        assertTrue(Trajectory.describe(r), Trajectory.describe(r).contains("encore 1:24 à gagner"))
        // Écran Suivi : lignes courtes.
        val lines = Trajectory.lines(r).lines()
        assertEquals("En retard", lines[0])
        assertEquals("Prédiction 41:24 · objectif 40:00", lines[1])
        assertEquals("−0:16 en 7 j · −0:36 en 4 sem.", lines[2])
        assertTrue(lines[3], lines[3].startsWith("≈ 10 s à gagner par semaine d'ici le "))
    }

    @Test
    fun `en avance ou sans objectif`() {
        val ahead = Trajectory.compute(
            listOf(pred(0, 2380)),
            listOf(RaceEntity(name = "Sants", date = "2026-10-18", distanceKm = 10.0, priority = "A", goal = "40:00")),
            today,
        )!!
        assertEquals(Trajectory.Status.AHEAD, ahead.status)
        val noGoal = Trajectory.compute(listOf(pred(0, 2484)), listOf(RaceEntity(name = "Sants", date = "2026-10-18", distanceKm = 10.0, priority = "B")), today)!!
        assertEquals(Trajectory.Status.NO_GOAL, noGoal.status)
        assertNull(Trajectory.compute(listOf(pred(0, 2484)), emptyList(), today))
    }
}
