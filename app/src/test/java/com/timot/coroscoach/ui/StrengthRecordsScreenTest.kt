package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Écran « Mes records » : une base illisible se dit et se relance, elle ne passe pas pour un historique vide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class StrengthRecordsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val container = ApplicationProvider.getApplicationContext<TestCoachApp>().container
    private val empty = "Aucun exercice nommé pour l'instant : saisis une séance, ou déclare au coach les exercices d'une séance libre."

    private fun shown(text: String, substring: Boolean = false) = compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `lecture en echec - dite et relancable, jamais une liste vide`() {
        val day = LocalDate.of(2026, 12, 23)
        runBlocking { container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Squat", 5, 100.0)), day) }
        val sql = container.db.openHelper.writableDatabase
        sql.execSQL("ALTER TABLE strength_sessions RENAME TO strength_sessions_away")
        compose.setContent { MaterialTheme { StrengthRecordsScreen(container, onBack = {}, openSession = {}) } }
        compose.waitUntil(5_000) { shown("Réessayer") }
        compose.onNodeWithText("Lecture impossible", substring = true).assertExists()
        compose.onNodeWithText(empty).assertDoesNotExist()
        sql.execSQL("ALTER TABLE strength_sessions_away RENAME TO strength_sessions")
        compose.onNodeWithText("Réessayer").performClick()
        compose.waitUntil(5_000) { shown("Squat") }
        compose.onNodeWithText("Réessayer").assertDoesNotExist()
    }

    @Test
    fun `aucune seance - invite a en saisir une`() {
        compose.setContent { MaterialTheme { StrengthRecordsScreen(container, onBack = {}, openSession = {}) } }
        compose.waitUntil(5_000) { shown(empty) }
        compose.onNodeWithText("Réessayer").assertDoesNotExist()
    }
}
