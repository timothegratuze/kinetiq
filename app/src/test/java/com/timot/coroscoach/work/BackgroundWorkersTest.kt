package com.timot.coroscoach.work

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.timot.coroscoach.data.ExportWriter
import com.timot.coroscoach.data.PrivateExports
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

/** Tâches de fond (check-in, débrief, bilan) avec un faux serveur COROS : issue, statut enregistré, notification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundWorkersTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val db get() = app.container.db
    private val today = LocalDate.now().toString()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private inline fun <reified W : ListenableWorker> worker(attempt: Int = 0, vararg input: Pair<String, Any?>) =
        TestListenableWorkerBuilder<W>(app).setRunAttemptCount(attempt).setInputData(workDataOf(*input)).build()

    private fun titles(): List<String> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    @Test
    fun `check-in, COROS en panne, nouvel essai sans conclure sur la nuit`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { _, _ -> Reply.Text("Service temporarily unavailable", isError = true) }
        val first = worker<MorningCheckInWorker>(0).doWork()
        assertTrue(first is ListenableWorker.Result.Retry)
        assertNull(db.dailyChecks().get(today))
        assertEquals(emptyList<String>(), titles())
        // Dernier essai : l'athlète est prévenu que COROS ne répond pas (jamais « nuit absente »).
        val last = worker<MorningCheckInWorker>(2).doWork()
        assertTrue(last is ListenableWorker.Result.Failure)
        assertEquals(listOf("Check-in impossible"), titles())
    }

    @Test
    fun `check-in, nuit pas encore synchronisee, nouvel essai planifie`() = runBlocking {
        app.connectCoros()
        val result = worker<MorningCheckInWorker>(0).doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val retry = WorkManager.getInstance(app).getWorkInfosForUniqueWork("checkin_retry_${today}_1").get()
        assertEquals(WorkInfo.State.ENQUEUED, retry.single().state)
        assertNull(db.dailyChecks().get(today))
    }

    @Test
    fun `check-in, Keystore indisponible, nouvel essai et pas COROS non connecte`() = runBlocking {
        app.connectCoros()
        app.keystoreDown = true
        val result = worker<MorningCheckInWorker>(0).doWork()
        assertTrue(result is ListenableWorker.Result.Retry)
        assertTrue(app.coros.log.isEmpty())
    }

    @Test
    fun `check-in, session revoquee par COROS, athlete prevenu`() = runBlocking {
        app.connectCoros(validForMs = -1)
        app.coros.onToken = { Reply.Status(400, """{"error":"invalid_grant"}""") }
        runCatching { app.container.corosAuth.accessToken() }
        val result = worker<MorningCheckInWorker>(0).doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(listOf("COROS déconnecté"), titles())
    }

    /** Tour du coach interrompu par la mort du processus : statut COACH sans réponse, discussion vide. */
    private suspend fun orphanedConversation(kind: String): Long {
        val id = db.conversations().insert(ConversationEntity(title = "Interrompue", kind = kind))
        db.messages().insert(MessageEntity(conversationId = id, role = Role.USER, content = "[déclencheur]", hidden = true))
        return id
    }

    @Test
    fun `decision du check-in bloquee en COACH, reprise et feu vert`() = runBlocking {
        val conversation = orphanedConversation(ConversationKind.CHECKIN)
        db.dailyChecks().upsert(DailyCheckEntity(today, "Nuit correcte", alerts = "", todayWorkouts = "", status = DailyCheckStatus.COACH, conversationId = conversation))
        db.wellness().upsert(WellnessEntity(date = today, feeling = Feeling.GOOD))
        val result = worker<CheckInDecisionWorker>(0, CheckInDecisionWorker.KEY_DATE to today).doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val check = db.dailyChecks().get(today)!!
        assertEquals(DailyCheckStatus.LOCAL, check.status)
        assertNull(db.conversations().get(conversation))
        assertEquals(1, titles().size)
    }

    @Test
    fun `debrief bloque en COACH, repris et enregistre sans cle API`() = runBlocking {
        val conversation = orphanedConversation(ConversationKind.DEBRIEF)
        db.debriefs().upsert(
            ActivityDebriefEntity(
                labelId = "481013624102486016", date = today, sport = "run", title = "Footing", stats = "8 km",
                details = "", keySession = false, status = DebriefStatus.COACH, rpe = 4, conversationId = conversation,
            ),
        )
        val result = worker<DebriefDecisionWorker>(0, DebriefDecisionWorker.KEY_LABEL to "481013624102486016", DebriefDecisionWorker.KEY_ANALYZE to true).doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val debrief = db.debriefs().get("481013624102486016")!!
        assertEquals(DebriefStatus.LOCAL, debrief.status)
        assertEquals(4, debrief.rpe)
        assertNull(db.conversations().get(conversation))
        assertEquals(listOf("Séance enregistrée : Footing"), titles())
    }

    @Test
    fun `nouvelles seances, historique jamais notifie puis seance du jour notifiee`() = runBlocking {
        app.connectCoros()
        var records = records(run("481013624102486016", LocalDate.now().minusDays(3)))
        app.coros.onTool = { name, _ -> Reply.Text(if (name == "querySportRecords") records else "{}") }
        assertEquals(0, DebriefFlow.scan(app, app.container))
        assertEquals(DebriefStatus.BASELINE, db.debriefs().get("481013624102486016")!!.status)
        assertEquals(emptyList<String>(), titles())

        records = records(run("481013624102486016", LocalDate.now().minusDays(3)), run("481099999999999999", LocalDate.now()))
        app.container.snapshot.invalidate()
        assertEquals(1, DebriefFlow.scan(app, app.container))
        assertEquals(DebriefStatus.AWAITING, db.debriefs().get("481099999999999999")!!.status)
        assertEquals(listOf("Séance : Footing du jour"), titles())
    }

    @Test
    fun `seance de muscu notifiee une fois puis ignoree si deja saisie`() = runBlocking {
        app.connectCoros()
        var records = records(run("481013624102486016", LocalDate.now().minusDays(3)))
        app.coros.onTool = { name, _ -> Reply.Text(if (name == "querySportRecords") records else "{}") }
        assertEquals(0, DebriefFlow.scan(app, app.container))

        records = records(
            run("481013624102486016", LocalDate.now().minusDays(3)),
            strength("481088888888888888", LocalDate.now()),
        )
        app.container.snapshot.invalidate()
        assertEquals(1, DebriefFlow.scan(app, app.container))
        assertEquals(DebriefStatus.AWAITING, db.debriefs().get("481088888888888888")!!.status)
        assertEquals(listOf("Muscu : Séance muscu"), titles())

        // Déjà saisie pour une autre séance du jour : pas notifiée.
        val yesterday = LocalDate.now().minusDays(1)
        db.strength().upsert(
            listOf(
                com.timot.coroscoach.agent.StrengthParser.summarize(
                    com.timot.coroscoach.agent.StrengthEntry.placeholder("manual-$yesterday-1", yesterday),
                    emptyList(),
                    listOf(com.timot.coroscoach.agent.StrengthLabel("MTS Row", 3, reps = 10, weightKg = 50.0)),
                ),
            ),
        )
        records = records(
            run("481013624102486016", LocalDate.now().minusDays(3)),
            strength("481088888888888888", LocalDate.now()),
            strength("481077777777777777", yesterday),
        )
        app.container.snapshot.invalidate()
        assertEquals(0, DebriefFlow.scan(app, app.container))
        assertEquals(DebriefStatus.BASELINE, db.debriefs().get("481077777777777777")!!.status)
    }

    private fun strength(labelId: String, date: LocalDate) = """
        Strength — $date
           Location: Séance muscu
           Duration: 45:00 | Calories: 320 kcal
           LabelId: $labelId | SportType: 402
    """.trimIndent()

    private fun run(labelId: String, date: LocalDate) = """
        Outdoor Run — $date
           Location: ${if (date.toString() == today) "Footing du jour" else "Sortie ancienne"}
           Duration: 54:48 | Distance: 9.60 km
           Average Pace: 5:43 /km | Avg HR: 148 bpm | Calories: 921 kcal
           LabelId: $labelId | SportType: 100
    """.trimIndent()

    private fun records(vararg runs: String) = "Sport Records — test (${runs.size} records)\n========================\n\n" +
        runs.mapIndexed { i, r -> "${i + 1}. " + r.lines().joinToString("\n") }.joinToString("\n")

    @Test
    fun `bilan hebdo, export dans l'app puis purge des vieux check-ins`() = runBlocking {
        app.container.settings.update { it.copy(autoExportEnabled = true, weeklyEnabled = false, retentionMonths = 6) }
        val old = System.currentTimeMillis() - 400L * 86_400_000
        val oldCheckin = db.conversations().insert(ConversationEntity(title = "Check-in", kind = ConversationKind.CHECKIN, createdAt = old, updatedAt = old))
        db.messages().insert(MessageEntity(conversationId = oldCheckin, role = Role.ASSISTANT, content = "Feu vert", createdAt = old))
        val chat = db.conversations().insert(ConversationEntity(title = "Question", kind = ConversationKind.CHAT, createdAt = old, updatedAt = old))

        val result = worker<WeeklyReviewWorker>(0).doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        assertNotNull(PrivateExports.latest(app, ExportWriter.PREFIX))
        assertNull(db.conversations().get(oldCheckin))
        assertNotNull(db.conversations().get(chat))
    }
}
