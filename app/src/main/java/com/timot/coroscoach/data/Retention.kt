package com.timot.coroscoach.data

import androidx.room.withTransaction
import com.timot.coroscoach.data.db.CoachDatabase
import java.time.LocalDate

/**
 * Rétention : la base et l'export ne grossissent plus sans fin (1 à 2 discussions automatiques par jour). Purgées
 * au-delà de [Settings.retentionMonths] : les discussions automatiques quotidiennes (check-in, débrief de séance), sauf
 * le débrief d'une course. Jamais : tes discussions, plans, briefings et bilans. Les vieux débriefs gardent leur RPE
 * et perdent seulement le texte brut de COROS. Le raisonnement de plus de 30 jours est effacé (jamais renvoyé).
 */
object Retention {
    const val REASONING_DAYS = 30L

    /** Renvoie le nombre de discussions supprimées. [months] = 0 : tout est gardé (raisonnement compris). */
    suspend fun purge(db: CoachDatabase, months: Int, now: Long = System.currentTimeMillis(), today: LocalDate = LocalDate.now()): Int {
        if (months <= 0) return 0
        val before = today.minusMonths(months.toLong())
        val beforeMs = now - (today.toEpochDay() - before.toEpochDay()) * DAY_MS
        return db.withTransaction {
            val ids = db.conversations().purgeable(beforeMs)
            ids.forEach { db.conversations().delete(it) }
            // Liens vers les discussions supprimées : effacés, pas de lien mort.
            db.dailyChecks().unlinkMissingConversations()
            db.debriefs().unlinkMissingConversations()
            db.debriefs().shrinkDetailsBefore(before.toString())
            db.messages().dropReasoningBefore(now - REASONING_DAYS * DAY_MS)
            ids.size
        }
    }

    private const val DAY_MS = 86_400_000L
}
