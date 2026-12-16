package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import java.time.LocalTime
import java.util.Locale

/**
 * Check-in rempli trop tard pour changer la journée (calcul pur, testable) : séances du jour déjà faites, ou soirée.
 * L'avis du matin répéterait alors le débrief de la séance ; il n'est demandé au coach que pour un ressenti négatif.
 */
object CheckInTiming {
    /** À partir de cette heure, la séance du jour ne se décide plus. */
    const val LATE_HOUR = 20

    const val DAY_OVER = "journée terminée"

    /**
     * Raison pour laquelle la journée est jouée, ou null si un avis sert encore. Une séance prévue est faite quand une
     * activité du même sport existe ce jour-là (règle de [MissedSession]) ; sans séance prévue, toute activité
     * sportive compte (une marche ou une activité libre, non).
     */
    fun over(planned: List<String>, done: List<ActivityLogEntity>, now: LocalTime): String? {
        val sports = done.map { DashboardStats.category(it.sport) }.filter { it != DashboardStats.SportCategory.OTHER }.toSet()
        val remaining = planned.filter { it.isNotBlank() }.map { PlanView.category(PlanRow(it.trim(), null, "")) }.filter { it !in sports }
        return when {
            sports.isNotEmpty() && remaining.isEmpty() -> "séance du jour déjà faite"
            now.hour >= LATE_HOUR -> DAY_OVER
            else -> null
        }
    }

    /** Heure et séances déjà faites, pour que le coach ne parle pas d'une séance faite comme d'une séance à venir ; null le matin sans activité. */
    fun describe(done: List<ActivityLogEntity>, now: LocalTime): String? {
        if (done.isEmpty() && now.hour < LATE_HOUR) return null
        val time = String.format(Locale.FRENCH, "%d h %02d", now.hour, now.minute)
        val sessions = if (done.isEmpty()) "aucune séance faite aujourd'hui" else "déjà fait aujourd'hui : ${done.joinToString(" + ") { "« ${it.title} »" }}"
        return "Il est $time ; $sessions. Ne présente pas une séance faite comme à venir : dis ce que mon état change pour la suite et pour demain."
    }
}
