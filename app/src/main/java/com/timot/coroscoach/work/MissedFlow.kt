package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.MissedSession
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.Wellbeing
import com.timot.coroscoach.data.SyncMemo
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Séances clés non faites du jour [today] couvert par la tâche du soir (la veille si elle tourne après minuit, voir
 * [EveningFlow.day]) : calendrier lu par la tâche du soir, activités de ce jour et de la veille en base (relues dans
 * COROS si la détection des séances ne vient pas de le faire). Malade ou en reprise : aucune intensité prévue, rien à
 * rattraper.
 */
object MissedFlow {
    suspend fun check(container: AppContainer, scheduleText: String?, today: LocalDate): List<MissedSession.Missed> {
        val plan = ScheduleParser.parse(scheduleText ?: return emptyList())
        if (KeyWeather.keySessions(plan, today).isEmpty()) return emptyList()
        if (Wellbeing.load(container.db, today, withHabits = false).guidance?.noIntensity == true) return emptyList()
        if (!container.syncMemo.fresh(SyncMemo.Kind.ACTIVITIES)) {
            val lag = ChronoUnit.DAYS.between(today, container.today()).toInt().coerceAtLeast(0)
            val text = container.snapshot.fetch(SnapshotSection.ACTIVITIES, DateWindow(-1 - lag, -lag)) ?: return emptyList()
            container.dashboardSync.storeActivities(text)
            container.syncMemo.mark(SyncMemo.Kind.ACTIVITIES)
        }
        val activities = container.db.metrics().activitiesBetween(today.minusDays(1).toString(), today.toString())
        return MissedSession.find(plan, activities, container.db.races().all(), today)
    }
}
