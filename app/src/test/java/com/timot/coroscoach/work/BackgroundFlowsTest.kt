package com.timot.coroscoach.work

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.Taper
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.mcp.CorosUnavailableException
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Vrais flux de fond (check-in, débrief, synchro, notification du soir) avec le faux COROS et la fausse IA :
 * tâche arrêtée pendant le tour du coach, panne COROS, alerte signalée une seule fois.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundFlowsTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val coros get() = app.coros
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val today = LocalDate.now().toString()

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Matin : le soir, le check-in ne demande plus d'avis (CheckInTiming).
        app.clock.set(LocalDate.parse(today).atTime(7, 30))
    }

    /** Séance « Seuil 4 x 6' » écrite par l'app pour [date], idInPlan 412. */
    private suspend fun writtenThreshold(date: String) {
        val conv = container.db.conversations().insert(com.timot.coroscoach.data.db.ConversationEntity(title = "Semaine"))
        container.db.actions().insert(
            com.timot.coroscoach.data.db.PendingActionEntity(
                conversationId = conv, toolCallId = "w1", toolName = "createScheduledWorkout", title = "Seuil 4 x 6'",
                argumentsJson = """{"date":"${date.replace("-", "")}","course":{"courseName":"Seuil 4 x 6'","courseDescription":"Au seuil.","sportType":1,"sections":[""" +
                    """{"intervalGroup":true,"repeats":4,"sets":[{"sectionType":2,"targetType":2,"targetValue":360,"intensityType":2,"intensityValueStart":250,"intensityValueEnd":255},""" +
                    """{"sectionType":3,"targetType":2,"targetValue":120}]}]}}""",
                status = com.timot.coroscoach.data.db.ActionStatus.EXECUTED, resultText = "Created. idInPlan: 412",
            ),
        )
    }

    private fun schedule(text: String) {
        coros.onTool = { name, _ -> Reply.Text(if (name == "queryTrainingSchedule") text else "{}") }
    }

    private fun checkInNotification() = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(Notifier.CHECKIN_ID)

    @Test
    fun `check-in - seance deplacee dans COROS, plus celle du jour, jamais allegee`() = runBlocking {
        withCoach()
        writtenThreshold(today)
        // Avancée à la veille par l'athlète : le calendrier du jour n'a plus que natation et muscu.
        schedule("$today\nNatation S3 - Éducatifs\nidInPlan: 500\n\n$today\nMuscu A\nidInPlan: 501")
        container.db.dailyChecks().upsert(DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "Natation S3 - Éducatifs\nMuscu A"))
        CheckInFlow.decide(app, container, today)
        assertTrue(container.db.actions().all().none { it.argumentsJson.contains("(allégée)") })
        // Séances du jour inconnues de l'app : le coach, comme avant.
        assertEquals(1, coros.count("llm"))
    }

    @Test
    fun `check-in - seance avancee a aujourd'hui dans COROS, retrouvee par son numero et allegee a la date du jour`() = runBlocking {
        withCoach()
        writtenThreshold(LocalDate.parse(today).plusDays(1).toString())
        schedule("$today\nSeuil 4 x 6'\nidInPlan: 412")
        container.db.dailyChecks().upsert(DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "Seuil 4 x 6'"))
        CheckInFlow.decide(app, container, today)
        val proposal = container.db.actions().pending(container.db.dailyChecks().get(today)!!.conversationId!!).single()
        assertTrue(proposal.argumentsJson, proposal.argumentsJson.contains("\"date\":\"${today.replace("-", "")}\""))
    }

    @Test
    fun `check-in rempli apres la seance ou le soir - ressenti note sans discussion, douleur au coach avec l'heure`() = runBlocking {
        withCoach()
        val check = DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "EF 45 min")
        container.db.metrics().upsertActivities(
            listOf(com.timot.coroscoach.data.db.ActivityLogEntity(labelId = "1", date = today, sport = "Outdoor Run", title = "EF 45 min", durationSeconds = 2700, distanceKm = 8.0)),
        )
        app.clock.set(LocalDate.parse(today).atTime(12, 30))
        container.db.dailyChecks().upsert(check)
        CheckInFlow.decide(app, container, today)
        assertEquals(0, coros.count("llm"))
        assertEquals(DailyCheckStatus.LOCAL, container.db.dailyChecks().get(today)!!.status)
        assertNull(container.db.dailyChecks().get(today)!!.conversationId)
        assertEquals("Ressenti enregistré", checkInNotification().extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())

        // Douleur : le coach répond, en sachant l'heure et la séance faite.
        container.db.wellness().upsert(com.timot.coroscoach.data.db.WellnessEntity(today, pain = true, painNote = "mollet"))
        container.db.dailyChecks().upsert(check)
        CheckInFlow.decide(app, container, today)
        assertEquals(1, coros.count("llm"))
        val conversation = container.db.dailyChecks().get(today)!!.conversationId!!
        val trigger = container.db.messages().list(conversation).first().content!!
        assertTrue(trigger, trigger.contains("Il est 12 h 30 ; déjà fait aujourd'hui : « EF 45 min »"))
    }

    @Test
    fun `calendrier COROS - une course deja saisie ce jour-la n'est pas ajoutee sous un autre nom`() = runBlocking {
        val date = LocalDate.parse(today).plusDays(10).toString()
        container.db.races().insert(RaceEntity(name = "Cursa de Vaise", date = date, distanceKm = 5.0, priority = "C"))
        assertEquals(0, RaceFlow.syncFromCoros(container, "$date\nSortie longue 1h + Course C 5 km tempo\nidInPlan: 9"))
        // Autre jour : ajoutée, une seule fois.
        val other = LocalDate.parse(today).plusDays(20).toString()
        val text = "$other\nSemi de Lyon\nidInPlan: 10\n\n$other\nCourse B : semi\nidInPlan: 11"
        assertEquals(1, RaceFlow.syncFromCoros(container, text))
        assertEquals(0, RaceFlow.syncFromCoros(container, text))
    }

    @After
    fun tearDown() = scope.cancel()

    private suspend fun withCoach() {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
    }

    /** IA qui ne répond pas (tâche arrêtée pendant le tour) ; complété au premier appel. */
    private fun hangingCoach(): CompletableDeferred<Unit> {
        val called = CompletableDeferred<Unit>()
        coros.onLlm = {
            called.complete(Unit)
            awaitCancellation()
        }
        return called
    }

    @Test
    fun `check-in - signal faible seul, seance cle ecrite par l'app allegee sans IA, douleur au coach`() = runBlocking {
        withCoach()
        writtenThreshold(today)
        schedule("$today\nSeuil 4 x 6'\nidInPlan: 412")
        container.db.dailyChecks().upsert(DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "Seuil 4 x 6'"))
        CheckInFlow.decide(app, container, today)
        assertEquals(0, coros.count("llm"))
        val done = container.db.dailyChecks().get(today)!!
        assertEquals(DailyCheckStatus.LOCAL, done.status)
        val proposal = container.db.actions().pending(done.conversationId!!).single()
        assertTrue(proposal.argumentsJson.contains("\"repeats\":3") && proposal.argumentsJson.contains("Seuil 4 x 6' (allégée)"))
        assertEquals("412", proposal.replacesIdInPlan)
        val notification = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(Notifier.CHECKIN_ID)
        assertEquals(listOf("Appliquer", "Garder la séance"), notification.actions.map { it.title.toString() })

        // Douleur déclarée ensuite : le coach est appelé, comme avant.
        container.db.wellness().upsert(com.timot.coroscoach.data.db.WellnessEntity(today, pain = true, painNote = "mollet"))
        container.db.dailyChecks().upsert(done.copy(status = DailyCheckStatus.AWAITING, conversationId = null))
        coros.onLlm = { "Repos aujourd'hui." }
        CheckInFlow.decide(app, container, today)
        assertEquals(1, coros.count("llm"))
    }

    @Test
    fun `check-in - jour de course, jamais d'allegement sans IA`() = runBlocking {
        withCoach()
        val date = LocalDate.parse(today).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        val conv = container.db.conversations().insert(com.timot.coroscoach.data.db.ConversationEntity(title = "Semaine"))
        container.db.actions().insert(
            com.timot.coroscoach.data.db.PendingActionEntity(
                conversationId = conv, toolCallId = "w1", toolName = "createScheduledWorkout", title = "10 km de Saint André",
                argumentsJson = """{"date":"$date","course":{"courseName":"10 km de Saint André","courseDescription":"Course.","sportType":1,"sections":[""" +
                    """{"intervalGroup":true,"repeats":4,"sets":[{"sectionType":2,"targetType":2,"targetValue":360,"intensityType":2,"intensityValueStart":250,"intensityValueEnd":255},""" +
                    """{"sectionType":3,"targetType":2,"targetValue":120}]}]}}""",
                status = com.timot.coroscoach.data.db.ActionStatus.EXECUTED, resultText = "Created. idInPlan: 412",
            ),
        )
        container.db.races().insert(RaceEntity(name = "10 km de Saint André", date = today, priority = com.timot.coroscoach.data.db.RacePriority.B))
        container.db.dailyChecks().upsert(DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "10 km de Saint André"))
        coros.onLlm = { "Course gardée : échauffe-toi bien." }
        CheckInFlow.decide(app, container, today)
        // Signal faible un jour de course : le coach tranche, l'app ne coupe pas la course.
        assertEquals(1, coros.count("llm"))
        assertTrue(container.db.actions().all().none { it.argumentsJson.contains("(allégée)") })
    }

    @Test
    fun `check-in arrete pendant le tour du coach, remis a traiter puis repris`() = runBlocking {
        withCoach()
        container.db.dailyChecks().upsert(DailyCheckEntity(date = today, summary = "VFC 60 ms", alerts = "VFC sous la normale (60 ms < 75)", todayWorkouts = "Seuil"))
        val called = hangingCoach()
        val job = scope.launch { CheckInFlow.decide(app, container, today) }
        withTimeout(30_000) { called.await() }
        val started = container.db.dailyChecks().get(today)!!
        assertEquals(DailyCheckStatus.COACH, started.status)
        job.cancelAndJoin()

        val released = container.db.dailyChecks().get(today)!!
        assertEquals(DailyCheckStatus.AWAITING, released.status)
        assertNull(released.conversationId)
        assertNull(container.db.conversations().get(started.conversationId!!))

        // Nouvel essai : le coach est rappelé et répond.
        coros.onLlm = { "Allège : 2 x 10 min au seuil." }
        CheckInFlow.decide(app, container, today)
        val done = container.db.dailyChecks().get(today)!!
        assertEquals(DailyCheckStatus.COACH, done.status)
        assertEquals("Allège : 2 x 10 min au seuil.", container.runner.visibleReply(done.conversationId!!))
    }

    @Test
    fun `debrief - analyses automatiques coupees, seul le tap de l'athlete envoie au coach`() = runBlocking {
        withCoach()
        container.settings.update { it.copy(aiConsent = true, autoAi = false) }
        suspend fun fresh() = container.db.debriefs().upsert(
            ActivityDebriefEntity(
                labelId = "78", date = today, sport = "Outdoor Run", sportType = "100", title = "Seuil 2 x 15'", stats = "", details = "",
                keySession = true, status = DebriefStatus.CHOICE, rpe = 7,
            ),
        )
        coros.onLlm = { "Bonne séance." }
        // Décidée par un réglage : pas d'envoi, la séance est enregistrée seule.
        fresh()
        DebriefFlow.decide(app, container, "78", analyze = true)
        assertEquals(DebriefStatus.LOCAL, container.db.debriefs().get("78")!!.status)
        assertEquals(0, coros.count("llm"))
        // Demandée par l'athlète (« Analyse IA ») : l'accord d'envoi suffit.
        fresh()
        DebriefFlow.decide(app, container, "78", analyze = true, asked = true)
        assertEquals(DebriefStatus.COACH, container.db.debriefs().get("78")!!.status)
        assertTrue(coros.count("llm") >= 1)
        // Accord retiré : même demandée, rien ne part.
        container.settings.update { it.copy(aiConsent = false) }
        fresh()
        val before = coros.count("llm")
        DebriefFlow.decide(app, container, "78", analyze = true, asked = true)
        assertEquals(DebriefStatus.LOCAL, container.db.debriefs().get("78")!!.status)
        assertEquals(before, coros.count("llm"))
        container.settings.update { com.timot.coroscoach.data.Settings() }
    }

    @Test
    fun `debrief arrete pendant le tour du coach, remis a traiter`() = runBlocking {
        withCoach()
        container.db.debriefs().upsert(
            ActivityDebriefEntity(
                labelId = "77", date = today, sport = "Outdoor Run", sportType = "100", title = "3 x 2000 m", stats = "", details = "",
                keySession = true, status = DebriefStatus.CHOICE, rpe = 7,
            ),
        )
        val called = hangingCoach()
        val job = scope.launch { DebriefFlow.decide(app, container, "77", analyze = true) }
        withTimeout(30_000) { called.await() }
        assertEquals(DebriefStatus.COACH, container.db.debriefs().get("77")!!.status)
        job.cancelAndJoin()

        val released = container.db.debriefs().get("77")!!
        assertEquals(DebriefStatus.CHOICE, released.status)
        assertNull(released.conversationId)
    }

    @Test
    fun `COROS en panne, synchro du Suivi et des courses en erreur, pas « rien de nouveau »`() = runBlocking {
        app.connectCoros()
        coros.onTool = { _, _ -> Reply.Status(502) }
        try {
            container.dashboardSync.sync(weeks = 4, force = true)
            fail("panne COROS attendue")
        } catch (e: CorosUnavailableException) {
            // attendu : l'écran affiche la cause
        }
        try {
            RaceFlow.syncFromCoros(container)
            fail("panne COROS attendue")
        } catch (e: Exception) {
            assertFalse(e is CancellationException)
        }
    }

    @Test
    fun `seance cle non faite signalee une seule fois`() = runBlocking {
        container.settings.update { it.copy(agendaEnabled = false, keyWeatherEnabled = false, racePrepEnabled = false, missedEnabled = true) }
        container.syncMemo.mark(SyncMemo.Kind.ACTIVITIES)
        val schedule = "2026-10-22\n6x1000 @ 3:45\nEstimated Time: 55:00"
        val day = EveningFlow.Day(LocalDate.of(2026, 10, 22), finished = true)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        EveningFlow.tomorrow(app, container, schedule, day)
        assertEquals(1, notifications.allNotifications.size)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        EveningFlow.tomorrow(app, container, schedule, day)
        assertEquals(0, notifications.allNotifications.size)
    }

    @Test
    fun `affutage hors repere signale de J-14 a J-3 seulement`() {
        val race = LocalDate.of(2026, 11, 15)
        val a = Taper.Assessment(
            race = RaceEntity(name = "Cursa", date = race.toString(), priority = "A"), raceDate = race, start = race.minusDays(Taper.DAYS),
            refWeeklySec = 18_000.0, taperWeeklySec = 17_500.0, plannedTo = race, keySessions = 2, refRunsPerWeek = 5.0,
            taperRunsPerWeek = 5.0, ratioToday = null, ratioRace = null,
        )
        assertTrue(a.offTrack)
        assertTrue(TaperFlow.due(a, race.minusDays(14)))
        assertTrue(TaperFlow.due(a, race.minusDays(3)))
        assertFalse(TaperFlow.due(a, race.minusDays(15)))
        assertFalse(TaperFlow.due(a, race.minusDays(2)))
    }
}
