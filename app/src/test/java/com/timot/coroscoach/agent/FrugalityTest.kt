package com.timot.coroscoach.agent

import com.timot.coroscoach.data.SyncMemo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sobriété : outils envoyés selon le mode, lectures COROS évitées quand elles sont récentes. */
class FrugalityTest {
    @Test
    fun `outils COROS selon le mode`() {
        // Plus de plan COROS complet, ni en préparation ni en discussion (KINÉTIQ) : des dizaines de séances écrites hors
        // correcteur. Les séances s'écrivent une à une d'après la charpente.
        assertFalse(ToolScope.allows(AgentMode.PLAN, "createTrainingPlan"))
        assertTrue(ToolScope.allows(AgentMode.PLAN, "createScheduledWorkout"))
        assertFalse(ToolScope.allows(AgentMode.CHAT, "createTrainingPlan"))
        assertTrue(ToolScope.allows(AgentMode.CHAT, "queryWorkoutLibrary"))
        assertFalse(ToolScope.allows(AgentMode.CHECKIN, "createTrainingPlan"))
        assertFalse(ToolScope.allows(AgentMode.CHECKIN, "queryWorkoutLibrary"))
        // Une séance du calendrier n'est jamais modifiée : la nouvelle est créée, l'athlète supprime l'ancienne.
        assertFalse(AgentMode.entries.any { ToolScope.allows(it, "updateScheduledWorkout") })
        assertTrue(ToolScope.allows(AgentMode.CHECKIN, "createScheduledWorkout"))
        assertTrue(ToolScope.allows(AgentMode.DEBRIEF, "queryActivityLapData"))
        assertTrue(ToolScope.allows(AgentMode.WEEKLY, "scheduleWorkout"))
        assertFalse(ToolScope.allows(AgentMode.WEEKLY, "analyzeVideo"))
        // Bilan du mois : lecture seule.
        assertTrue(ToolScope.allows(AgentMode.MONTHLY, "queryTrainingSchedule"))
        assertFalse(ToolScope.allows(AgentMode.MONTHLY, "updateScheduledWorkout"))
    }

    @Test
    fun `lecture COROS recente non refaite`() {
        val store = mutableMapOf<String, Long>()
        var now = 10 * SyncMemo.HOUR
        val memo = SyncMemo({ store[it] ?: 0L }, { k, v -> store[k] = v }, { now })
        assertFalse(memo.fresh(SyncMemo.Kind.ACTIVITIES))
        memo.mark(SyncMemo.Kind.ACTIVITIES, SyncMemo.Kind.FITNESS)
        now += SyncMemo.HOUR
        assertTrue(memo.fresh(SyncMemo.Kind.ACTIVITIES))
        now += 2 * SyncMemo.HOUR // 3 h après : activités à relire, prédictions encore fraîches (12 h)
        assertFalse(memo.fresh(SyncMemo.Kind.ACTIVITIES))
        assertTrue(memo.fresh(SyncMemo.Kind.FITNESS))
        assertFalse(SyncMemo.none().fresh(SyncMemo.Kind.WEEK_METRICS))
    }
}
