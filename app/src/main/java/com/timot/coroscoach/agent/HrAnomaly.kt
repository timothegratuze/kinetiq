package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.weather.Forecast
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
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

    /** Date ISO (yyyy-MM-dd) de la dernière sortie utilisée pour l'entraînement ; null si non renseignée. */
    val trainedUntilDate: String? get() = null

    /**
     * Seuils de résidu (bpm = FC réelle − FC attendue) issus des quantiles empiriques hors échantillon
     * (p7 pour [HrAnomaly.Verdict.PEAK_FORM], p93 pour [HrAnomaly.Verdict.ELEVATED], p98 pour
     * [HrAnomaly.Verdict.OVERREACHING]). Null : aucun verdict.
     */
    val peakFormBpm: Double?
    val elevatedBpm: Double?
    val overreachingBpm: Double?
    fun predictHr(input: HrAnomaly.Input): Double?
}

/**
 * Évaluateur local (sans IA) d'anomalie de fréquence cardiaque en course à pied.
 * Compare la FC réelle d'une sortie à la FC attendue par [LocalHrAnomalyModel].
 */
object HrAnomaly {
    const val MIN_DISTANCE_KM = 2.0
    const val MIN_HR = 90
    const val MAX_HR = 220
    const val MIN_PACE_MIN_KM = 3.0
    const val MAX_PACE_MIN_KM = 10.0

    /** Température supposée quand celle de la sortie est inconnue : la valeur de repli du notebook à l'entraînement. */
    const val DEFAULT_TEMP_C = 15.0
    private const val MAX_SLOT_HOURS = 6
    private const val SAMPLE_STEP_SEC = 600

    data class Input(
        val gapPaceMinKm: Double,
        val distanceKm: Double,
        val tempC: Double = DEFAULT_TEMP_C,
        val tempKnown: Boolean = false,
        val isRace: Boolean = false,
        val runKm7d: Double = 25.0,
        val runKm28d: Double = 100.0,
        val daysSinceLastStrength: Double = 7.0,
    )

    enum class Verdict { PEAK_FORM, NORMAL, ELEVATED, OVERREACHING }

