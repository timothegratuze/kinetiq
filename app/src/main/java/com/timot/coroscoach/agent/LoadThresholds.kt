package com.timot.coroscoach.agent

import kotlin.math.roundToInt

/**
 * Bornes des ratios de charge (aiguë / chronique) : une seule source et une même règle partout (notification,
 * anneau, contributeur, carte du Suivi). Zone de 0,8 inclus à 1,5 exclu ; 1,5 ou plus = hausse brutale (alerte).
 */
object LoadThresholds {
    const val RATIO_LOW = 0.8
    const val RATIO_HIGH = 1.5

    enum class Zone { LOW, OPTIMAL, HIGH }

    fun zone(ratio: Double): Zone = when {
        ratio < RATIO_LOW -> Zone.LOW
        ratio < RATIO_HIGH -> Zone.OPTIMAL
        else -> Zone.HIGH
    }

    /** Charge des 7 jours face à la moyenne des 4 semaines (Foster, ou charge COROS des séances) : vigilance dès 1,3, alerte dès 1,5. */
    const val ACWR_CAUTION = 1.3
    const val ACWR_ALERT = RATIO_HIGH

    enum class Acwr { LOW, OPTIMAL, CAUTION, ALERT }

    /** Zone de l'ACWR, bornes incluses : la même pour la notification du soir et le contributeur de l'accueil. */
    fun acwr(ratio: Double): Acwr = when {
        ratio >= ACWR_ALERT -> Acwr.ALERT
        ratio >= ACWR_CAUTION -> Acwr.CAUTION
        ratio < RATIO_LOW -> Acwr.LOW
        else -> Acwr.OPTIMAL
    }
}

/** Durées lisibles, une seule source : « 7 h 05 », « 45 min » ou « 1 h 35 », « 1:35 » (repère dans une sortie). */
object Durations {
    fun hm(minutes: Int): String = "${minutes / 60} h ${(minutes % 60).toString().padStart(2, '0')}"

    /** « 45 min » sous l'heure, « 1 h 35 » au-delà ; [zeroMinutes] faux : « 6 h » plutôt que « 6 h 00 ». */
    fun short(minutes: Int, zeroMinutes: Boolean = true): String = when {
        minutes < 60 -> "$minutes min"
        !zeroMinutes && minutes % 60 == 0 -> "${minutes / 60} h"
        else -> hm(minutes)
    }

    /** « 1:35 » : temps écoulé depuis le départ (ravitaillement). */
    fun clock(minutes: Int): String = "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}"
}

/** Allure en min:s, arrondie à la seconde entière d'abord (299,7 s → « 5:00 », jamais « 4:60 »). */
object Pace {
    fun format(secondsPerKm: Double): String = format(secondsPerKm.roundToInt())

    fun format(secondsPerKm: Int): String = "${secondsPerKm / 60}:${(secondsPerKm % 60).toString().padStart(2, '0')}"
}
