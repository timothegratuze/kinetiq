package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.weather.Daily
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.Hourly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class HrAnomalyTest {
    private object UnavailablePredictor : HrAnomalyPredictor {
        override val isAvailable: Boolean = false
        override val modelInfo: String? = null
        override val peakFormBpm: Double? = null
        override val elevatedBpm: Double? = null
        override val overreachingBpm: Double? = null
        override fun predictHr(input: HrAnomaly.Input): Double? = null
    }

    private class FixedPredictor(
        private val value: Double,
        override val peakFormBpm: Double? = -12.0,
        override val elevatedBpm: Double? = 12.0,
        override val overreachingBpm: Double? = 16.0,
    ) : HrAnomalyPredictor {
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
        val input = HrAnomaly.Input(gapPaceMinKm = 5.5, distanceKm = 10.0)
        assertNull(HrAnomaly.assess(input, 150, UnavailablePredictor))

        val act = ActivityLogEntity("r1", "2026-10-10", "Outdoor Run", "Footing", 3000, 10.0, 150)
        assertNull(HrAnomaly.assessActivity(act, listOf(act), predictor = UnavailablePredictor))
    }

    @Test
    fun verdictsUseEmpiricalQuantileThresholds() {
        val input = HrAnomaly.Input(gapPaceMinKm = 5.5, distanceKm = 10.0)
        // Seuils asymétriques (p7 = -9.5, p93 = +11.0, p98 = +15.5)
        val predictor = FixedPredictor(150.0, peakFormBpm = -9.5, elevatedBpm = 11.0, overreachingBpm = 15.5)

        val peak = HrAnomaly.assess(input, 140, predictor)!!
        assertEquals(HrAnomaly.Verdict.PEAK_FORM, peak.verdict)
        assertTrue(peak.summary.contains("140 bpm"))
        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 141, predictor)!!.verdict)

        assertEquals(HrAnomaly.Verdict.NORMAL, HrAnomaly.assess(input, 160, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.ELEVATED, HrAnomaly.assess(input, 161, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.ELEVATED, HrAnomaly.assess(input, 165, predictor)!!.verdict)
        assertEquals(HrAnomaly.Verdict.OVERREACHING, HrAnomaly.assess(input, 166, predictor)!!.verdict)
    }

    @Test
    fun noVerdictWithInvalidThresholdsOrPrediction() {
        val input = HrAnomaly.Input(gapPaceMinKm = 5.5, distanceKm = 10.0)
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, peakFormBpm = null)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, elevatedBpm = null)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, overreachingBpm = null)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, peakFormBpm = 0.0)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, elevatedBpm = 0.0)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(150.0, elevatedBpm = 12.0, overreachingBpm = 10.0)))
        assertNull(HrAnomaly.assess(input, 160, FixedPredictor(Double.NaN)))
    }

    @Test
    fun assessActivityFiltersAndComputesRollingHistory() {
        val predictor = FixedPredictor(155.0, peakFormBpm = -8.0, elevatedBpm = 8.0, overreachingBpm = 12.0)
        val today = ActivityLogEntity("today", "2026-10-15", "Outdoor Run", "Seuil", 3000, 10.0, 168)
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
        assertEquals(5.0, captured.gapPaceMinKm, 1e-6)
        assertEquals(10.0, captured.distanceKm, 1e-6)
        assertEquals(12.0, captured.runKm7d, 1e-6)
        assertEquals(30.0, captured.runKm28d, 1e-6)
        assertEquals(2.0, captured.daysSinceLastStrength, 1e-6)
        assertFalse(captured.tempKnown)
    }

    @Test
    fun sameDayStrengthCausalOrderingUsesStartEpochSec() {
        val zone = ZoneId.of("Europe/Paris")
        val run18hEpoch = ZonedDateTime.of(2026, 10, 15, 18, 0, 0, 0, zone).toEpochSecond()
        val strengthMorningEpoch = ZonedDateTime.of(2026, 10, 15, 9, 0, 0, 0, zone).toEpochSecond()
        val strengthEveningEpoch = ZonedDateTime.of(2026, 10, 15, 20, 0, 0, 0, zone).toEpochSecond()

        val oldStrength = ActivityLogEntity("sOld", "2026-10-12", "Strength", "Muscu", 3000, null, 110)

        // Muscu le matin avant la course du soir : 0 jour
        val runAfterMorningStrength = ActivityLogEntity("r1", "2026-10-15", "Outdoor Run", "Footing", 3000, 10.0, 150, startEpochSec = run18hEpoch)
        val p1 = FixedPredictor(150.0)
        HrAnomaly.assessActivity(
            runAfterMorningStrength,
            listOf(oldStrength, ActivityLogEntity("sMorning", "2026-10-15", "Strength", "Muscu", 3000, null, 110, startEpochSec = strengthMorningEpoch)),
            predictor = p1,
        )
        assertEquals(0.0, p1.lastInput!!.daysSinceLastStrength, 1e-6)

        // Muscu le soir après la course : ignorée, on retient la séance antérieure (3 jours)
        val p2 = FixedPredictor(150.0)
        HrAnomaly.assessActivity(
            runAfterMorningStrength,
            listOf(oldStrength, ActivityLogEntity("sEvening", "2026-10-15", "Strength", "Muscu", 3000, null, 110, startEpochSec = strengthEveningEpoch)),
            predictor = p2,
        )
        assertEquals(3.0, p2.lastInput!!.daysSinceLastStrength, 1e-6)

        // Même jour sans horodatage : pas de fuite, on retient la séance antérieure (3 jours)
        val runNoEpoch = ActivityLogEntity("r2", "2026-10-15", "Outdoor Run", "Footing", 3000, 10.0, 150)
        val p3 = FixedPredictor(150.0)
        HrAnomaly.assessActivity(
            runNoEpoch,
            listOf(oldStrength, ActivityLogEntity("sSameDayNoEpoch", "2026-10-15", "Strength", "Muscu", 3000, null, 110)),
            predictor = p3,
        )
        assertEquals(3.0, p3.lastInput!!.daysSinceLastStrength, 1e-6)
    }

    @Test
    fun unknownAndMeasuredConditionsReachTheModel() {
        val zone = ZoneId.of("Europe/Paris")
        val runEpoch = ZonedDateTime.of(2026, 10, 15, 7, 15, 0, 0, zone).toEpochSecond()

        val unknownRun = ActivityLogEntity("r1", "2026-10-15", "Outdoor Run", "Footing", 3000, 10.0, 150)
        val unknownPred = FixedPredictor(150.0)
        val unknownAssess = HrAnomaly.assessActivity(unknownRun, listOf(unknownRun), predictor = unknownPred)!!
        assertEquals(HrAnomaly.DEFAULT_TEMP_C, unknownPred.lastInput!!.tempC, 1e-6)
        assertFalse(unknownPred.lastInput!!.tempKnown)
        assertEquals(2, unknownAssess.caveats.size)
        assertTrue(unknownAssess.summary, unknownAssess.summary.contains("allure non corrigée du dénivelé"))
        assertTrue(unknownAssess.summary, unknownAssess.summary.contains("température inconnue (15 °C supposés)"))

        // Avec startEpochSec, adjustedPaceSec et température mesurée : aucune hypothèse
        val knownRun = ActivityLogEntity("r2", "2026-10-15", "Trail Run", "Sortie vallonnée", 3600, 10.0, 150, startEpochSec = runEpoch)
        val detail = ActivityDetailEntity("r2", "2026-10-15", adjustedPaceSec = 330)
        val knownPred = FixedPredictor(150.0)
        val knownAssess = HrAnomaly.assessActivity(knownRun, listOf(knownRun), detail, isRace = true, tempC = 27.5, predictor = knownPred)!!
        assertEquals(5.5, knownPred.lastInput!!.gapPaceMinKm, 1e-6)
        assertEquals(27.5, knownPred.lastInput!!.tempC, 1e-6)
        assertTrue(knownPred.lastInput!!.tempKnown)
        assertTrue(knownPred.lastInput!!.isRace)
        assertTrue(knownAssess.caveats.isEmpty())
        assertFalse(knownAssess.summary.contains("Hypothèses"))

        // Sans startEpochSec mais avec température : signale le créneau habituel supposé
        val noEpochPred = FixedPredictor(150.0)
        val noEpochAssess = HrAnomaly.assessActivity(unknownRun, listOf(unknownRun), detail, tempC = 20.0, predictor = noEpochPred)!!
        assertTrue(noEpochPred.lastInput!!.tempKnown)
        assertEquals(listOf("heure de départ supposée (créneau habituel)"), noEpochAssess.caveats)
    }

    @Test
    fun temperatureUsesExactStartEpochAndFallsBackToUsualSlot() {
        val zone = ZoneId.of("Europe/Paris")
        val exactEpoch = ZonedDateTime.of(2026, 10, 15, 7, 20, 0, 0, zone).toEpochSecond()
        val thursday = forecast("2026-10-15", mapOf(7 to 9.0, 8 to 11.0, 9 to 12.0, 18 to 20.0, 19 to 22.0))

        // Horodatage présent (7 h 20 -> 8 h 50) : ignore le créneau habituel de 18 h ; moyenne des relevés de 7 h, 8 h
        // et 9 h interpolés toutes les 10 min sur la sortie
        val withEpoch = ActivityLogEntity("r0", "2026-10-15", "Outdoor Run", "Footing", 5400, 15.0, 150, startEpochSec = exactEpoch)
        assertEquals(131.0 / 12.0, HrAnomaly.temperature(thursday, withEpoch, weekdayHour = 18, weekendHour = 9, zone = zone)!!, 1e-6)

        // Départ 7 h 50 pour 50 min : la sortie se passe surtout après 8 h, le relevé de 7 h seul (9 °C) la sous-estimerait
        val lateStart = withEpoch.copy(durationSeconds = 3000, startEpochSec = exactEpoch + 30 * 60)
        assertEquals(101.0 / 9.0, HrAnomaly.temperature(thursday, lateStart, weekdayHour = 18, weekendHour = 9, zone = zone)!!, 1e-6)

        // Sans horodatage : créneau de semaine (18 h) ; 1 h 30 -> 18 h et 19 h
        val weekday = ActivityLogEntity("r1", "2026-10-15", "Outdoor Run", "Footing", 5400, 15.0, 150)
        assertEquals(21.0, HrAnomaly.temperature(thursday, weekday, weekdayHour = 18, weekendHour = 9, zone = zone)!!, 1e-6)

        // Samedi 17/10/2026 : créneau du week-end (9 h)
        val weekend = ActivityLogEntity("r2", "2026-10-17", "Outdoor Run", "Footing", 3000, 10.0, 150)
        val saturday = forecast("2026-10-17", mapOf(9 to 11.0, 18 to 19.0))
        assertEquals(11.0, HrAnomaly.temperature(saturday, weekend, weekdayHour = 18, weekendHour = 9, zone = zone)!!, 1e-6)

        // Prévision qui ne couvre pas le jour de la sortie : température inconnue
        assertNull(HrAnomaly.temperature(thursday, weekend, weekdayHour = 18, weekendHour = 9, zone = zone))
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
