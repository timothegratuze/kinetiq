package com.timot.coroscoach.work

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.LapAnalysis
import com.timot.coroscoach.agent.LiveActivity
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Séance lue dans COROS alors qu'elle tourne encore sur la montre : rien n'est gardé avant la fin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveActivityTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val db get() = app.container.db
    private val today = LocalDate.now().toString()

    /** Phrase donnée par COROS (dépôt coroslab/COROS-MCP, ticket 32). */
    private val status = "Status: in progress. Metrics reflect data uploaded so far and will change when the activity ends."

    private val labeler get() = com.timot.coroscoach.agent.StrengthLabeler(db, app.container.strengthSync::fetchLaps) { emptyList() }

    private var records = ""
    private var summary = ""
    private var laps = "{}"

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.coros.tools = app.coros.tools + listOf("queryActivitySummary", "queryActivityLapData")
        app.coros.onTool = { name, _ ->
            Reply.Text(
                when (name) {
                    "querySportRecords" -> records
                    "queryActivitySummary" -> summary
                    "queryActivityLapData" -> laps
                    else -> "{}"
                },
            )
        }
    }

    private fun titles(): List<String> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    private fun list(vararg activities: String) = "Sport Records — test (${activities.size} records)\n\n" +
        activities.mapIndexed { i, a -> "${i + 1}. $a" }.joinToString("\n")

    private fun run(labelId: String, km: String, time: String, date: String = today) = """
        Outdoor Run — $date
           Location: Footing du jour
           Duration: $time | Distance: $km km
           Average Pace: 5:43 /km | Avg HR: 148 bpm
           LabelId: $labelId | SportType: 100
    """.trimIndent()

    private fun strength(labelId: String, time: String) = """
        Strength — $today
           Location: Séance muscu
           Duration: $time | Calories: 320 kcal
           LabelId: $labelId | SportType: 402
    """.trimIndent()

    /** Historique déjà noté : la séance suivante est une nouveauté, pas un premier passage. */
    private suspend fun baseline() {
        db.debriefs().upsert(
            ActivityDebriefEntity(
                labelId = "1", date = LocalDate.now().minusDays(9).toString(), sport = "Outdoor Run", title = "Ancienne", stats = "", details = "",
                keySession = false, status = DebriefStatus.BASELINE,
            ),
        )
    }

    private suspend fun scan(): Int {
        app.container.snapshot.invalidate()
        return DebriefFlow.scan(app, app.container)
    }

    @Test
    fun `marqueur de seance en cours, fiche et tours`() {
        assertTrue(LiveActivity.inProgress("Outdoor Run Activity Details\n$status\n\nDistance: 1.90 km"))
        assertTrue(LiveActivity.inProgress("""{"activityStatus":"in progress. Metrics reflect data uploaded so far","lapGroups":[]}"""))
        assertTrue(LiveActivity.inProgress("""{ "lapGroups": [], "activityStatus" : "$status" }"""))
        // Séance finie : COROS n'ajoute rien ; une description du champ ou une note ne trompent pas.
        assertFalse(LiveActivity.inProgress("Outdoor Run Activity Details\n\nDistance: 9.00 km"))
        assertFalse(LiveActivity.inProgress("""{"lapGroups":[{"type":2,"laps":[]}]}"""))
        assertFalse(LiveActivity.inProgress("Notes: work in progress on my form"))
        assertFalse(LapAnalysis.readable("""{"activityStatus":"$status","lapGroups":[]}"""))
        assertTrue(LapAnalysis.readable("""{"lapGroups":[]}"""))
    }

    @Test
    fun `sortie lue avant la fin, ni debrief ni fiche, puis reprise entiere`() = runBlocking {
        app.connectCoros()
        baseline()
        val race = db.races().insert(RaceEntity(name = "10 km du parc", date = today, distanceKm = 10.0))
        records = list(run("481000000000000002", "1.90", "10:52"))
        summary = "Outdoor Run Activity Details\n$status\n\nDistance: 1.90 km\nTraining Load: 9"
        assertEquals(0, scan())
        assertNull(db.debriefs().get("481000000000000002"))
        assertNull(db.details().get("481000000000000002"))
        assertNull(db.races().get(race)!!.resultSeconds)
        assertEquals(emptyList<String>(), titles())

        // Même identifiant, séance finie : prise comme une nouvelle, avec ses vraies mesures.
        records = list(run("481000000000000002", "9.00", "51:27"))
        summary = "Outdoor Run Activity Details\n\nDistance: 9.00 km\nTraining Load: 61"
        assertEquals(1, scan())
        assertTrue(db.debriefs().get("481000000000000002")!!.stats.startsWith("9.00 km · 51:27"))
        assertEquals(61, db.details().get("481000000000000002")!!.corosLoad)
        assertEquals(51 * 60 + 27, db.races().get(race)!!.resultSeconds)
        assertEquals(listOf("Course : 10 km du parc"), titles())
    }

    @Test
    fun `course de plus d'un jour, relue apres hier jusqu'a sa fin`() = runBlocking {
        app.connectCoros()
        app.coros.dates = mapOf("querySportRecords" to listOf("startDate", "endDate"))
        baseline()
        val id = "481000000000000006"
        val race = db.races().insert(RaceEntity(name = "Backyard du parc", date = today))
        records = list(run(id, "120.60", "20:10:00"))
        summary = "Outdoor Run Activity Details\n$status\n"
        assertEquals(0, scan())

        // Deux jours après son départ, hors de la fenêtre d'hier. Fiche illisible : rien ne dit qu'elle est finie.
        app.clock.set(LocalDate.now().plusDays(2).atTime(9, 0))
        val answer = app.coros.onTool
        app.coros.onTool = { name, bearer -> if (name == "queryActivitySummary") Reply.Text("indisponible", isError = true) else answer(name, bearer) }
        assertEquals(0, scan())
        assertNull(db.debriefs().get(id))
        app.coros.onTool = answer
        // Finie, et relue.
        records = list(run(id, "201.00", "31:00:00"), run("481000000000000007", "8.00", "45:00"))
        summary = "Outdoor Run Activity Details\n\nDistance: 201.00 km\nTraining Load: 900"
        assertEquals(1, scan())
        fun asked() = app.coros.calls.last { it.first == "querySportRecords" }.second["startDate"].toString().trim('"')
        assertEquals(today.replace("-", ""), asked())
        assertEquals(DebriefStatus.AWAITING, db.debriefs().get(id)!!.status)
        assertEquals(31 * 3600, db.races().get(race)!!.resultSeconds)
        assertEquals(listOf("Course : Backyard du parc"), titles())
        // Une autre séance de ce jour-là, jamais vue en cours : notée sans rien demander.
        assertEquals(DebriefStatus.BASELINE, db.debriefs().get("481000000000000007")!!.status)
        // Plus rien en cours : retour à la fenêtre d'hier.
        scan()
        assertEquals(LocalDate.now().plusDays(1).toString().replace("-", ""), asked())
    }

    @Test
    fun `seance dont COROS n'aura jamais la fin, notee avec ce qu'il a`() = runBlocking {
        app.connectCoros()
        baseline()
        records = list(run("481000000000000008", "6.00", "35:00"))
        summary = "Outdoor Run Activity Details\n$status\n"
        assertEquals(0, scan())
        app.clock.set(LocalDate.now().plusDays(4).atTime(9, 0))
        assertEquals(0, scan())
        app.clock.set(LocalDate.now().plusDays(5).atTime(9, 0))
        assertEquals(1, scan())
        assertTrue(db.debriefs().get("481000000000000008")!!.stats.startsWith("6.00 km · 35:00"))
        assertNull(app.container.syncMemo.live())
    }

    @Test
    fun `muscu declaree pendant qu'elle tourne, series partielles jamais figees`() = runBlocking {
        app.connectCoros()
        val id = "481000000000000009"
        db.metrics().upsertActivities(listOf(com.timot.coroscoach.data.db.ActivityLogEntity(id, today, "Strength", "Séance muscu", sportType = "402")))
        fun sets(n: Int, live: Boolean) = (if (live) """{"activityStatus":"$status",""" else "{") + """"lapGroups":[{"type":2,"laps":[""" +
            List(n) { """{"exerciseNameKey":"Whole Body","reps":5,"time":30,"weight":100000}""" }.joinToString(",") + "]}]}"
        laps = sets(2, live = true)
        val day = LocalDate.now()
        val squat = com.timot.coroscoach.agent.StrengthLabel("Squat", 2)
        val refused = labeler.label(day, id, listOf(squat))
        assertTrue(refused, refused.contains("encore en cours sur la montre"))
        assertTrue(labeler.describe(day).contains("encore en cours sur la montre"))
        assertNull(db.strength().get(id))
        // Tout est déclaré (séance en salle) : enregistré, sans les séries partielles de la montre.
        labeler.label(day, id, listOf(squat.copy(sets = 1, reps = 5, weightKg = 90.0)))
        assertEquals(1, db.strength().get(id)!!.sets)
        assertEquals(450.0, db.strength().get(id)!!.tonnageKg, 0.01)
        // Séance finie : les séries de la montre servent de nouveau.
        laps = sets(5, live = false)
        labeler.label(day, id, listOf(squat))
        assertEquals(5, db.strength().get(id)!!.sets)
    }

    @Test
    fun `muscu corrigee dans COROS, series relues meme si la premiere relecture echoue`() = runBlocking {
        app.connectCoros()
        baseline()
        val id = "481000000000000010"
        fun sets(n: Int) = """{"lapGroups":[{"type":2,"laps":[""" +
            List(n) { """{"exerciseNameKey":"Whole Body","reps":5,"time":30,"weight":100000}""" }.joinToString(",") + "]}]}"
        summary = "Strength Activity Details\n"
        records = list(strength(id, "12:00"))
        laps = sets(2)
        assertEquals(1, scan())
        app.container.strengthSync.enrich(since = today)
        assertEquals(2, db.strength().get(id)!!.sets)
        // Mesures changées, tours pas encore complets : la prochaine lecture recommence.
        records = list(strength(id, "48:00"))
        laps = """{"activityStatus":"$status","lapGroups":[]}"""
        scan()
        assertEquals(2, db.strength().get(id)!!.sets)
        laps = sets(5)
        scan()
        assertEquals(5, db.strength().get(id)!!.sets)
    }

    @Test
    fun `tours encore en cours malgre une fiche sans marqueur, rien de garde`() = runBlocking {
        app.connectCoros()
        baseline()
        records = list(run("481000000000000003", "1.20", "7:01"))
        summary = "Outdoor Run Activity Details\n\nDistance: 1.20 km"
        laps = """{"activityStatus":"$status","lapGroups":[{"type":10,"laps":[{"distance":100000,"time":343.0,"avgPace":343.0,"avgHr":140}]}]}"""
        assertEquals(0, scan())
        assertNull(db.debriefs().get("481000000000000003"))
        assertNull(db.details().get("481000000000000003"))
    }

    @Test
    fun `mesures changees apres coup, relues sans toucher au ressenti`() = runBlocking {
        app.connectCoros()
        baseline()
        records = list(run("481000000000000004", "3.10", "18:02"))
        summary = "Outdoor Run Activity Details\n\nDistance: 3.10 km\nTraining Load: 14"
        assertEquals(1, scan())
        db.debriefs().upsert(db.debriefs().get("481000000000000004")!!.copy(rpe = 6, note = "jambes lourdes", status = DebriefStatus.LOCAL))

        records = list(run("481000000000000004", "9.00", "51:27"))
        summary = "Outdoor Run Activity Details\n\nDistance: 9.00 km\nTraining Load: 61"
        assertEquals(0, scan())
        val debrief = db.debriefs().get("481000000000000004")!!
        assertTrue(debrief.stats.startsWith("9.00 km · 51:27"))
        assertTrue("9.00 km" in debrief.details)
        assertEquals(6, debrief.rpe)
        assertEquals("jambes lourdes", debrief.note)
        assertEquals(DebriefStatus.LOCAL, debrief.status)
        assertEquals(61, db.details().get("481000000000000004")!!.corosLoad)

        // Mesures inchangées : aucune relecture de la fiche.
        val reads = app.coros.count("tools/call:queryActivitySummary")
        assertEquals(0, scan())
        assertEquals(reads, app.coros.count("tools/call:queryActivitySummary"))
    }

    @Test
    fun `muscu en cours sur la montre, series relues a la fin`() = runBlocking {
        app.connectCoros()
        baseline()
        fun sets(n: Int, live: Boolean) = buildString {
            append("{")
            if (live) append(""""activityStatus":"$status",""")
            append(""""lapGroups":[{"type":2,"laps":[""")
            append(List(n) { """{"exerciseNameKey":"Whole Body","reps":5,"time":30,"weight":100000}""" }.joinToString(","))
            append("]}]}")
        }
        records = list(strength("481000000000000005", "12:00"))
        summary = "Strength Activity Details\n$status\n"
        laps = sets(2, live = true)
        assertEquals(0, scan())
        assertEquals(0, app.container.strengthSync.enrich(since = today))
        assertNull(db.strength().get("481000000000000005"))

        records = list(strength("481000000000000005", "48:00"))
        summary = "Strength Activity Details\n"
        laps = sets(5, live = false)
        assertEquals(1, scan())
        assertEquals(1, app.container.strengthSync.enrich(since = today))
        assertEquals(5, db.strength().get("481000000000000005")!!.sets)
        assertNotNull(db.debriefs().get("481000000000000005"))
    }
}
