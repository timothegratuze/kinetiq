package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import java.time.LocalDate

/**
 * État du jour au-delà des chiffres COROS : statut déclaré, fraîcheur musculaire estimée, constats d'habitudes.
 * Tout est lu dans la base locale, sans réseau ni IA ; partagé par le check-in, le coach et les écrans.
 */
object Wellbeing {
    data class Snapshot(
        val status: AthleteStatusEntity?,
        val guidance: AthleteStatus.Guidance?,
        val freshness: List<MuscleFreshness.ZoneState>,
        val habits: HabitInsights.Result?,
    )

    /** Muscu lue sur 120 jours : assez pour le meilleur 1RM récent (84 j) et la nouveauté d'un exercice (21 j). */
    private const val STRENGTH_DAYS = 120L
    private const val HABIT_DAYS = 365L

    suspend fun load(db: CoachDatabase, today: LocalDate, withHabits: Boolean = true): Snapshot {
        val status = AthleteStatus.active(db.status().current(), today)
        val guidance = status?.let { AthleteStatus.guidance(it, today) }
        val strengthSince = today.minusDays(STRENGTH_DAYS).toString()
        val strength = db.strength().since(strengthSince)
        val recentActivities = db.metrics().activitiesBetween(today.minusDays(7).toString(), today.toString())
        val soreness = db.wellness().get(today.toString())?.soreness
        val freshness = MuscleFreshness.compute(strength, recentActivities, today, soreness)
        val habits = if (!withHabits) null else {
            val since = today.minusDays(HABIT_DAYS).toString()
            HabitInsights.analyze(
                db.wellness().since(since),
                db.metrics().between(since, today.toString()),
                db.metrics().activitiesBetween(today.minusDays(HABIT_DAYS + 1).toString(), today.toString()),
            )
        }
        return Snapshot(status, guidance, freshness, habits)
    }
}
