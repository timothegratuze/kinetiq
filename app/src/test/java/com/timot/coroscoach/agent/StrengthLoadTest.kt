package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StrengthLoadTest {
    private val today = LocalDate.of(2026, 12, 1)

    private fun session(id: String, date: LocalDate, vararg labels: StrengthLabel): StrengthSessionEntity =
        StrengthParser.summarize(StrengthEntry.placeholder(id, date), emptyList(), labels.toList())

    @Test
    fun `RPE de seance deduit des series, rien sans RPE saisi`() {
        val rated = session("manual-2026-12-01-1", today, StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 8.0))
        assertEquals(8, StrengthLoad.sessionRpe(rated))
        val unrated = session("manual-2026-11-30-1", today.minusDays(1), StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0))
        assertNull(StrengthLoad.sessionRpe(unrated))
    }

    @Test
    fun `seance saisie dans l'app comptee dans la charge, une seance COROS pas deux fois`() {
        val manual = session("manual-2026-12-01-1", today, StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 8.0))
        // 5 séries × 3 min = 15 min, RPE 8 déduit : 120.
        val withStrength = LoadMonitor.daily(emptyList(), emptyMap(), today, today, listOf(manual))
        assertEquals(15.0 * 8, withStrength.single().load, 0.01)
        assertEquals(0.0, withStrength.single().estimated, 0.01)
        assertEquals(0.0, LoadMonitor.daily(emptyList(), emptyMap(), today, today).single().load, 0.01)

        // Séance de la montre (même identifiant que l'activité COROS) : comptée une fois, au RPE déduit des séries.
        val coros = ActivityLogEntity("4813", today.toString(), "Strength", "Whole Body", durationSeconds = 3600)
        val watched = session("4813", today, StrengthLabel("Soulevé de terre", 4, reps = 5, weightKg = 140.0, rpe = 9.0))
        assertTrue(StrengthLoad.manualActivities(listOf(watched), listOf(coros)).isEmpty())
        assertEquals(60.0 * 9, LoadMonitor.daily(listOf(coros), emptyMap(), today, today, listOf(watched)).single().load, 0.01)
        // Sans RPE saisi : RPE par défaut de la muscu (5), compté comme estimé.
        assertEquals(60.0 * 5, LoadMonitor.daily(listOf(coros), emptyMap(), today, today).single().estimated, 0.01)
        // Un RPE déclaré au débrief prime.
        val debrief = mapOf("4813" to 6)
        assertEquals(60.0 * 6, LoadMonitor.daily(listOf(coros), debrief, today, today, listOf(watched)).single().load, 0.01)
    }

    @Test
    fun `charge de la semaine - la muscu saisie entre dans le rapport`() {
        val manual = session("manual-2026-12-01-1", today, StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 8.0))
        val report = LoadMonitor.compute(emptyList(), emptyList(), emptyList<ActivityDebriefEntity>(), today, strength = listOf(manual))
        assertEquals(120, report.weekLoad)
    }
}