    /** [caveats] : entrées du modèle supposées faute de mesure (allure ajustée, température, heure), reprises dans [summary]. */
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
        val peak = predictor.peakFormBpm?.takeIf { it.isFinite() && it < 0.0 } ?: return null
        val elevated = predictor.elevatedBpm?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val overreaching = predictor.overreachingBpm?.takeIf { it.isFinite() && it >= elevated } ?: return null
        val expected = predictor.predictHr(input)?.takeIf { it.isFinite() } ?: return null
        val residual = actualHr - expected
        val verdict = when {
            residual >= overreaching -> Verdict.OVERREACHING
            residual >= elevated -> Verdict.ELEVATED
            residual <= peak -> Verdict.PEAK_FORM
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

    /**
     * Température moyenne (°C) pendant la sortie, d'après les heures d'une prévision Open-Meteo (heures passées
     * comprises). Heure réelle de départ connue ([ActivityLogEntity.startEpochSec]) : moyenne sur toute la sortie
     * (départ → fin) des relevés horaires interpolés linéairement. Sinon : relevés horaires du créneau habituel des
     * réglages ([KeyWeather.usualStart]). Null si la prévision ne couvre pas ce créneau.
     */
    fun temperature(
        forecast: Forecast,
        activity: ActivityLogEntity,
        weekdayHour: Int,
        weekendHour: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Double? {
        val epoch = activity.startEpochSec
        if (epoch != null) {
            val durationSec = (activity.durationSeconds ?: 3600).coerceIn(0, MAX_SLOT_HOURS * 3600)
            val cache = mutableMapOf<LocalDate, Map<Int, KeyWeather.Hour>>()
            fun tempAt(t: ZonedDateTime): Double? =
                cache.getOrPut(t.toLocalDate()) { KeyWeather.hours(forecast, t.toLocalDate()) }[t.hour]?.temp
            return (0..durationSec step SAMPLE_STEP_SEC).mapNotNull { offset ->
                val t = Instant.ofEpochSecond(epoch + offset).atZone(zone)
                val h0 = t.truncatedTo(ChronoUnit.HOURS)
                val a = tempAt(h0)
                val b = tempAt(h0.plusHours(1))
                if (a != null && b != null) a + (b - a) * ChronoUnit.SECONDS.between(h0, t) / 3600.0 else a ?: b
            }.takeIf { it.isNotEmpty() }?.average()
        }
        val hours = ceil((activity.durationSeconds ?: 3600) / 3600.0).toInt().coerceIn(1, MAX_SLOT_HOURS)
        val date = runCatching { LocalDate.parse(activity.date) }.getOrNull() ?: return null
        val start = KeyWeather.usualStart(date, weekdayHour, weekendHour)
        val byHour = KeyWeather.hours(forecast, date)
        return (start until start + hours).mapNotNull { byHour[it]?.temp }.takeIf { it.isNotEmpty() }?.average()
    }

    /**
     * Évalue une activité de course à pied enregistrée à partir de son historique glissant.
     * Retourne `null` si aucun modèle local n'est embarqué ou si l'activité n'est pas éligible.
     *
     * [tempC] : valeur mesurée, null si inconnue (l'évaluation le signale dans ses réserves et passe `tempKnown = false`).
     */
    fun assessActivity(
        activity: ActivityLogEntity,
        history: List<ActivityLogEntity>,
        detail: ActivityDetailEntity? = null,
        isRace: Boolean = false,
        tempC: Double? = null,
        predictor: HrAnomalyPredictor = LocalHrAnomalyModel,
    ): Assessment? {
        if (!predictor.isAvailable || !isEligible(activity)) return null
        val distanceKm = activity.distanceKm ?: return null
        val actualHr = activity.avgHr ?: return null
        val rawPace = activity.durationSeconds?.takeIf { it > 0 }?.let { (it / 60.0) / distanceKm }
        val flatPace = detail?.adjustedPaceSec?.takeIf { it > 0 }?.let { it / 60.0 }
        val caveats = mutableListOf<String>()
        val gapPaceMinKm = when {
            flatPace != null -> flatPace
            rawPace != null -> {
                caveats += "allure non corrigée du dénivelé"
                rawPace
            }
            else -> return null
        }
        if (gapPaceMinKm !in MIN_PACE_MIN_KM..MAX_PACE_MIN_KM) return null
        val tempKnown = tempC != null
        if (!tempKnown) {
            caveats += "température inconnue (${DEFAULT_TEMP_C.roundToInt()} °C supposés)"
        } else if (activity.startEpochSec == null) {
            caveats += "heure de départ supposée (créneau habituel)"
        }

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
            } else if (cat == DashboardStats.SportCategory.STRENGTH) {
                // Même jour : uniquement si les deux horodatages prouvent que la muscu a précédé la course.
                val eligible = when {
                    d.isBefore(actDate) -> true
                    d.isEqual(actDate) -> h.startEpochSec != null && activity.startEpochSec != null && h.startEpochSec < activity.startEpochSec
                    else -> false
                }
                if (eligible && (lastStrengthDate == null || d.isAfter(lastStrengthDate))) {
                    lastStrengthDate = d
                }
            }
        }

        val daysSinceLastStrength = lastStrengthDate
            ?.let { ChronoUnit.DAYS.between(it, actDate).toDouble().coerceIn(0.0, 14.0) }
            ?: 7.0

        val input = Input(
            gapPaceMinKm = gapPaceMinKm,
            distanceKm = distanceKm,
            tempC = tempC ?: DEFAULT_TEMP_C,
            tempKnown = tempKnown,
            isRace = isRace,
            runKm7d = runKm7d,
            runKm28d = runKm28d,
            daysSinceLastStrength = daysSinceLastStrength,
        )
        return assess(input, actualHr, predictor, caveats)
    }
}
