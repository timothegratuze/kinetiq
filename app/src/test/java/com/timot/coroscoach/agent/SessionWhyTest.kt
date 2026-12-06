package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionWhyTest {
    private fun action(id: Long, date: String, name: String, reason: String?, result: String? = null) = PendingActionEntity(
        id = id, conversationId = 1, toolCallId = "c$id", toolName = "createScheduledWorkout",
        argumentsJson = """{"date":"$date","course":{"courseName":"$name","sportType":1,"sections":[]}}""",
        title = name, reason = reason, status = ActionStatus.EXECUTED, resultText = result,
    )

    private val weeks = listOf(
        FrameWeekEntity(1, "2026-10-26", "SPECIFIC", targetKm = 41.0, longRunMaxMin = 90, keys = "VO2,THRESHOLD,LONG", why = "Spécifique", adjustedThresholdSec = 252, adjustmentReason = "tendon"),
        FrameWeekEntity(1, "2026-11-02", "TAPER", targetKm = 33.0, longRunMaxMin = 72, keys = "RACE_PACE,LONG", why = "Affûtage"),
    )

    @Test
    fun `type de seance d'apres le nom`() {
        assertEquals(Slot.THRESHOLD, SessionWhy.slot("Seuil 4 x 6' (r 2')"))
        assertEquals(Slot.VO2, SessionWhy.slot("10 x 400 m VMA"))
        assertEquals(Slot.LONG_PACE, SessionWhy.slot("SL 1h06 dont 5 x 3' VMA"))
        assertEquals(Slot.LONG, SessionWhy.slot("Sortie longue 14 km"))
        assertNull(SessionWhy.slot("EF 40' + 4 lignes droites"))
    }

    @Test
    fun `raison retrouvee par idInPlan, sinon date et nom, texte complet`() {
        val reasons = SessionWhy.reasons(
            listOf(
                action(1, "20261028", "Seuil 4 x 6'", "Allège le 2 x 20' pour le tendon.", "Created. idInPlan: 412"),
                action(2, "20261029", "Footing EF 45'", "Assimilation entre deux séances clés."),
                action(3, "20261030", "Sans raison", null),
            ),
        )
        val wednesday = PlanRow("Seuil 4 x 6'", null, "", isoDate = "2026-10-28", idInPlan = 412)
        assertEquals("Allège le 2 x 20' pour le tendon.", reasons.of(wednesday.copy(title = "Nom changé dans COROS")))
        val thursday = PlanRow("Footing EF 45'", null, "", isoDate = "2026-10-29", idInPlan = 500)
        assertEquals("Assimilation entre deux séances clés.", reasons.of(thursday))
        assertEquals(
            "Semaine 1/2 de la charpente : Spécifique, 41 km de course visés.\n" +
                "Repousser le seuil : effort soutenu, tenable environ une heure, découpé en fractions.\n" +
                "Allure au seuil de référence : 4:12/km.\n" +
                "Raison du coach : Allège le 2 x 20' pour le tendon.",
            SessionWhy.text(wednesday, weeks, 250, reasons.of(wednesday)),
        )
        // Footing hors charpente sans raison : rien à dire ; muscu dans la charpente : semaine seule.
        assertNull(SessionWhy.text(PlanRow("EF 40'", null, "", isoDate = "2026-12-01"), weeks, 250, null))
        assertEquals(
            "Semaine 2/2 de la charpente : Affûtage, 33 km de course visés.",
            SessionWhy.text(PlanRow("Muscu A", null, "", isoDate = "2026-11-03"), weeks, 250, null),
        )
    }
}
