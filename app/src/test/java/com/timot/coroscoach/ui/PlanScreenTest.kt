package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.PlanRow
import com.timot.coroscoach.agent.PlanView
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Onglet Plan : la muscu du jour s'ouvre en salle, chaque semaine dit où en est la muscu, et une natation a une durée réaliste. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h1200dp")
class PlanScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: TestCoachApp get() = ApplicationProvider.getApplicationContext()
    private var opened = 0

    private fun done(date: LocalDate) = StrengthSessionEntity("manual-$date-1", date.toString(), 0.0, 3, 15, 0, "[]")

    /** Écran avec, dans COROS, une séance aujourd'hui (muscu par défaut) ; une séance de muscu visée par semaine. */
    private fun show(title: String = "Muscu jambes", details: String = "Estimated Time: 1:00:00") {
        val today = LocalDate.now()
        app.coros.onTool = { name, _ -> FakeCoros.Reply.Text(if (name == SnapshotSection.SCHEDULE.tool) "$today\n$title\n$details\n" else "{}") }
        runBlocking {
            app.connectCoros()
            app.container.settings.update { it.copy(strengthSessions = 1) }
        }
        compose.setContent { MaterialTheme { PlanScreen(app.container, openChat = {}, openGym = { opened++ }) } }
        compose.waitUntil(20_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `muscu du jour - Demarrer ouvre la seance en salle`() {
        show()
        compose.onNodeWithText("Démarrer").performScrollTo().performClick()
        assertEquals(1, opened)
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Muscu : 1 prévue sur 1 visée").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `muscu deja faite aujourd'hui - plus rien a demarrer`() {
        runBlocking { app.container.db.strength().upsert(listOf(done(LocalDate.now()))) }
        show()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Muscu : 1 faite sur 1 visée").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Démarrer").assertDoesNotExist()
    }

    @Test
    fun `natation du jour - duree d'apres les natations faites`() {
        val swims = (2L..4L).map { LocalDate.now().minusDays(it * 7).toString() }.map { ActivityLogEntity("swim-$it", it, "Pool Swim", "Piscine", 2000, 1.0) }
        runBlocking { app.container.db.metrics().upsertActivities(swims) }
        show("Natation technique", "Distance: 1.20 km\nEstimated Time: 7:00")
        compose.waitUntil(20_000) { compose.onAllNodesWithText("1,2 km · ≈ 40 min").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(20_000) { compose.onAllNodesWithText("40 min prévues").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Natation technique").performScrollTo().performClick()
        compose.onNodeWithText("Durée affichée : ≈ 40 min d'après les dernières natations faites, pauses comprises.").assertExists()
    }

    @Test
    fun `ligne de muscu d'une semaine`() {
        val today = LocalDate.of(2026, 12, 23) // mercredi
        fun week(vararg rows: Pair<String, String>) = PlanView.weeks(rows.map { (date, title) -> PlanRow(title, null, "", isoDate = date) }).single()
        val two = Settings(strengthPriority = "RUN", strengthSessions = 2)
        val current = week("2026-12-23" to "Muscu jambes", "2026-12-26" to "Sortie longue")

        assertEquals("Muscu : 1 prévue sur 2 visées · 1 à placer", strengthLine(current, null, emptyList(), two, today))
        assertEquals("Muscu : 1 faite, 1 prévue sur 2 visées", strengthLine(current, null, listOf(done(today.minusDays(2))), two, today))
        // Faite aujourd'hui : la séance prévue ce jour-là ne compte pas deux fois.
        assertEquals("Muscu : 1 faite sur 2 visées · 1 à placer", strengthLine(current, null, listOf(done(today)), two, today))

        val run = week("2026-12-26" to "Sortie longue")
        assertEquals("Muscu : aucune prévue sur 2 visées · 2 à placer", strengthLine(run, null, listOf(done(today.minusDays(9))), two, today))
        assertNull("athlète sans muscu", strengthLine(run, null, emptyList(), two, today))
        assertNull("réglages pas encore lus", strengthLine(current, null, emptyList(), null, today))

        // Semaine à venir : dite seulement si une muscu y est déjà prévue.
        assertNull(strengthLine(week("2026-12-30" to "Footing"), null, listOf(done(today)), two, today))
        assertEquals("Muscu : 1 prévue sur 2 visées · 1 à placer", strengthLine(week("2026-12-30" to "Muscu haut"), null, listOf(done(today)), two, today))
        assertNull("semaine passée", strengthLine(week("2026-12-16" to "Muscu haut"), null, listOf(done(today)), two, today))
    }
}
