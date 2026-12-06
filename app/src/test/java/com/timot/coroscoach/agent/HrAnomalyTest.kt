package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HrAnomalyTest {
    private object UnavailablePredictor : HrAnomalyPredictor {
        override val isAvailable: Boolean = false
        override val modelInfo: String? = null
        override fun predictHr(input: HrAnomaly.Input): Double? = null
    }

    private class FixedPredictor(private val value: Double) : HrAnomalyPredictor {
        var lastInput: HrAnomaly.Input? = null
        override val isAvailable: Boolean = true
        override val modelInfo: String = "fake-model"
        override fun predictHr(input: HrAnomaly.Input): Double {
            lastInput = input
            return value
        }
    }

    @Test
    fun unavailablePredictorReturnsNull() {
        val input = HrAnomaly.Input(paceMinKm = 5.5, distanceKm = 10.0)
        assertNull(HrAnomaly.assess(input, 150, UnavailablePredictor))

        val act = ActivityLogEntity("r1", "2026-10-10", "Outdoor Run", "Footing", 3000, 10.0, 150)
        assertNull(HrAnomaly.assessActivity(act, listOf(act), predictor = UnavailablePredictor))
    }

    @Test
    fun verdictsMatchThresholdsAndFormatSummary() {
        val input = HrAnomaly.Input(paceMinKm = 5.5, distanceKm = 10.0)
        val predictor = FixedPredictor(150.0)

        val peak = HrAnomaly.assess(input, 143, predictor)!!
        assertEquals(HrAnomaly.Verdict.PEAK_FORM, peak.verdict)
        assertTrue(peak.summary.contains("143 bpm"))

        val normal = HrAnomaly.assess(input, 154, predictor)!!
        assertEquals(HrAnomaly.Verdict.NORMAL, normal.verdict)

        val elevated = HrAnomaly.assess(input, 157, predictor)!!
        assertEquals(HrAnomaly.Verdict.ELEVATED, elevated.verdict)

        val over = HrAnomaly.assess(input, 160, predictor)!!
        assertEquals(HrAnomaly.Verdict.OVERREACHING, over.verdict)
    }

    @Test
    fun assessActivityFiltersAndComputesRollingHistory() {
        val predictor = FixedPredictor(155.0)
        val today = ActivityLogEntity("today", "2026-10-15", "Outdoor Run", "Seuil", 3000, 10.0, 165)
        val history = listOf(
            today,
            // Même jour : ne doit pas compter dans runKm7d / runKm28d (fenêtre strictement antérieure)
            ActivityLogEntity("sameDay", "2026-10-15", "Outdoor Run", "Retour", 1800, 5.0, 140),
            // Dans les 7 jours (2026-10-08 .. 2026-10-14) et dans les 28 jours
            ActivityLogEntity("r7", "2026-10-10", "Outdoor Run", "Footing", 3600, 12.0, 145),
            // Hors 7 jours mais dans les 28 jours (2026-09-17 .. 2026-10-14)
            ActivityLogEntity("r28", "2026-09-20", "Trail Run", "Sortie longue", 5400, 18.0, 152),
            // Hors 28 jours
            ActivityLogEntity("rOld", "2026-09-01", "Outdoor Run", "Ancienne", 3000, 20.0, 150),
            // Vélo ignoré pour le km course
            ActivityLogEntity("bike", "2026-10-12", "Cycling", "Vélo", 3600, 35.0, 130),
            // Muscu il y a 2 jours
            ActivityLogEntity("s1", "2026-10-13", "Strength", "Muscu Jambes", 3600, null, 115),
        )

        val assessment = HrAnomaly.assessActivity(today, history, predictor = predictor)
        assertNotNull(assessment)
        assertEquals(HrAnomaly.Verdict.OVERREACHING, assessment!!.verdict)

        val captured = predictor.lastInput!!
        assertEquals(5.0, captured.paceMinKm, 1e-6)
        assertEquals(10.0, captured.distanceKm, 1e-6)
        assertEquals(12.0, captured.runKm7d, 1e-6)
        assertEquals(30.0, captured.runKm28d, 1e-6)
        assertEquals(2.0, captured.daysSinceLastStrength, 1e-6)
    }

    @Test
    fun assessActivityRejectsIneligibleActivities() {
        val predictor = FixedPredictor(150.0)
        val bike = ActivityLogEntity("b1", "2026-10-10", "Cycling", "Vélo", 3600, 30.0, 135)
        val shortRun = ActivityLogEntity("s1", "2026-10-10", "Outdoor Run", "Sprint", 400, 1.5, 160)
        val noHr = ActivityLogEntity("n1", "2026-10-10", "Outdoor Run", "Sans cardio", 3000, 10.0, null)
        val walkPace = ActivityLogEntity("w1", "2026-10-10", "Outdoor Run", "Marche", 6000, 5.0, 110)

        assertNull(HrAnomaly.assessActivity(bike, emptyList(), predictor = predictor))
        assertNull(HrAnomaly.assessActivity(shortRun, emptyList(), predictor = predictor))
        assertNull(HrAnomaly.assessActivity(noHr, emptyList(), predictor = predictor))
        assertNull(HrAnomaly.assessActivity(walkPace, emptyList(), predictor = predictor))
    }
}
