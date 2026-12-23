package com.timot.coroscoach.work

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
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

    private suspend fun frame(deload: Boolean = false) {
        val id = db.frames().insert(PlanFrameEntity(raceName = "Cursa", raceDate = start.plusWeeks(6).toString(), distance = "TEN_K", startDate = start.toString(), runDays = 4, baseKm = 30.0, peakKm = 36.0))
        db.frames().insertWeeks(
            listOf(0L, 1L).map { k ->
                FrameWeekEntity(id, start.plusWeeks(k).toString(), "SPECIFIC", deload = deload, targetKm = 34.0, longRunMaxMin = 80, keys = "VO2,THRESHOLD,LONG", why = "Spécifique : VO2max et seuil.")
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
        assertFalse(notification.extras.getCharSequence("android.bigText").toString().contains("récup"))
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
    fun `semaine de recup - annoncee dans la notification et demandee au coach`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame(deload = true)
        // 8 h par semaine, toutes disciplines, les 3 semaines d'avant.
        db.metrics().upsertActivities(
            (1L..3L).flatMap { k ->
                listOf("100" to 5, "402" to 2, "200" to 1).map { (type, hours) ->
                    ActivityLogEntity("a$k-$type", start.minusWeeks(k).toString(), "Sport $type", "Séance", durationSeconds = hours * 3600, sportType = type)
                }
            },
        )
        app.coros.onLlm = { "Semaine solide." }
        SundayFlow.prepare(app, container, today)
        val notification = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(Notifier.WEEK_BRIEF_ID)
        assertEquals("Bilan et semaine de récup du ${start.format(DateTimeFormatter.ofPattern("d/MM"))} à relire avant l'envoi", notification.extras.getString("android.title"))
        val text = notification.extras.getCharSequence("android.bigText").toString()
        val notice = "Semaine de récup : course 34 km ; muscu 1 séance (charges −10 à −15 %, moitié moins de séries, 3 à 4 répétitions en réserve) ; " +
            "vélo facile, 1 h 30 au plus ; natation facile ; un jour de repos complet. En tout, environ 5 h 30 au lieu de 8 h."
        assertTrue(text, text.startsWith("Semaine de récup : toutes les disciplines s'allègent, environ 5 h 30 au lieu de 8 h.\nSemaine écoulée : Semaine solide."))
        assertEquals(notice, SundayFlow.recovery(container, SundayFlow.week(db, start)!!.second)!!.notice)

        val brief = SundayFlow.brief(container, start, today)!!
        assertTrue(brief, brief.contains("\nSemaine de récup : annonce-la à l'athlète dès la première phrase de ton message"))
        assertTrue(brief, brief.contains("temps total autour de 5 h 30, toutes disciplines (8 h en moyenne les semaines d'avant)"))
        assertTrue(brief, brief.contains("Muscu visée : 1 séance cette semaine"))
        assertTrue(brief, brief.contains("Vélo : 1 sortie facile cette semaine, 1 h 30 au plus"))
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
    fun `22 h le dimanche - coach sans reponse, semaine a renvoyer et athlete prevenu`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame()
        val next = start.plusWeeks(1)
        val sunday = next.minusDays(1)
        // Bilan et brief préparés le soir, puis l'IA ne rend plus rien au moment de l'envoi.
        SundayFlow.prepare(app, container, sunday, notify = false)
        app.coros.onLlm = { "" }
        val sent = SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {})!!
        assertTrue(sent, sent.startsWith("semaine du ${next.format(DateTimeFormatter.ofPattern("d/MM"))} non envoyée : "))
        val week = SundayFlow.week(db, next)!!.second
        assertNull(week.briefSentAt)
        assertNull(week.briefConversationId)
        assertNotNull(week.briefPreparedAt)
        val notification = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(Notifier.WEEK_BRIEF_ID)
        assertEquals("Semaine non envoyée", notification.extras.getString("android.title"))
        assertTrue(notification.extras.getCharSequence("android.text").toString().startsWith("Le coach n'a pas pu répondre"))

        // IA revenue : l'envoi repart, dans une nouvelle discussion.
        app.coros.onLlm = { "Voici ta semaine." }
        assertTrue(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {})!!.endsWith("envoyée à Argon sans relecture"))
        assertNotNull(SundayFlow.week(db, next)!!.second.briefSentAt)
    }

    @Test
    fun `22 h le dimanche - semaine envoyee par l'athlete pendant la preparation, sa discussion reste`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame()
        val next = start.plusWeeks(1)
        val sunday = next.minusDays(1)
        SundayFlow.prepare(app, container, sunday, notify = false)
        val answer = kotlinx.coroutines.CompletableDeferred<String>()
        app.coros.onLlm = { answer.await() }
        var mine: Long? = null
        assertNull(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = { mine = SundayFlow.send(container, next, sunday, wait = false) }))
        // Le coach n'a pas encore répondu : rien n'est annulé, aucune alerte.
        val week = SundayFlow.week(db, next)!!.second
        assertNotNull(week.briefSentAt)
        assertEquals(mine, week.briefConversationId)
        assertNotNull(db.conversations().get(mine!!))
        val titles = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.extras.getString("android.title") }
        assertTrue(titles.toString(), "Semaine non envoyée" !in titles)
        answer.complete("Voici ta semaine.")
        kotlinx.coroutines.withTimeout(10_000) { while (container.runner.visibleReply(mine!!) == null) kotlinx.coroutines.delay(20) }
        assertEquals("Voici ta semaine.", container.runner.visibleReply(mine!!))
    }

    @Test
    fun `22 h le dimanche - envoi coupe avant la reponse, la semaine repart, sauf si l'athlete l'a arretee`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        frame()
        val next = start.plusWeeks(1)
        val sunday = next.minusDays(1)
        SundayFlow.prepare(app, container, sunday, notify = false)
        // Téléphone redémarré pendant la génération : semaine marquée envoyée, discussion vide.
        suspend fun cut(): Long {
            val id = container.runner.newConversation(AgentMode.PLAN, trigger = "[Semaine à générer]", title = "Semaine")
            val week = SundayFlow.week(db, next)!!.second
            db.frames().markBriefSent(week.frameId, week.weekStart, System.currentTimeMillis() - 60_000, id)
            return id
        }
        val stoppedId = cut()
        db.messages().insert(com.timot.coroscoach.data.db.MessageEntity(conversationId = stoppedId, role = com.timot.coroscoach.data.db.Role.EVENT, content = com.timot.coroscoach.data.db.Events.STOPPED))
        assertNull(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {}))
        assertEquals(stoppedId, SundayFlow.week(db, next)!!.second.briefConversationId)
        val lostId = cut()
        assertTrue(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {})!!.endsWith("envoyée à Argon sans relecture"))
        val week = SundayFlow.week(db, next)!!.second
        assertTrue(week.briefConversationId != lostId)
        assertNotNull(container.runner.visibleReply(week.briefConversationId!!))
        assertNull(db.conversations().get(lostId))
        // Réponse reçue : plus rien à renvoyer.
        assertNull(SundayFlow.sendIfPending(app, container, sunday, beforeLlm = {}))
    }

    @Test
    fun `sauvegarde de la semaine en echec - rien n'est efface, athlete prevenu`() = runBlocking {
        val old = System.currentTimeMillis() - 500L * 24 * 3_600_000
        val checkin = db.conversations().insert(
            com.timot.coroscoach.data.db.ConversationEntity(title = "Check-in", kind = com.timot.coroscoach.data.db.ConversationKind.CHECKIN, createdAt = old, updatedAt = old),
        )
        container.settings.update { it.copy(autoExportEnabled = true, weeklyEnabled = false, retentionMonths = 12) }
        // Dossier des sauvegardes impossible à créer : un fichier porte son nom.
        val exports = java.io.File(app.filesDir, "exports")
        exports.deleteRecursively()
        exports.writeText("x")
        weekly().doWork()
        assertNotNull(db.conversations().get(checkin))
        val titles = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.extras.getString("android.title") }
        assertTrue(titles.toString(), "Sauvegarde en échec" in titles)
        // Sauvegarde réussie : la purge reprend.
        exports.delete()
        weekly().doWork()
        assertNull(db.conversations().get(checkin))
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

    @Test
    fun `22 h le dimanche - plafond de jetons atteint, semaine non envoyee et l'athlete prevenu`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        container.settings.update { it.copy(aiDailyCap = 1_000) }
        frame()
        db.aiUsage().add(container.today().toString(), "m", prompt = 2_000, cached = 0, output = 0, automatic = true)
        val next = start.plusWeeks(1)
        val sent = SundayFlow.sendIfPending(app, container, next.minusDays(1), beforeLlm = {})
        assertTrue(sent!!, sent.endsWith("non envoyée : plafond de jetons du jour atteint"))
        assertNull(SundayFlow.week(db, next)!!.second.briefSentAt)
        val titles = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.extras.getString("android.title") }
        assertTrue(titles.toString(), "Semaine non envoyée" in titles)
        assertEquals(0, app.coros.count("llm"))
    }
}
