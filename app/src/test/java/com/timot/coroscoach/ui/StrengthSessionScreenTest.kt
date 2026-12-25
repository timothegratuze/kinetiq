package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.agent.StrengthSync
import com.timot.coroscoach.agent.StrengthTest
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Écran « Séance de muscu » ouvert sur une séance libre de la montre : un nom à saisir par exercice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h3000dp")
class StrengthSessionScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val day = "2026-12-18"

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Ouvre l'écran sur la séance du jour, dont COROS donne les tours [laps]. */
    private fun open(laps: String) {
        runBlocking {
            app.connectCoros()
            app.coros.tools = app.coros.tools + StrengthSync.LAP_TOOL
            app.coros.onTool = { name, _ -> FakeCoros.Reply.Text(if (name == StrengthSync.LAP_TOOL) laps else "{}") }
            app.container.db.metrics().upsertActivities(listOf(ActivityLogEntity("4820", day, "Strength", "Musculation", 3121, sportType = "402")))
        }
        compose.setContent { MaterialTheme { StrengthSessionScreen(app.container, onBack = {}, openRecords = {}, initialDate = day) } }
        compose.waitUntil(5_000) { shown("Exercice 1") }
    }

    @Test
    fun `seance numerotee - un bloc par exercice, zone affichee tant qu'il n'a pas de nom`() {
        open(StrengthTest().numbered("Chest" to listOf(10 to 40.0, 8 to 45.0, 6 to 50.0), "Legs/Hips" to listOf(12 to 0.0), null to listOf(20 to 0.0)))
        compose.onNodeWithText("Exercice 3").assertExists()
        compose.onNodeWithText("Exercice 4").assertDoesNotExist()
        compose.onNodeWithText("Zone COROS : Pectoraux").assertExists()
        compose.onNodeWithText("Zone COROS : Jambes / hanches").assertExists()
        compose.onAllNodesWithText("Zone COROS", substring = true).assertCountEquals(2)
        compose.onNodeWithText("Exercice 1").performTextInput("Développé couché")
        compose.onNodeWithText("Zone COROS : Pectoraux").assertDoesNotExist()
        compose.onNodeWithText("Pectoraux").assertExists()
        compose.onNodeWithText("Enregistrer la séance").performClick()
        compose.waitUntil(5_000) { runBlocking { app.container.db.strength().get("4820") } != null }
        val session = runBlocking { app.container.db.strength().get("4820")!! }
        assertEquals(listOf("Développé couché" to 3), StrengthParser.exercises(session).map { it.name to it.sets })
    }

    @Test
    fun `seance d'avant les numeros - un bloc par charge, sans zone`() {
        open(StrengthTest().free)
        // 70 kg, poids du corps, 20, 50, 60 puis 10 kg.
        compose.onNodeWithText("Exercice 6").assertExists()
        compose.onNodeWithText("Exercice 7").assertDoesNotExist()
        compose.onAllNodesWithText("Zone COROS", substring = true).assertCountEquals(0)
    }
}
