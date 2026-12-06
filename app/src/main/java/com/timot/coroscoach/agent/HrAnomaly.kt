package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.weather.Forecast
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.ceil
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

    /**
     * Écart-type des résidus de validation du modèle (bpm), exporté par le notebook : échelle des seuils de verdict
     * ([HrAnomaly.ELEVATED_SIGMA]…). Null ou nul : aucun verdict.
     */
    val sigmaBpm: Double?
    fun predictHr(input: HrAnomaly.Input): Double?
}

/**
 * Évaluateur local (sans IA) d'anomalie de fréquence cardiaque en course à pied.
 * Compare la FC réelle d'une sortie à la FC attendue par [LocalHrAnomalyModel].
 */
object HrAnomaly {
    /**
     * Seuils de verdict, en écarts-types des résidus de validation ([HrAnomalyPredictor.sigmaBpm]) : avec des résidus
     * à peu près gaussiens, une sortie ordinaire sort « élevée » environ 7 fois sur 100 (autant en « très bonne
     * efficacité ») et « nettement au-dessus » 2 fois sur 100, quelle que soit la précision du modèle.
     */
    const val ELEVATED_SIGMA = 1.5
    const val OVERREACHING_SIGMA = 2.0
    const val PEAK_FORM_SIGMA = -1.5

    const val MIN_DISTANCE_KM = 2.0
    const val MIN_HR = 90
    const val MAX_HR = 220
    const val MIN_PACE_MIN_KM = 3.0
    const val MAX_PACE_MIN_KM = 10.0

    /** Température supposée quand celle de la sortie est inconnue : la valeur de repli du notebook à l'entraînement. */
    const val DEFAULT_TEMP_C = 15.0
    private const val MAX_SLOT_HOURS = 6

    data class Input(
        val paceMinKm: Double,
        val distanceKm: Double,
        val elevPerKm: Double = 0.0,
        val tempC: Double = DEFAULT_TEMP_C,
        val isRace: Boolean = false,
        val runKm7d: Double = 25.0,
        val runKm28d: Double = 100.0,
        val daysSinceLastStrength: Double = 7.0,
    )

    enum class Verdict { PEAK_FORM, NORMAL, ELEVATED, OVERREACHING }

    /** [caveats] : entrées du modèle supposées faute de mesure (température, dénivelé), reprises dans [summary]. */
    data class Assessment(
        val expectedHr: Double,
        val actualHr: Int,
        val residualBpm: Double,
        val verdict: Verdict,
        val summary: String,
        val caveats: List<String> = emptyList(),
    )

    val isAvailable: Boolean
        get() = LocalHrAnomalyModel.isAvailable

    val modelInfo: String?
        get() = LocalHrAnomalyModel.modelInfo

    fun assess(
        input: Input,
        actualHr: Int,
        predictor: HrAnomalyPredictor = LocalHrAnomalyModel,
        caveats: List<String> = emptyList(),
    ): Assessment? {
        if (!predictor.isAvailable) return null
        val sigma = predictor.sigmaBpm?.takeIf { it > 0 } ?: return null
        val expected = predictor.predictHr(input)?.takeIf { it.isFinite() } ?: return null
        val residual = actualHr - expected
        val z = residual / sigma
        val verdict = when {
            z >= OVERREACHING_SIGMA -> Verdict.OVERREACHING
            z >= ELEVATED_SIGMA -> Verdict.ELEVATED
            z <= PEAK_FORM_SIGMA -> Verdict.PEAK_FORM
            else -> Verdict.NORMAL
        }
        val sign = if (residual >= 0) "+" else ""
        val deltaTxt = String.format(Locale.FRENCH, "%s%.1f", sign, residual)
        val label = when (verdict) {
            Verdict.OVERREACHING -> "nettement au-dessus de ta plage habituelle (fatigue, chaleur, stress ou maladie possibles)"
            Verdict.ELEVATED -> "FC plus haute que d'habitude (à surveiller)"
            Verdict.PEAK_FORM -> "très bonne efficacité cardiaque"
            Verdict.NORMAL -> "dans ta plage attendue"
        }
        val hypotheses = caveats.takeIf { it.isNotEmpty() }?.joinToString(" ; ", prefix = " Hypothèses : ", postfix = ".").orEmpty()
        val summary = "FC réelle $actualHr bpm vs ${expected.roundToInt()} bpm attendus ($deltaTxt bpm) : $label.$hypotheses"
        return Assessment(expected, actualHr, residual, verdict, summary, caveats)
    }

