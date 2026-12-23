package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.PendingActionEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Validation d'un lot : seul chemin d'écriture vers COROS, ce que l'athlète coche est ce qui part. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class BatchCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val sent = mutableListOf<Pair<List<Long>, Set<Long>>>()
    private val rejected = mutableListOf<Long>()

    private fun action(id: Long, title: String, status: String = ActionStatus.PENDING) = PendingActionEntity(
        id = id, conversationId = 1, toolCallId = "c$id", toolName = "createScheduledWorkout", argumentsJson = "{}", title = title, status = status,
    )

    private fun show(vararg actions: PendingActionEntity, enabled: Boolean = true) = compose.setContent {
        MaterialTheme {
            BatchCard(
                actions = actions.toList(), enabled = enabled,
                onApprove = { ids, excluded -> sent += ids to excluded },
                onApproveOne = {}, onReject = { rejected += it }, onResolve = { _, _ -> },
            )
        }
    }

    @Test
    fun `seance decochee - exclue de l'envoi, les autres partent`() {
        show(action(1, "Footing"), action(2, "Seuil"), action(3, "Sortie longue"))
        compose.onNodeWithContentDescription("Envoyer « Seuil »").performClick()
        compose.onNodeWithText("Envoyer la sélection (2)").performClick()
        assertEquals(listOf(listOf(1L, 2L, 3L) to setOf(2L)), sent.toList())
    }

    @Test
    fun `seance deja traitee - ni renvoyee ni refusee`() {
        show(action(1, "Footing", ActionStatus.EXECUTED), action(2, "Seuil"))
        compose.onNodeWithText("Tout envoyer (1)").performClick()
        assertEquals(listOf(listOf(2L) to emptySet<Long>()), sent.toList())
        compose.onNodeWithText("Tout refuser").performClick()
        compose.onNodeWithText("Refuser").performClick()
        assertEquals(listOf(2L), rejected.toList())
    }

    @Test
    fun `tout refuser - demande confirmation, annuler ne refuse rien`() {
        show(action(1, "Footing"), action(2, "Seuil"))
        compose.onNodeWithText("Tout refuser").performClick()
        compose.onNodeWithText("Refuser les 2 propositions ?").assertExists()
        assertEquals(emptyList<Long>(), rejected.toList())
        compose.onNodeWithText("Annuler").performClick()
        compose.onNodeWithText("Refuser les 2 propositions ?").assertDoesNotExist()
        assertEquals(emptyList<Long>(), rejected.toList())
        compose.onNodeWithText("Tout refuser").performClick()
        compose.onNodeWithText("Refuser").performClick()
        assertEquals(listOf(1L, 2L), rejected.toList())
    }

    @Test
    fun `tout decoche - envoi impossible`() {
        show(action(1, "Footing"))
        compose.onNodeWithContentDescription("Envoyer « Footing »").performClick()
        compose.onNodeWithText("Envoyer la sélection (0)").assertIsNotEnabled()
        assertEquals(0, sent.size)
    }

    @Test
    fun `coach occupe - ni envoi ni refus`() {
        show(action(1, "Footing"), enabled = false)
        compose.onNodeWithText("Tout envoyer (1)").assertIsNotEnabled()
        compose.onNodeWithText("Tout refuser").assertIsNotEnabled()
    }
}
