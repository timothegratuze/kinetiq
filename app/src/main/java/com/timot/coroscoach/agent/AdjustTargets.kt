package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Ajustement d'une semaine de la charpente déclaré par Argon d'après la semaine d'avant (séances faites, manquées,
 * allures tenues, forme). Bornes, toujours face aux chiffres d'origine de la charpente (pas de cliquet d'un appel à
 * l'autre) : volume ±15 %, sortie longue +10 % au plus (la baisse est libre), seuil ±3 % de la calibration.
 */
object AdjustTargets {
    const val VOLUME_BAND = 0.15
    const val LONG_RISE = 1.10
    const val PACE_BAND = 0.03

    data class Request(val volumeKm: Double?, val longRunMin: Int?, val thresholdSec: Int?, val reason: String)

    /** Raisons du refus ; vide si la demande tient dans les bornes. */
    fun check(week: FrameWeekEntity, calibratedThresholdSec: Int?, r: Request): List<String> = buildList {
        if (r.reason.isBlank()) add("raison requise (ce qui, dans la semaine d'avant, justifie l'ajustement)")
        if (r.volumeKm == null && r.longRunMin == null && r.thresholdSec == null) add("rien à ajuster (volume_km, long_run_min ou threshold_pace)")
        r.volumeKm?.let { v ->
            val low = week.plannedKm * (1 - VOLUME_BAND)
            val high = week.plannedKm * (1 + VOLUME_BAND)
            if (v < low || v > high) add("volume ${v.fr(1)} km hors bornes (${low.fr(1)} à ${high.fr(1)} km, ±15 % de la charpente)")
        }
        r.longRunMin?.let { m ->
            val cap = (week.longRunMaxMin * LONG_RISE).roundToInt()
            if (m > cap) add("sortie longue de $m min au-delà de $cap min (+10 % du plafond de la charpente)")
            if (m <= 0) add("sortie longue invalide ($m min)")
        }
        r.thresholdSec?.let { t ->
            if (calibratedThresholdSec == null) {
                add("seuil non ajustable : aucune allure de référence calculée")
            } else if (abs(t - calibratedThresholdSec).toDouble() / calibratedThresholdSec > PACE_BAND) {
                add("seuil ${Pace.format(t)}/km à plus de 3 % du seuil calibré (${Pace.format(calibratedThresholdSec)}/km)")
            }
        }
    }

    fun apply(week: FrameWeekEntity, r: Request): FrameWeekEntity = week.copy(
        adjustedKm = r.volumeKm ?: week.adjustedKm,
        adjustedLongRunMin = r.longRunMin ?: week.adjustedLongRunMin,
        adjustedThresholdSec = r.thresholdSec ?: week.adjustedThresholdSec,
        adjustmentReason = r.reason.trim().trimEnd('.'),
    )
}