    /** Sortie de course à pied que le modèle sait évaluer (distance et FC moyenne plausibles). */
    fun isEligible(activity: ActivityLogEntity): Boolean =
        DashboardStats.category(activity.sport) == DashboardStats.SportCategory.RUN &&
            (activity.distanceKm ?: 0.0) >= MIN_DISTANCE_KM &&
            activity.avgHr?.let { it in MIN_HR..MAX_HR } == true

    /** D+ par km d'une sortie rattachée à une course renseignée ; null quand le dénivelé n'est pas connu. */
    fun elevPerKm(race: RaceEntity?, activity: ActivityLogEntity): Double? {
        val gain = race?.elevationGainM ?: return null
        val km = activity.distanceKm?.takeIf { it > 0 } ?: return null
        return gain / km
    }

    /**
     * Température moyenne (°C) pendant la sortie, d'après les heures d'une prévision Open-Meteo (heures passées
     * comprises). COROS ne donne pas ici l'heure de départ : créneau habituel des réglages ([KeyWeather.usualStart]),
     * sur la durée de la sortie. Null si la prévision ne couvre pas ce créneau.
     */
    fun temperature(forecast: Forecast, activity: ActivityLogEntity, weekdayHour: Int, weekendHour: Int): Double? {
        val date = runCatching { LocalDate.parse(activity.date) }.getOrNull() ?: return null
        val start = KeyWeather.usualStart(date, weekdayHour, weekendHour)
        val hours = ceil((activity.durationSeconds ?: 3600) / 3600.0).toInt().coerceIn(1, MAX_SLOT_HOURS)
        val byHour = KeyWeather.hours(forecast, date)
        return (start until start + hours).mapNotNull { byHour[it]?.temp }.takeIf { it.isNotEmpty() }?.average()
    }

    /**
     * Évalue une activité de course à pied enregistrée à partir de son historique glissant.
     * Retourne `null` si aucun modèle local n'est embarqué ou si l'activité n'est pas éligible.
     *
     * [elevPerKm] et [tempC] : valeurs mesurées, null si inconnues (l'évaluation le signale dans ses réserves).
     */
    fun assessActivity(
        activity: ActivityLogEntity,
        history: List<ActivityLogEntity>,
        detail: ActivityDetailEntity? = null,
        isRace: Boolean = false,
        elevPerKm: Double? = null,
        tempC: Double? = null,
        predictor: HrAnomalyPredictor = LocalHrAnomalyModel,
    ): Assessment? {
        if (!predictor.isAvailable || !isEligible(activity)) return null
        val distanceKm = activity.distanceKm ?: return null
        val actualHr = activity.avgHr ?: return null
        val rawPace = activity.durationSeconds?.takeIf { it > 0 }?.let { (it / 60.0) / distanceKm }
        val flatPace = detail?.adjustedPaceSec?.takeIf { it > 0 }?.let { it / 60.0 }
        val caveats = mutableListOf<String>()
        // Le modèle est entraîné sur l'allure brute et le D+ par km. D+ connu : mêmes entrées. Sinon l'allure corrigée
        // du dénivelé de COROS, à plat (même effort, sans D+ à fournir). À défaut, sortie supposée plate.
        val paceMinKm: Double
        val elev: Double
        when {
            elevPerKm != null && rawPace != null -> {
                paceMinKm = rawPace
                elev = elevPerKm.coerceAtLeast(0.0)
            }
            flatPace != null -> {
                paceMinKm = flatPace
                elev = 0.0
            }
            rawPace != null -> {
                paceMinKm = rawPace
                elev = 0.0
                caveats += "dénivelé non pris en compte"
            }
            else -> return null
        }
        if (paceMinKm !in MIN_PACE_MIN_KM..MAX_PACE_MIN_KM) return null
        if (tempC == null) caveats += "température inconnue (${DEFAULT_TEMP_C.roundToInt()} °C supposés)"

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
            elevPerKm = elev,
            tempC = tempC ?: DEFAULT_TEMP_C,
            isRace = isRace,
            runKm7d = runKm7d,
            runKm28d = runKm28d,
            daysSinceLastStrength = daysSinceLastStrength,
        )
        return assess(input, actualHr, predictor, caveats)
    }
}
