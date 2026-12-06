package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.weather.Daily
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.Hourly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HrAnomalyTest {
    private object UnavailablePredictor : HrAnomalyPredictor {
        override val isAvailable: Boolean = false
        override val modelInfo: String? = null
        override val sigmaBpm: Double? = null
        override fun predictHr(input: HrAnomaly.Input): Double? = null
    }

    private class FixedPredictor(private val value: Double, override val sigmaBpm: Double? = 8.0) : HrAnomalyPredictor {
        var lastInput: HrAnomaly.Input? = null
        override val isAvailable: Boolean = true
        override val modelInfo: String = "fake-model"
        override fun predictHr(input: HrAnomaly.Input): Double {
            lastInput = input
            return value
        }
    }

    /** Prévision horaire d'un seul jour : température par heure, le reste vide. */
    private fun forecast(date: String, temps: Map<Int, Double>): Forecast {
        val hours = temps.keys.sorted()
        val none = List<Nothing?>(hours.size) { null }
        return Forecast(
            Daily(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
            Hourly(hours.map { "%sT%02d:00".format(date, it) }, hours.map { temps[it] }, none, none, none, none, none, none),
        )
    }

    @Test
    fun unavailablePredictorReturnsNull() {
        val input = HrAnomaly.Input(paceMinKm = 5.5, distanceKm = 10.0)
        assertNull(HrAnomaly.assess(input, 150, UnavailablePredictor))

        val act = ActivityLogEntity("r1", "2026-10-10", "Outdoor Run", "Footing", 3000, 10.0, 150)
        assertNull(HrAnomaly.assessActivity(act, listOf(act), predictor = UnavailablePredictor))
    }

    @Test
    fun verdictsScaleWithModelSigma() {
        val input = HrAnomaly.Input(paceMinKm = 5.5, distanceKm = 10.0)
        // Sigma 8 bpm : élevé à +12 (1,5 sigma), nettement au-dessus à +16 (2 sigma), très bonne efficacité à -12.
        val predictor = FixedPredictor(150.0, sigmaBpm = 8.0)

        val peak = HrAnomaly.assess(input, 138, predictor)!!
        assertEquals(HrAnomaly.Verdict.PEAK_FORM, peak.verdict)
        assertTrue(peak.summary.contains("138 bpm"))
        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 139, predictor)!!.verdict)

        // +7 et +10 bpm : sous 1,5 sigma, donc dans le bruit du modèle.
        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 157, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 160, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 161, predictor)!!.verdict)

        assertEquals(HrAnomaly.Verdict.ELEVATED, HrAnomaly.assess(input, 162, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.ELEVATED, HrAnomaly.assess(input, 165, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.OVERREACHING, HrAnomaly.assess(input, 166, predictor)!!.verdict)

        // Modèle plus précis : les mêmes +7 bpm deviennent significatifs.
        assertEquals(HrAnomaly.Verdict.ELEVATED, HrAnomaly.assess(input, 157, FixedPredictor(150.0, sigmaBpm = 4.0))!!.verdict)
    }

    @Test
    fun noVerdictWithoutSigmaOrFinitePrediction() {
        val input = HrAnomaly.Input(paceMinKm = 5.5, distanceKm = 10.0)
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, sigmaBpm = null)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, sigmaBpm = 0.0)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(Double.NaN)))
    }

    @Test
    fun assessActivityFiltersAndComputesRollingHistory() {
        val predictor = FixedPredictor(155.0, sigmaBpm = 4.0)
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
    fun unknownConditionsAreAssumedAndReported() {
        val predictor = FixedPredictor(150.0)
        val run = ActivityLogEntity("r1", "2026-10-15", "Outdoor Run", "Footing", 3000, 10.0, 150)

        val assessment = HrAnomaly.assessActivity(run, listOf(run), predictor = predictor)!!
        assertEquals(0.0, predictor.lastInput!!.elevPerKm, 1e-6)
        assertEquals(HrAnomaly.DEFAULT_TEMP_C, predictor.lastInput!!.tempC, 1e-6)
        assertEquals(2, assessment.caveats.size)
        assertTrue(assessment.summary, assessment.summary.endsWith("Hypothèses : dénivelé non pris en compte ; température inconnue (15 °C supposés)."))
    }

    @Test
    fun measuredConditionsReachTheModel() {
        val run = ActivityLogEntity("r1", "2026-10-15", "Trail Run", "Sortie vallonnée", 3600, 10.0, 150)
        val detail = ActivityDetailEntity("r1", "2026-10-15", adjustedPaceSec = 330)

        // Sans D+ connu : allure corrigée du dénivelé (5:30), à plat.
        val flat = FixedPredictor(150.0)
        val viaAdjusted = HrAnomaly.assessActivity(run, listOf(run), detail, tempC = 27.5, predictor = flat)!!
        assertEquals(5.5, flat.lastInput!!.paceMinKm, 1e-6)
        assertEquals(0.0, flat.lastInput!!.elevPerKm, 1e-6)
        assertEquals(27.5, flat.lastInput!!.tempC, 1e-6)
        assertTrue(viaAdjusted.caveats.isEmpty())
        assertFalse(viaAdjusted.summary.contains("Hypothèses"))

        // D+ connu (course renseignée) : allure brute (6:00) et D+ par km, comme à l'entraînement du modèle.
        val hilly = FixedPredictor(150.0)
        val race = RaceEntity(name = "Trail", date = "2026-10-15", elevationGainM = 350)
        val elevPerKm = HrAnomaly.elevPerKm(race, run)
        assertEquals(35.0, elevPerKm!!, 1e-6)
        HrAnomaly.assessActivity(run, listOf(run), detail, isRace = true, elevPerKm = elevPerKm, tempC = 12.0, predictor = hilly)!!
        assertEquals(6.0, hilly.lastInput!!.paceMinKm, 1e-6)
        assertEquals(35.0, hilly.lastInput!!.elevPerKm, 1e-6)
        assertTrue(hilly.lastInput!!.isRace)

        assertNull(HrAnomaly.elevPerKm(null, run))
        assertNull(HrAnomaly.elevPerKm(RaceEntity(name = "Route", date = "2026-10-15"), run))
    }

    @Test
    fun temperatureAveragesTheUsualSlot() {
        // Jeudi 15/10/2026 : créneau de semaine (18 h) ; 1 h 30 de sortie, donc 18 h et 19 h.
        val weekday = ActivityLogEntity("r1", "2026-10-15", "Outdoor Run", "Footing", 5400, 15.0, 150)
        val thursday = forecast("2026-10-15", mapOf(9 to 12.0, 18 to 20.0, 19 to 22.0, 20 to 30.0))
        assertEquals(21.0, HrAnomaly.temperature(thursday, weekday, weekdayHour = 18, weekendHour = 9)!!, 1e-6)

        // Samedi 17/10/2026 : créneau du week-end (9 h).
        val weekend = ActivityLogEntity("r2", "2026-10-17", "Outdoor Run", "Footing", 3000, 10.0, 150)
        val saturday = forecast("2026-10-17", mapOf(9 to 11.0, 18 to 19.0))
        assertEquals(11.0, HrAnomaly.temperature(saturday, weekend, weekdayHour = 18, weekendHour = 9)!!, 1e-6)

        // Prévision qui ne couvre pas le jour de la sortie : température inconnue.
        assertNull(HrAnomaly.temperature(thursday, weekend, weekdayHour = 18, weekendHour = 9))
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
