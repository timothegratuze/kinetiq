package com.timot.coroscoach.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.StrengthSync
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** « Nouvelle FC max » dans les propositions de l'accueil, depuis la vraie synchro COROS jusqu'au profil. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class HrMaxCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: TestCoachApp get() = ApplicationProvider.getApplicationContext()
    private val db get() = app.container.db
    private val today = LocalDate.now()

    /** Synchro du Suivi (4 semaines) : COROS liste [runs], et donne à toute course dix tours d'un km, 198 bpm au dernier. */
    private suspend fun sync(vararg runs: Pair<String, LocalDate>) {
        val records = "Sport Records — test (${runs.size} records)\n\n" + runs.withIndex().joinToString("\n") { (i, run) ->
            """
            ${i + 1}. Outdoor Run — ${run.second}
               Location: 10 km du parc
               Duration: 40:00 | Distance: 10.00 km
               Average Pace: 4:00 /km | Avg HR: 181 bpm
               LabelId: ${run.first} | SportType: 100
            """.trimIndent()
        }
        val laps = List(10) { i -> """{"lapIndex":${i + 1},"distance":100000,"time":240.0,"avgPace":240.0,"avgHr":${176 + i},"maxHr":${189 + i},"mode":0}""" }
        app.connectCoros()
        app.coros.tools = app.coros.tools + listOf("queryActivitySummary", StrengthSync.LAP_TOOL)
        app.coros.onTool = { name, _ ->
            FakeCoros.Reply.Text(
                when (name) {
                    "querySportRecords" -> records
                    "queryActivitySummary" -> "Outdoor Run Activity Details\n\nDistance: 10.00 km\nTraining Load: 120"
                    StrengthSync.LAP_TOOL -> """{"lapGroups":[{"type":2,"laps":[${laps.joinToString(",")}]}]}"""
                    else -> "{}"
                },
            )
        }
        app.container.dashboardSync.sync(weeks = 4, force = true)
    }

    private fun waitFor(text: String, shown: Boolean = true) =
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == shown }

    /** Accueil : la ligne des propositions, dépliée. */
    private fun open() {
        compose.setContent { MaterialTheme { ProposalsCard(app.container) } }
        waitFor("1 proposition à valider")
        compose.onNodeWithText("1 proposition à valider").performClick()
        compose.onNodeWithText("Nouvelle FC max").assertIsDisplayed()
    }

    private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))

    @Test
    fun `atteinte dans deux seances synchronisees - proposee, puis ecrite dans le profil`() {
        runBlocking {
            db.profile().upsert(AthleteProfileEntity(zones = "Seuil COROS : 4:25/km\nFC max 190"))
            sync("7001" to today.minusDays(9), "7002" to today.minusDays(2))
        }
        open()
        compose.onNodeWithText("FC max de 198 bpm relevée le ${day(today.minusDays(2))}, au-dessus de celle du profil (190 bpm).").assertIsDisplayed()
        compose.onNodeWithText("Mettre à jour le profil").performClick()
        waitFor("Nouvelle FC max", shown = false)
        assertEquals("Seuil COROS : 4:25/km\nFC max 198", runBlocking { db.profile().get()!!.zones })
    }

    @Test
    fun `seances gardees sans la FC max de leurs tours - relues par la synchro, meme avant la periode affichee`() {
        val before = List(10) { i -> """{"d":1000.0,"s":240.0,"p":240.0,"h":${176 + i}}""" }.joinToString(",", "[", "]")
        runBlocking {
            listOf("7003" to today.minusDays(100), "7004" to today.minusDays(60)).forEach { (id, date) ->
                db.metrics().upsertActivities(listOf(ActivityLogEntity(id, "$date", "Outdoor Run", "10 km du parc", 2400, 10.0, 181, "100")))
                db.details().upsert(ActivityDetailEntity(id, "$date", laps = before))
            }
            sync()
        }
        open()
        compose.onNodeWithText("FC max de 198 bpm relevée le ${day(today.minusDays(60))}, absente du profil.").assertIsDisplayed()
    }
}
