package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.PendingActionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwapPlannerTest {
    private fun library(id: Long, workoutId: String, title: String) = PendingActionEntity(
        id = id, conversationId = 1, toolCallId = "c$id", toolName = "scheduleWorkout", title = title,
        argumentsJson = """{"workoutId":"$workoutId","date":"20261104"}""", status = ActionStatus.EXECUTED, resultText = "Scheduled.",
    )

    private val muscuRow = PlanRow("Muscu haut du corps", null, "Estimated Time: 40:00", isoDate = "2026-11-04")
    private val swimRow = PlanRow("Natation S2", null, "Estimated Time: 35:00", isoDate = "2026-11-04")

    @Test
    fun `muscu et natation de la bibliotheque le meme jour, distinguees par le nom`() {
        val muscu = library(1, "481121633940193680", "Muscu haut du corps")
        val swim = library(2, "481121633940193679", "Natation S2 mercredi")
        val known = SwapPlanner.known(listOf(muscuRow, swimRow), listOf(muscu, swim))
        assertEquals("481121633940193680", known.getValue(muscuRow).args["workoutId"].toString().trim('"'))
        assertEquals("481121633940193679", known.getValue(swimRow).args["workoutId"].toString().trim('"'))
    }

    @Test
    fun `une seule seance de bibliotheque ce jour-la, attribuee seulement a la ligne du meme genre`() {
        val known = SwapPlanner.known(listOf(muscuRow, swimRow), listOf(library(1, "481121633940193680", "Muscu haut du corps")))
        assertEquals(setOf(muscuRow), known.keys)
        assertNull(known[swimRow])
    }
}
