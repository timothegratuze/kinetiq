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
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Tâches de fond sur l'horloge de l'app ([com.timot.coroscoach.AppContainer.clock]) : le jour traité est celui de
 * l'horloge, lu une fois, y compris juste après minuit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClockedWorkersTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val db get() = app.container.db

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun titles(): List<String> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    @Test
    fun `check-in - jour de l'horloge de l'app, pas celui du systeme`() = runBlocking {
        app.clock.set(LocalDateTime.of(2026, 3, 10, 6, 30))
        app.connectCoros()
        val result = TestListenableWorkerBuilder<MorningCheckInWorker>(app).build().doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        // Nuit pas encore synchronisée : nouvel essai planifié pour le 10 mars.
        val retry = WorkManager.getInstance(app).getWorkInfosForUniqueWork("checkin_retry_2026-03-10_1").get()
        assertEquals(WorkInfo.State.ENQUEUED, retry.single().state)
        assertNull(db.dailyChecks().get("2026-03-10"))
    }

    @Test
    fun `briefing de course - du jour J-2 au jour J selon l'horloge`() = runBlocking {
        db.races().insert(RaceEntity(name = "10 km de Saint André", date = "2026-03-12"))
        app.clock.set(LocalDateTime.of(2026, 3, 9, 20, 0))
        assertEquals(emptyList<String>(), RaceFlow.dueBriefs(app.container).map { it.name })
        app.clock.set(LocalDateTime.of(2026, 3, 10, 20, 0))
        assertEquals(listOf("10 km de Saint André"), RaceFlow.dueBriefs(app.container).map { it.name })
        app.clock.set(LocalDateTime.of(2026, 3, 13, 8, 0))
        assertEquals(emptyList<String>(), RaceFlow.dueBriefs(app.container).map { it.name })
    }

    @Test
    fun `detection des seances apres minuit - la seance de la veille est encore notifiee`() = runBlocking {
        app.clock.set(LocalDateTime.of(2026, 3, 11, 0, 20))
        app.connectCoros()
        var records = records(run("481013624102486016", LocalDate.of(2026, 3, 7)))
        app.coros.onTool = { name, _ -> Reply.Text(if (name == "querySportRecords") records else "{}") }
        assertEquals(0, DebriefFlow.scan(app, app.container))

        // Séance du 10 (la veille de l'horloge) et du 9 (avant-veille) arrivées ensemble.
        records = records(
            run("481013624102486016", LocalDate.of(2026, 3, 7)),
            run("481055555555555555", LocalDate.of(2026, 3, 9)),
            run("481099999999999999", LocalDate.of(2026, 3, 10)),
        )
        app.container.snapshot.invalidate()
        assertEquals(1, DebriefFlow.scan(app, app.container))
        assertEquals(DebriefStatus.AWAITING, db.debriefs().get("481099999999999999")!!.status)
        assertEquals(DebriefStatus.BASELINE, db.debriefs().get("481055555555555555")!!.status)
        assertEquals(listOf("Séance : Footing de 2026-03-10"), titles())
    }

    @Test
    fun `titre de discussion date selon l'horloge`() = runBlocking {
        app.clock.set(LocalDateTime.of(2026, 3, 10, 23, 59))
        val id = app.container.runner.newConversation(AgentMode.CHAT)
        assertEquals("Discussion du 10 mars 2026", db.conversations().get(id)!!.title)
    }

    private fun run(labelId: String, date: LocalDate) = """
        Outdoor Run — $date
           Location: Footing de $date
           Duration: 54:48 | Distance: 9.60 km
           Average Pace: 5:43 /km | Avg HR: 148 bpm | Calories: 921 kcal
           LabelId: $labelId | SportType: 100
    """.trimIndent()

    private fun records(vararg runs: String) = "Sport Records — test (${runs.size} records)\n========================\n\n" +
        runs.mapIndexed { i, r -> "${i + 1}. " + r.lines().joinToString("\n") }.joinToString("\n")
}
