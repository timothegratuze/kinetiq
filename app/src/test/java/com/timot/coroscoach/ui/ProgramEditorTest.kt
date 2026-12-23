package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.timot.coroscoach.agent.ProgramExercise
import com.timot.coroscoach.agent.StrengthProgram
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Séance type modifiée à la main : ordre, séries, exercices, retrait. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class ProgramEditorTest {
    @get:Rule
    val compose = createComposeRule()

    private val legs = StrengthProgram(4, "Jambes", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 1), ProgramExercise("Mollets", 3)))
    private val saved = mutableListOf<StrengthProgram>()
    private var archived = 0
    private var left = 0

    private fun open(program: StrengthProgram = legs) = compose.setContent {
        MaterialTheme { ProgramEditor(program, known = emptyList(), onBack = { left++ }, onSave = { saved += it }, onArchive = if (program.id == 0L) null else ({ archived++ })) }
    }

    @Test
    fun `ordre, series et retrait - enregistres seulement a la demande`() {
        open()
        compose.onNodeWithContentDescription("Monter Squat").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Descendre Mollets").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Une série de moins, Fentes").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Une série de plus, Fentes").performClick()
        compose.onNodeWithContentDescription("Monter Mollets").performClick()
        compose.onNodeWithContentDescription("Retirer Squat").performClick()
        assertEquals(0, saved.size)
        compose.onNodeWithText("Enregistrer").performClick()
        assertEquals(listOf(legs.copy(exercises = listOf(ProgramExercise("Mollets", 3), ProgramExercise("Fentes", 2)))), saved)
    }

    @Test
    fun `retour apres une modification - confirme avant de l'abandonner`() {
        open()
        compose.onNodeWithContentDescription("Une série de plus, Squat").performClick()
        compose.onNodeWithContentDescription("Retour").performClick()
        assertEquals(0, left)
        compose.onNodeWithText("Abandonner").performClick()
        assertEquals(1, left)
        assertEquals(0, saved.size)
    }

    @Test
    fun `retirer la seance type - confirme, et impossible pour une nouvelle`() {
        open()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Retirer cette séance type"))
        compose.onNodeWithText("Retirer cette séance type").performClick()
        assertEquals(0, archived)
        compose.onNodeWithText("Elle ne sera plus proposée. Tes séances passées et tes records restent.").assertExists()
        compose.onNodeWithText("Retirer").performClick()
        assertEquals(1, archived)
    }

    @Test
    fun `nouvelle seance type vide - rien a enregistrer`() {
        open(StrengthProgram(title = "", exercises = emptyList()))
        compose.onNodeWithText("Nouvelle séance type").assertExists()
        compose.onNodeWithText("Enregistrer").assertIsNotEnabled()
        compose.onNodeWithText("Ajouter un exercice").assertIsEnabled()
        compose.onNodeWithText("Retirer cette séance type").assertDoesNotExist()
    }
}
