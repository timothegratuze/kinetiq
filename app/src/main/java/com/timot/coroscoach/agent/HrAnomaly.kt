package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Contrat d'un prédicteur local de FC moyenne en course à pied.
 *
 * Implémenté par `LocalHrAnomalyModel` : soit le stub neutre (`src/defaultModel/`),
 * soit le modèle personnel entraîné et exporté depuis `colab/kinetiq_personal_ml.ipynb` (`src/localModel/`).
 */
interface HrAnomalyPredictor {
    val isAvailable: Boolean
    val modelInfo: String?
    fun predictHr(input: HrAnomaly.Input): Double?
}

/**
 * Évaluateur local (sans IA, sans réseau) d'anomalie de fréquence cardiaque en course à pied.
 * Compare la FC réelle d'une sortie à la FC attendue par [LocalHrAnomalyModel].
 */
object HrAnomaly {
    const val ELEVATED_BPM = 6.5
    const val OVERREACHING_BPM = 10.0
    const val PEAK_FORM_BPM = -6.5

    const val MIN_DISTANCE_KM = 2.0
    const val MIN_HR = 90
    const val MAX_HR = 220
    const val MIN_PACE_MIN_KM = 3.0
    const val MAX_PACE_MIN_KM = 10.0

    data class Input(
        val paceMinKm: Double,
        val distanceKm: Double,
        val elevPerKm: Double = 0.0,
        val tempC: Double = 15.0,
        val isRace: Boolean = false,
        val runKm7d: Double = 25.0,
        val runKm28d: Double = 100.0,
        val daysSinceLastStrength: Double = 7.0,
    )

    enum class Verdict { PEAK_FORM, NORMAL, ELEVATED, OVERREACHING }

    data class Assessment(
        val expectedHr: Double,
        val actualHr: Int,
        val residualBpm: Double,
        val verdict: Verdict,
        val summary: String,
    )

    val isAvailable: Boolean
        get() = LocalHrAnomalyModel.isAvailable

    val modelInfo: String?
        get() = LocalHrAnomalyModel.modelInfo

    fun assess(
        input: Input,
        actualHr: Int,
        predictor: HrAnomalyPredictor = LocalHrAnomalyModel,
    ): Assessment? {
        if (!predictor.isAvailable) return null
        val expected = predictor.predictHr(input) ?: return null
        val residual = actualHr - expected
        val verdict = when {
            residual >= OVERREACHING_BPM -> Verdict.OVERREACHING
            residual >= ELEVATED_BPM -> Verdict.ELEVATED
            residual <= PEAK_FORM_BPM -> Verdict.PEAK_FORM
            else -> Verdict.NORMAL
        }
        val sign = if (residual >= 0) "+" else ""
        val deltaTxt = String.format(Locale.FRENCH, "%s%.1f", sign, residual)
        val label = when (verdict) {
            Verdict.OVERREACHING -> "sur-régime marqué (fatigue, chaleur ou début d'infection)"
            Verdict.ELEVATED -> "FC plus haute que d'habitude (à surveiller)"
            Verdict.PEAK_FORM -> "très bonne efficacité cardiaque"
            Verdict.NORMAL -> "dans ta plage attendue"
        }
        val summary = "FC réelle $actualHr bpm vs ${expected.roundToInt()} bpm attendus ($deltaTxt bpm) : $label."
        return Assessment(expected, actualHr, residual, verdict, summary)
    }

    /**
     * Évalue une activité de course à pied enregistrée à partir de son historique glissant.
     * Retourne `null` si aucun modèle local n'est embarqué ou si l'activité n'est pas éligible.
     */
    fun assessActivity(
        activity: ActivityLogEntity,
        history: List<ActivityLogEntity>,
        detail: ActivityDetailEntity? = null,
        isRace: Boolean = false,
        elevPerKm: Double = 0.0,
        tempC: Double = 15.0,
        predictor: HrAnomalyPredictor = LocalHrAnomalyModel,
    ): Assessment? {
        if (!predictor.isAvailable) return null
        if (DashboardStats.category(activity.sport) != DashboardStats.SportCategory.RUN) return null
        val distanceKm = activity.distanceKm?.takeIf { it >= MIN_DISTANCE_KM } ?: return null
        val actualHr = activity.avgHr?.takeIf { it in MIN_HR..MAX_HR } ?: return null
        val paceMinKm = activity.durationSeconds?.takeIf { it > 0 }?.let { (it / 60.0) / distanceKm }
            ?: detail?.adjustedPaceSec?.takeIf { it > 0 }?.let { it / 60.0 }
            ?: return null
        if (paceMinKm !in MIN_PACE_MIN_KM..MAX_PACE_MIN_KM) return null

        val actDate = runCatching { LocalDate.parse(activity.date) }.getOrNull() ?: return null
        val d7Start = actDate.minusDays(7)
        val d28Start = actDate.minusDays(28)
        val dEnd = actDate.minusDays(1)

        var runKm7d = 0.0
        var runKm28d = 0.0
        var lastStrengthDate: LocalDate? = null

        for (h in history) {
            if (h.labelId == activity.labelId) continue
            val d = runCatching { LocalDate.parse(h.date) }.getOrNull() ?: continue
            val cat = DashboardStats.category(h.sport)
            if (cat == DashboardStats.SportCategory.RUN && !d.isAfter(dEnd)) {
                val km = h.distanceKm ?: 0.0
                if (!d.isBefore(d28Start)) {
                    runKm28d += km
                    if (!d.isBefore(d7Start)) {
                        runKm7d += km
                    }
                }
            } else if (cat == DashboardStats.SportCategory.STRENGTH && !d.isAfter(actDate)) {
                if (lastStrengthDate == null || d.isAfter(lastStrengthDate)) {
                    lastStrengthDate = d
                }
            }
        }

        val daysSinceLastStrength = lastStrengthDate
            ?.let { ChronoUnit.DAYS.between(it, actDate).toDouble().coerceIn(0.0, 14.0) }
            ?: 7.0

        val input = Input(
            paceMinKm = paceMinKm,
            distanceKm = distanceKm,
            elevPerKm = elevPerKm.coerceAtLeast(0.0),
            tempC = tempC,
            isRace = isRace,
            runKm7d = runKm7d,
            runKm28d = runKm28d,
            daysSinceLastStrength = daysSinceLastStrength,
        )
        return assess(input, actualHr, predictor)
    }
}
