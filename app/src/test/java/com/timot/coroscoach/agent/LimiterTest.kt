package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LimiterTest {
    private val today = LocalDate.of(2026, 10, 20)
    private val cursa = RaceEntity(id = 1, name = "Cursa", date = "2026-11-15", distanceKm = 10.0, priority = "A", goal = "43:00")
    private val predictions = listOf(RacePredictionEntity("2026-09-01", thresholdPace = "4:20"))

    private fun lap(m: Double, pace: Double) = LapAnalysis.Lap(m, m / 1000 * pace, pace, null, 150, null, null, null, null, null)

    /** Échauffement, répétitions de 1000 m aux allures [paces] séparées de 400 m trottinés, retour au calme. */
    private fun intervals(paces: List<Double>, distances: List<Double> = paces.map { 1000.0 }): String {
        val laps = mutableListOf(lap(1000.0, 330.0))
        paces.forEachIndexed { i, p ->
            if (i > 0) laps += lap(400.0, 400.0)
            laps += lap(distances[i], p)
        }
        laps += lap(1000.0, 330.0)
        return LapAnalysis.encode(laps)
    }

    private fun data(vararg sessions: Pair<String, ActivityDetailEntity>): Pair<List<ActivityLogEntity>, List<ActivityDetailEntity>> =
        sessions.map { (title, d) -> ActivityLogEntity(d.labelId, d.date, "Outdoor Run", title, 3000, 10.0) } to sessions.map { it.second }

    private val slowing = listOf(220.0, 222.0, 224.0, 232.0, 236.0, 240.0)

    @Test
    fun `point a travailler pour un 10 km`() {
        val (activities, details) = data(
            "6x1000" to ActivityDetailEntity("1", "2026-10-06", laps = intervals(slowing)),
            "6x1000" to ActivityDetailEntity("2", "2026-10-13", laps = intervals(slowing)),
            "SL" to ActivityDetailEntity("3", "2026-10-11", decouplingPct = 3.0),
            "SL" to ActivityDetailEntity("4", "2026-10-18", decouplingPct = 4.0),
        )
        val a = Limiter.assess(listOf(cursa), activities, details, predictions, today)!!
        assertEquals(listOf(Limiter.Axis.REPEATS, Limiter.Axis.AEROBIC, Limiter.Axis.EASY), a.factors.map { it.axis })
        assertEquals(Limiter.Axis.REPEATS, a.main!!.axis)
        assertEquals("régularité médiane 3,3 % (repère < 3 %), 2e moitié +6,3 % d'allure, sur 2 fractionnés", a.factors[0].text)
        assertEquals(Limiter.Level.GOOD, a.factors[1].level)
        assertEquals("découplage FC / allure médian 3,5 % sur 2 sorties d'au moins 45 min (repère < 5 %)", a.factors[1].text)
        assertEquals(Limiter.Level.WORK, a.factors[2].level) // récupérations et retours au calme seuls en facile
        assertEquals("À travailler pour Cursa : tenue des répétitions.", Limiter.headline(a))
        assertTrue(Limiter.describe(a).endsWith("Point à travailler : tenue des répétitions (première qualité sous son repère)."))
        // Semi : l'endurance passe devant.
        val half = Limiter.assess(listOf(cursa.copy(distanceKm = 21.1)), activities, details, predictions, today)!!
        assertEquals(Limiter.Axis.AEROBIC, half.factors.first().axis)
    }

    @Test
    fun `progressif ou pyramide, pas de defaut de tenue`() {
        val (activities, details) = data(
            "6x1000" to ActivityDetailEntity("1", "2026-10-06", laps = intervals(slowing.reversed())),
            "6x1000" to ActivityDetailEntity("2", "2026-10-13", laps = intervals(slowing.reversed())),
            "Pyramide" to ActivityDetailEntity("3", "2026-10-15", laps = intervals(slowing, listOf(400.0, 800.0, 1200.0, 1200.0, 800.0, 400.0))),
        )
        val a = Limiter.assess(listOf(cursa), activities, details, predictions, today)!!
        assertEquals(Limiter.Level.GOOD, a.factors[0].level)
        assertTrue(a.factors[0].text.endsWith("sur 2 fractionnés")) // la pyramide n'est pas jugée
        assertEquals(Limiter.Level.UNKNOWN, a.factors[1].level)
        // Sans course A ou B à venir : rien.
        assertNull(Limiter.assess(emptyList(), activities, details, predictions, today))
    }
}
