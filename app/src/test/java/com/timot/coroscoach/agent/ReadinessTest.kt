package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Formats texte COROS constatés le 14/10/2026 (valeurs d'exemple). */
class ReadinessTest {
    private val today = LocalDate.of(2026, 10, 14)

    private val sections = mapOf(
        SnapshotSection.RECOVERY to "Recovery Status\n========================\n\nRecovery: 90%\nLevel: Heavy training allowed",
        SnapshotSection.HRV to """
            HRV Assessment — Last 7 days
            ========================

            2026-10-14:
              HRV Avg: 83 ms — Normal
              Normal Range: 72 - 100 ms
              Baseline: 86 ms
            2026-10-13:
              HRV Avg: 108 ms — Above normal
              Normal Range: 73 - 99 ms
        """.trimIndent(),
        SnapshotSection.SLEEP to """
            Sleep Overview
            ========================

            2026-10-13
            Sleep Score: 87
            Main Sleep (asleep): 8h 9min
            Main Sleep Window: 2026-10-13 00:24 - 2026-10-13 08:40

            2026-10-14
            Sleep Score: 82
            Daily Sleep: 8h 10min (incl. naps)
            Main Sleep (asleep): 8h 10min
            Main Sleep Window: 2026-10-13 23:34 - 2026-10-14 08:40
        """.trimIndent(),
        SnapshotSection.RESTING_HR to "Resting Heart Rate — Last 7 days\n\n2026-10-14: 50 bpm\n2026-10-13: 50 bpm\n2026-10-12: 51 bpm",
        SnapshotSection.SCHEDULE to """
            Training Schedule
            ========================

            2026-10-14
            EF 40' + 4 lignes droites
            idInPlan: 85

            2026-10-15
            EF 30'
        """.trimIndent(),
    )

    @Test
    fun `extrait les signaux du jour`() {
        val r = ReadinessParser.parse(sections, today)
        assertEquals(90, r.recoveryPct)
        assertEquals(83, r.hrvAvg)
        assertEquals(72, r.hrvLow)
        assertEquals(100, r.hrvHigh)
        assertEquals(8 * 60 + 10, r.sleepMinutes)
        assertEquals(82, r.sleepScore)
        assertEquals(50, r.restingHr)
        assertEquals(listOf("EF 40' + 4 lignes droites"), r.todayWorkouts)
        assertEquals(emptyList<String>(), r.alerts())
        assertEquals("Récup 90 % · VFC 83 ms (72-100) · Sommeil 8 h 10 (82) · FC repos 50", r.summary())
    }

    @Test
    fun `fonctionne aussi quand les retours ligne ont disparu`() {
        val flat = sections.mapValues { (_, v) -> v.replace("\n", "") }
        val r = ReadinessParser.parse(flat, today)
        assertEquals(90, r.recoveryPct)
        assertEquals(83, r.hrvAvg)
        assertEquals(82, r.sleepScore)
        assertEquals(490, r.sleepMinutes)
    }

    @Test
    fun `detecte les signaux anormaux`() {
        val bad = Readiness(recoveryPct = 45, hrvAvg = 60, hrvLow = 72, hrvHigh = 100, sleepMinutes = 5 * 60 + 40, sleepScore = 55, restingHr = 58, restingHrAvg = 50.5)
        val alerts = bad.alerts()
        assertEquals(5, alerts.size)
        assertTrue(alerts.any { it.startsWith("VFC sous la normale") })
        assertTrue(alerts.any { it.startsWith("FC repos élevée") })
    }

    @Test
    fun `decision feu vert ou coach`() {
        val today = "2026-10-14"
        assertEquals(CheckInDecision.Outcome.GreenLight(caution = false), CheckInDecision.decide(emptyList(), WellnessEntity(today, feeling = Feeling.GOOD)))
        assertEquals(CheckInDecision.Outcome.GreenLight(caution = true), CheckInDecision.decide(emptyList(), WellnessEntity(today, feeling = Feeling.OK)))
        assertTrue(CheckInDecision.decide(emptyList(), WellnessEntity(today, feeling = Feeling.BAD)) is CheckInDecision.Outcome.AskCoach)
        assertTrue(CheckInDecision.decide(emptyList(), WellnessEntity(today, soreness = 4)) is CheckInDecision.Outcome.AskCoach)
        assertTrue(CheckInDecision.decide(emptyList(), WellnessEntity(today, pain = true, painNote = "mollet")) is CheckInDecision.Outcome.AskCoach)
        val withAlert = CheckInDecision.decide(listOf("Sommeil court (5h40)"), WellnessEntity(today, feeling = Feeling.GOOD))
        assertEquals(CheckInDecision.Outcome.AskCoach(listOf("Sommeil court (5h40)")), withAlert)
    }

    @Test
    fun `description du journal pour le coach`() {
        val text = CheckInDecision.describe(WellnessEntity("2026-10-14", feeling = Feeling.OK, fatigue = 3, pain = true, painNote = "mollet gauche"))
        assertEquals("ressenti global : moyen, fatigue 3/5, douleur (mollet gauche)", text)
    }

    @Test
    fun `nuit absente signalee sans alerte`() {
        val r = Readiness(recoveryPct = 80, restingHr = 50)
        assertTrue(r.nightMissing)
        assertEquals("Récup 80 % · FC repos 50 · ${Readiness.NIGHT_MISSING}", r.summary())
        assertTrue(r.alerts().isEmpty())
        assertFalse(Readiness(sleepMinutes = 420).nightMissing)
    }

    @Test
    fun `recup lue seule, pour l'accueil`() {
        assertEquals(62, ReadinessParser.recovery("Recovery Status\n\nRecovery: 62%\nLevel: Easy training"))
        assertEquals(null, ReadinessParser.recovery("indisponible"))
        assertEquals("Récup 62 %, charge 1,05.", com.timot.coroscoach.work.TodayRefresh.describe(com.timot.coroscoach.work.TodayRefresh.Outcome(62, 1.05)))
        assertEquals(null, com.timot.coroscoach.work.TodayRefresh.describe(com.timot.coroscoach.work.TodayRefresh.Outcome(null, null)))
    }

    @Test
    fun `COROS en erreur, panne et non nuit absente`() {
        val down = mapOf(
            SnapshotSection.SLEEP to "indisponible (HTTP 503 Service Unavailable)",
            SnapshotSection.HRV to "indisponible (pas de réponse de COROS en 30 s)",
            SnapshotSection.RECOVERY to "indisponible (HTTP 503 Service Unavailable)",
        )
        assertEquals("HTTP 503 Service Unavailable", ReadinessParser.corosFailure(down))
        // Une section lue : COROS répond, une nuit vide est une vraie nuit absente.
        assertEquals(null, ReadinessParser.corosFailure(down + (SnapshotSection.RECOVERY to "Recovery Status\n\nRecovery: 90%")))
        assertEquals(null, ReadinessParser.corosFailure(emptyMap()))
    }

    @Test
    fun `FC repos, pas de moyenne de reference sous 3 autres jours`() {
        fun withHr(vararg lines: String) =
            sections + (SnapshotSection.RESTING_HR to "Resting Heart Rate — Last 7 days\n\n" + lines.joinToString("\n"))
        // Une seule autre nuit : 56 contre 50 n'est pas une alerte, faute de base de comparaison.
        val one = ReadinessParser.parse(withHr("2026-10-14: 56 bpm", "2026-10-13: 50 bpm"), today)
        assertEquals(56, one.restingHr)
        assertEquals(null, one.restingHrAvg)
        assertEquals(emptyList<String>(), one.alerts())
        // Trois autres jours : la moyenne existe, l'écart de 6 bpm est signalé.
        val three = ReadinessParser.parse(withHr("2026-10-14: 56 bpm", "2026-10-13: 50 bpm", "2026-10-12: 50 bpm", "2026-10-11: 50 bpm"), today)
        assertEquals(50.0, three.restingHrAvg!!, 0.0)
        assertTrue(three.alerts().toString(), three.alerts().single().startsWith("FC repos élevée (56 bpm, +6"))
    }
}
