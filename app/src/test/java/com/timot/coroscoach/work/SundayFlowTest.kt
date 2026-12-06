package com.timot.coroscoach.work

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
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
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SundayFlowTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val db get() = container.db
    private val today = LocalDate.now()
    private val start = SundayFlow.targetStart(today)

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Argon consulté : service de premier plan lancé par WorkManager.
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    private suspend fun frame() {
        val id = db.frames().insert(PlanFrameEntity(raceName = "Cursa", raceDate = start.plusWeeks(6).toString(), distance = "TEN_K", startDate = start.toString(), runDays = 4, baseKm = 30.0, peakKm = 36.0))
        db.frames().insertWeeks(
            listOf(0L, 1L).map { k ->
                FrameWeekEntity(id, start.plusWeeks(k).toString(), "SPECIFIC", targetKm = 34.0, longRunMaxMin = 80, keys = "VO2,THRESHOLD,LONG", why = "Spécifique : VO2max et seuil.")
            },
        )
    }

    @Test
    fun `brief prepare et notifie, releve par l'athlete, envoye une seule fois a Argon`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        assertTrue(SundayFlow.prepare(app, container, today).startsWith("pas de charpente active"))
        frame()
        app.coros.onLlm = { "Semaine solide, sortie longue tenue.\nRecommandation : garde le seuil mardi." }
        assertEquals("brief de la semaine du ${start.format(DateTimeFormatter.ofPattern("d/MM"))} préparé ; bilan hebdo fait", SundayFlow.prepare(app, container, today))
        val prepared = SundayFlow.week(db, start)!!.second
        assertNotNull(prepared.briefPreparedAt)
        // Bilan hebdo fait avant le brief, rattaché à la semaine : une seule notification pour les deux.
        val reviewId = prepared.reviewConversationId!!
        assertEquals(AgentMode.WEEKLY.kind, db.conversations().get(reviewId)!!.kind)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals(1, manager.allNotifications.size)
        val notification = manager.getNotification(Notifier.WEEK_BRIEF_ID)
        assertEquals("Bilan et semaine du ${start.format(DateTimeFormatter.ofPattern("d/MM"))} à relire avant l'envoi", notification.extras.getString("android.title"))
        assertEquals("Semaine solide, sortie longue tenue.", notification.extras.getCharSequence("android.text").toString())
        assertTrue(notification.extras.getCharSequence("android.bigText").toString().startsWith("Semaine écoulée : Semaine solide, sortie longue tenue."))
        assertEquals(3, notification.actions.size)
        // Déjà fait : relancer le brief ne refait pas le bilan.
        val llmCalls = app.coros.count("llm")
        SundayFlow.prepare(app, container, today, notify = false)
        assertEquals(llmCalls, app.coros.count("llm"))
        assertEquals(reviewId, SundayFlow.week(db, start)!!.second.reviewConversationId)

        // L'athlète relit : semaine chargée, notes, agenda ; le coach lit l'agenda relu.
        db.frames().updateWeek(prepared.copy(weekKind = WeekKind.BUSY, athleteNotes = "pas de piste", agendaSummary = "jeu. : déplacement"))
        assertEquals("jeu. : déplacement", SundayFlow.agenda(db, today))
        app.coros.onLlm = { "Voici ta semaine : 4 séances à valider." }
        val id = SundayFlow.send(container, start, today, wait = true)!!
        assertEquals(AgentMode.PLAN.kind, db.conversations().get(id)!!.kind)
        val digest = db.messages().list(id).first { it.hidden && it.content.orEmpty().contains("## Brief de la semaine") }.content!!
        assertTrue(digest, digest.contains("Cibles : Spécifique · 23,8 km · sortie longue ≤ 1 h 20 · VMA, sortie longue."))
        assertTrue(digest.contains("Type de semaine choisi par l'athlète : semaine chargée (−30 % de volume, une seule séance clé)."))
        assertTrue(digest.contains("Agenda de la semaine (relu par l'athlète) :\n- jeu. : déplacement"))
        assertTrue(digest.contains("Notes de l'athlète pour cette semaine : pas de piste"))
        assertTrue(digest, digest.contains("Bilan hebdo du coach sur la semaine écoulée (ses recommandations comptent ; les choix de l'athlète ci-dessus priment) :\nSemaine solide, sortie longue tenue.\nRecommandation : garde le seuil mardi."))
        assertEquals("Voici ta semaine : 4 séances à valider.", container.runner.visibleReply(id))
        // Déjà envoyée : même discussion, pas de nouvel appel à l'IA.
        val calls = app.coros.count("llm")
        assertEquals(id, SundayFlow.send(container, start, today, wait = true))
        assertEquals(calls, app.coros.count("llm"))
    }

    @Test
    fun `22 h le dimanche - semaine non envoyee partie telle quelle, rien un autre jour`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame()
        val next = start.plusWeeks(1)
        val sunday = next.minusDays(1)
        assertNull(SundayFlow.sendIfPending(app, container, next, beforeLlm = {}))
        var foreground = false
        val sent = SundayFlow.sendIfPending(app, container, sunday, beforeLlm = { foreground = true })
        assertEquals("semaine du ${next.format(DateTimeFormatter.ofPattern("d/MM"))} envoyée à Argon sans relecture", sent)
        assertTrue(foreground)
        val week = SundayFlow.week(db, next)!!.second
        assertNotNull(week.briefPreparedAt)
        assertNotNull(week.briefConversationId)
        assertNotNull(week.reviewConversationId)
        assertNull(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {}))
    }

    @Test
    fun `bilan hebdo programme - saute s'il est fait avec le brief, sinon fait et rattache a la semaine`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame()
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        // Brief pas encore fait : bilan à son heure, rattaché à la semaine à relire.
        assertEquals(androidx.work.ListenableWorker.Result.success(), weekly().doWork())
        val reviewId = SundayFlow.week(db, start)!!.second.reviewConversationId!!
        assertEquals(1, manager.allNotifications.size)
        // Le brief le reprend sans nouvel appel ; la tâche suivante ne refait rien.
        val calls = app.coros.count("llm")
        SundayFlow.prepare(app, container, today)
        assertEquals(calls, app.coros.count("llm"))
        assertEquals(androidx.work.ListenableWorker.Result.success(), weekly().doWork())
        assertEquals(calls, app.coros.count("llm"))
        assertEquals(reviewId, SundayFlow.week(db, start)!!.second.reviewConversationId)
        // Bouton de test : fait quand même, rattaché à rien.
        weekly(WeeklyReviewWorker.KEY_MANUAL to true).doWork()
        assertTrue(app.coros.count("llm") > calls)
        assertEquals(reviewId, SundayFlow.week(db, start)!!.second.reviewConversationId)
    }

    private fun weekly(vararg input: Pair<String, Any?>) =
        androidx.work.testing.TestListenableWorkerBuilder<WeeklyReviewWorker>(app).setInputData(androidx.work.workDataOf(*input)).build()
}
