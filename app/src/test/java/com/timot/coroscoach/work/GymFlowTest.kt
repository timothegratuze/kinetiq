package com.timot.coroscoach.work

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.GymExercise
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.ProgramChange
import com.timot.coroscoach.agent.ProgramExercise
import com.timot.coroscoach.agent.SetDone
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthProgram
import com.timot.coroscoach.agent.StrengthLabel
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.agent.StrengthPlan
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.launch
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
import java.time.LocalDateTime

/** Séance en salle : alarme de fin de repos, notifications et enregistrement. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GymFlowTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val start = LocalDateTime.of(2026, 12, 23, 18, 0)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(app as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        app.clock.set(start)
        app.coros.tools = app.coros.tools + "queryActivityLapData"
        GymFlow.begin(app, container, session())
    }

    private fun session() = GymSession(
        "2026-12-23", container.clock.millis(), "Jambes",
        listOf(GymExercise("Squat", targets = List(3) { SetDone(5, 102.5) }, restSeconds = 180)),
    )

    private fun scheduled(action: String) =
        alarms.scheduledAlarms.filter { shadowOf(it.operation).savedIntent.action == action }

    /** Alarmes de fin de repos ; [reminders] : rappel d'une séance laissée là. */
    private fun rests() = scheduled(GymReceiver.ACTION_REST_OVER)
    private fun reminders() = scheduled(GymReceiver.ACTION_IDLE)

    private fun shown(id: Int) = manager.activeNotifications.firstOrNull { it.id == id }?.notification
    private fun text(id: Int) = shown(id)?.extras?.getCharSequence("android.text")?.toString()
    private fun tap(action: String) = GymReceiver().onReceive(app, Intent(action))

    /** Bouton « Série faite » de la notification affichée, avec la série qu'elle annonce. */
    private fun done(): Intent = shadowOf(shown(Notifier.GYM_REST_OVER_ID)!!.actions.single().actionIntent).savedIntent
    private fun log() = GymFlow.act(app, container) { it.log(5, 102.5, container.clock.millis()) }

    @Test
    fun `serie notee - alarme exacte a la fin du repos et compte a rebours`() {
        log()
        val alarm = rests().single()
        assertEquals(container.clock.millis() + 180_000, alarm.triggerAtMs)
        assertEquals("Ensuite : Squat, série 2 sur 3 : 5 × 102,5 kg", text(Notifier.GYM_REST_ID))
        assertTrue(shown(Notifier.GYM_REST_ID)!!.extras.getBoolean("android.chronometerCountDown"))
        assertEquals(Notifier.CHANNEL_PROGRESS, shown(Notifier.GYM_REST_ID)!!.channelId)
    }

    @Test
    fun `fin du repos - annonce sonore, serie notee depuis la notification, une seule fois`() {
        log()
        app.clock.set(start.plusMinutes(3))
        tap(GymReceiver.ACTION_REST_OVER)
        assertNull(shown(Notifier.GYM_REST_ID))
        assertEquals("Squat, série 2 sur 3 : 5 × 102,5 kg", text(Notifier.GYM_REST_OVER_ID))
        assertEquals(Notifier.CHANNEL_REST, shown(Notifier.GYM_REST_OVER_ID)!!.channelId)
        assertEquals(listOf("Série faite"), shown(Notifier.GYM_REST_OVER_ID)!!.actions.map { it.title.toString() })
        val done = done()
        GymReceiver().onReceive(app, done)
        GymReceiver().onReceive(app, done)
        assertEquals(2, container.gym.session.value!!.setsDone)
        assertNull(shown(Notifier.GYM_REST_OVER_ID))
        assertNotNull(shown(Notifier.GYM_REST_ID))
        // Écran verrouillé qui masque les contenus : le minuteur seul, sans la séance.
        assertEquals("Séance en salle", shown(Notifier.GYM_REST_ID)!!.publicVersion.extras.getCharSequence("android.text").toString())
    }

    @Test
    fun `serie faite depuis la notification - celle annoncee, pas celle de l'exercice affiche depuis`() {
        container.gym.update { it!!.copy(exercises = it.exercises + GymExercise("Mollets", targets = List(2) { SetDone(12, 60.0) })) }
        log()
        app.clock.set(start.plusMinutes(3))
        tap(GymReceiver.ACTION_REST_OVER)
        GymFlow.act(app, container) { it.select(1) }
        GymReceiver().onReceive(app, done())
        assertEquals(listOf(2, 0), container.gym.session.value!!.exercises.map { it.done.size })
    }

    @Test
    fun `repos prolonge ou passe - l'ancienne alarme ne sonne pas`() {
        log()
        tap(GymReceiver.ACTION_MORE)
        assertEquals(container.clock.millis() + 210_000, rests().single().triggerAtMs)
        app.clock.set(start.plusMinutes(3))
        tap(GymReceiver.ACTION_REST_OVER)
        assertNull(shown(Notifier.GYM_REST_OVER_ID))
        tap(GymReceiver.ACTION_SKIP)
        assertEquals(0, rests().size)
        assertNull(shown(Notifier.GYM_REST_ID))
        tap(GymReceiver.ACTION_REST_OVER)
        assertNull(shown(Notifier.GYM_REST_OVER_ID))
    }

    @Test
    fun `derniere serie - plus d'alarme ni de notification`() {
        repeat(3) { log() }
        assertTrue(container.gym.session.value!!.complete)
        assertEquals(0, rests().size)
        assertNull(shown(Notifier.GYM_REST_ID))
    }

    @Test
    fun `alarmes exactes refusees - alarme approximative, jamais d'erreur`() {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        log()
        assertEquals(1, rests().size)
        assertNotNull(shown(Notifier.GYM_REST_ID))
    }

    @Test
    fun `une seance deja en cours n'est jamais remplacee`() {
        log()
        GymFlow.begin(app, container, session())
        assertEquals(1, container.gym.session.value!!.setsDone)
    }

    @Test
    fun `enregistrer - s'ajoute a ce qui est deja saisi ce jour-la, puis la seance se ferme`() = runBlocking {
        val day = java.time.LocalDate.of(2026, 12, 23)
        container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Tractions", 8, 0.0)), day)
        log()
        GymFlow.act(app, container) { it.rate(8.0) }
        val result = GymFlow.save(app, container)
        assertTrue(result.text, result is StrengthEntry.Result.Saved)
        assertNull(container.gym.session.value)
        assertEquals(0, rests().size)
        val saved = container.db.strength().on("2026-12-23").single()
        assertEquals(listOf(StrengthLabel("Tractions", 1, reps = 8, weightKg = 0.0), StrengthLabel("Squat", 1, reps = 5, weightKg = 102.5, rpe = 8.0)), StrengthParser.labels(saved))
        // Seconde séance du jour, avec exactement les mêmes séries : elle compte aussi.
        GymFlow.begin(app, container, session())
        log()
        GymFlow.act(app, container) { it.rate(8.0) }
        assertTrue(GymFlow.save(app, container) is StrengthEntry.Result.Saved)
        assertEquals(3, container.db.strength().on("2026-12-23").single().sets)
    }

    @Test
    fun `seance laissee la - un seul rappel quarante minutes apres la derniere serie`() {
        // Aucune série : rien à perdre, rien à rappeler.
        assertEquals(0, reminders().size)
        log()
        assertEquals(container.clock.millis() + GymSession.IDLE_MS, reminders().single().triggerAtMs)
        app.clock.set(start.plusMinutes(20))
        log()
        // L'ancienne alarme arrive quand même : la séance a repris, elle se tait.
        app.clock.set(start.plusMinutes(41))
        tap(GymReceiver.ACTION_IDLE)
        assertNull(shown(Notifier.GYM_IDLE_ID))
        app.clock.set(start.plusMinutes(60))
        tap(GymReceiver.ACTION_IDLE)
        assertEquals("Jambes : 2 séries sur 3. Touche pour l'enregistrer.", text(Notifier.GYM_IDLE_ID))
        assertEquals(Notifier.CHANNEL, shown(Notifier.GYM_IDLE_ID)!!.channelId)
        // App rouverte : le rappel a servi, il ne revient pas.
        GymFlow.refresh(app, container)
        assertNull(shown(Notifier.GYM_IDLE_ID))
        assertEquals(0, reminders().size)
        GymFlow.clear(app, container)
        tap(GymReceiver.ACTION_IDLE)
        assertNull(shown(Notifier.GYM_IDLE_ID))
    }

    @Test
    fun `enregistrer - la seance type est creee une fois, puis change seulement avec l'accord de l'athlete`() = runBlocking {
        val today = java.time.LocalDate.of(2026, 12, 23)
        suspend fun programs() = container.strengthPrograms.all()
        val derived = StrengthProgram(title = "Jambes", exercises = listOf(ProgramExercise("Squat", 3), ProgramExercise("Fentes", 3)))
        container.gym.update { it!!.copy(program = derived, keep = true) }
        log()
        val cut = container.gym.session.value!!
        // Coupé après l'écriture de la séance type, avant la fermeture : relancé, il n'en crée pas une seconde.
        container.strengthPrograms.finish(cut)
        assertTrue(GymFlow.save(app, container) is StrengthEntry.Result.Saved)
        val stored = programs().single()
        assertEquals("Jambes" to derived.exercises, stored.title to stored.exercises)
        // Séance suivante : une série au lieu de trois, rien de coché, la séance type reste.
        val before = container.db.programs().all().single()
        GymFlow.begin(app, container, session().copy(date = "2026-12-22", startedAt = 1, program = stored))
        log()
        GymFlow.save(app, container)
        // Le jour est noté, sans passer pour une modification.
        assertEquals(before.copy(days = "2026-12-22,2026-12-23"), container.db.programs().all().single())
        GymFlow.begin(app, container, session().copy(startedAt = 2, program = stored))
        log()
        GymFlow.act(app, container) { s -> s.accept(s.changes().first { it.kind == ProgramChange.Kind.REMOVE }.key, true) }
        GymFlow.save(app, container)
        assertEquals(listOf(ProgramExercise("Squat", 3)), programs().single().exercises)
        // Retirée, puis refaite et gardée : la même revient, pas une deuxième.
        container.strengthPrograms.archive(stored.id)
        assertEquals(0, container.db.programs().all().count { !it.archived })
        GymFlow.begin(app, container, GymSession.free(today, 3, keep = true).add("Squat", emptyList()))
        log()
        GymFlow.save(app, container)
        assertEquals(Triple(stored.id, "Jambes", false), programs().single().let { Triple(it.id, it.title, it.archived) })
        // Un second « Jambes » différent : un nom qui le distingue.
        val second = container.strengthPrograms.save(StrengthProgram(title = "Jambes", exercises = listOf(ProgramExercise("Leg curl", 3))), createdAt = 9)
        assertEquals("Jambes 2", programs().first { it.id == second }.title)
        // Renommée comme elle s'appelle déjà : son nom ne s'allonge pas.
        assertEquals(second, container.strengthPrograms.save(programs().first { it.id == second }))
        assertEquals("Jambes 2", programs().first { it.id == second }.title)
    }

    @Test
    fun `deux seances types le meme jour - enregistrees ensemble, faites toutes les deux`() = runBlocking {
        val today = java.time.LocalDate.of(2026, 12, 23)
        GymFlow.clear(app, container)
        val made = mapOf("Jambes" to listOf("Squat"), "Haut du corps" to listOf("Développé couché", "Tractions", "Élévations latérales"))
        made.entries.forEachIndexed { i, (title, exercises) ->
            val id = container.strengthPrograms.save(StrengthProgram(title = title, exercises = exercises.map { ProgramExercise(it, 1) }), createdAt = i + 1L)
            val program = container.strengthPrograms.all().first { it.id == id }
            GymFlow.begin(app, container, GymSession("2026-12-23", i + 1L, title, exercises.map { GymExercise(it, targets = listOf(SetDone(5, 60.0))) }, program = program))
            repeat(exercises.size) { log() }
            assertTrue(GymFlow.save(app, container) is StrengthEntry.Result.Saved)
        }
        assertEquals(1, container.db.strength().all().size)
        val next = StrengthPlan.load(container.db, container.settings.current(), today.plusDays(1)).proposals
        assertEquals(made.mapValues { today }, next.associate { it.title to it.lastDate })
    }

    @Test
    fun `enregistrement coupe apres l'ecriture - relance, il ne compte rien deux fois`() = runBlocking {
        val day = java.time.LocalDate.of(2026, 12, 23)
        container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Squat", 5, 100.0)), day)
        container.gym.update { it!!.copy(exercises = listOf(GymExercise("Tractions", targets = listOf(SetDone(8, 0.0)))) + it.exercises) }
        GymFlow.act(app, container) { it.log(8, 0.0, container.clock.millis()) }
        log()
        // L'app est tuée entre l'écriture en base et la fermeture de la séance.
        val before = container.strengthEntry.declared(day, container.gym.session.value!!.startedAt)
        val cut = container.gym.update { it!!.copy(before = before) }!!
        container.strengthEntry.saveSession(day, before + cut.rows(), day)
        assertEquals(3, container.db.strength().on("2026-12-23").single().sets)
        // Séance reprise : une série de plus, puis enregistrée.
        app.clock.set(start.plusMinutes(3))
        log()
        assertTrue(GymFlow.save(app, container) is StrengthEntry.Result.Saved)
        val saved = container.db.strength().on("2026-12-23").single()
        assertEquals(4, saved.sets)
        assertEquals(1500.0 + 5 * 2.5 * 2, saved.tonnageKg, 0.01)
    }

    @Test
    fun `ecran quitte ou serie notee pendant l'enregistrement - rien de perdu`() = runBlocking {
        app.connectCoros()
        container.db.metrics().upsertActivities(listOf(ActivityLogEntity("77", "2026-12-23", "Musculation", "Muscu", sportType = "402")))
        repeat(2) { log() }
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Default)
        var during = 0
        app.coros.onTool = { name, _ ->
            if (name == "queryActivityLapData") {
                // COROS répond lentement : l'athlète touche « Série faite », puis « Supprimer », puis quitte l'écran.
                log()
                GymFlow.clear(app, container)
                during = container.gym.session.value!!.setsDone
                screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            }
            FakeCoros.Reply.Text("{}")
        }
        screen.launch { GymFlow.save(app, container) }.join()
        assertEquals(2, during)
        assertNull(container.gym.session.value)
        assertEquals(false, container.gym.saving.value)
        assertEquals(2, container.db.strength().get("77")!!.sets)
    }

    @Test
    fun `gainage du matin fini sur la montre - une autre seance, ses exercices restent`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { name, _ -> if (name == "queryActivityLapData") FakeCoros.Reply.Text(com.timot.coroscoach.agent.StrengthTest().free) else FakeCoros.Reply.Text("{}") }
        fun at(hour: Int, minute: Int) = LocalDateTime.of(2026, 12, 23, hour, minute).atZone(container.clock.zone).toEpochSecond()
        container.db.metrics().upsertActivities(listOf(ActivityLogEntity("55", "2026-12-23", "Musculation", "Gainage", durationSeconds = 900, sportType = "402", startEpochSec = at(7, 0))))
        log()
        val manual = GymFlow.save(app, container) as StrengthEntry.Result.Saved
        assertTrue(manual.labelId, StrengthEntry.isManual(manual.labelId))
        assertNull(container.db.strength().get("55"))
        // Corrigée ensuite dans « Saisir ma séance » : toujours la séance en salle, jamais le gainage.
        val day = java.time.LocalDate.of(2026, 12, 23)
        assertNull(container.strengthEntry.draft(day).labelId)
        val corrected = container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Squat", 6, 102.5)), day) as StrengthEntry.Result.Saved
        assertEquals(manual.labelId, corrected.labelId)
        assertNull(container.db.strength().get("55"))
        // Les deux séances de la montre synchronisées ensemble le soir : la séance en salle va à la sienne, pas au gainage.
        assertEquals(start.atZone(container.clock.zone).toInstant().toEpochMilli(), StrengthEntry.startedAt(manual.labelId))
        val evening = ActivityLogEntity("79", "2026-12-23", "Musculation", "Muscu", durationSeconds = 1800, sportType = "402", startEpochSec = at(18, 1))
        container.db.metrics().upsertActivities(listOf(evening))
        assertEquals(2, container.strengthSync.enrich("2026-12-23"))
        assertEquals(emptyList<StrengthLabel>(), StrengthParser.labels(container.db.strength().get("55")))
        assertEquals("Squat", StrengthParser.labels(container.db.strength().get("79")).single().exercise)
        assertNull(container.db.strength().get(manual.labelId))
    }

    @Test
    fun `gainage du matin deja nomme - la correction retombe sur la seance en salle du soir`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { name, _ -> if (name == "queryActivityLapData") FakeCoros.Reply.Text(com.timot.coroscoach.agent.StrengthTest().free) else FakeCoros.Reply.Text("{}") }
        val day = java.time.LocalDate.of(2026, 12, 23)
        fun watch(id: String, title: String, hour: Int, seconds: Int) = ActivityLogEntity(
            id, "2026-12-23", "Musculation", title, durationSeconds = seconds, sportType = "402",
            startEpochSec = LocalDateTime.of(2026, 12, 23, hour, 1).atZone(container.clock.zone).toEpochSecond(),
        )
        fun names(id: String) = runBlocking { StrengthParser.labels(container.db.strength().get(id)).map { it.exercise } }
        container.db.metrics().upsertActivities(listOf(watch("90", "Gainage", 7, 900)))
        assertEquals("90", (container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Gainage", 10, 0.0)), day) as StrengthEntry.Result.Saved).labelId)
        // Séance du soir déjà synchronisée quand elle est enregistrée ; son identifiant se range avant celui du matin.
        container.db.metrics().upsertActivities(listOf(watch("80", "Muscu", 18, 1800)))
        log()
        assertEquals("80", (GymFlow.save(app, container) as StrengthEntry.Result.Saved).labelId)
        assertEquals("80", container.strengthEntry.draft(day).labelId)
        assertEquals("80", (container.strengthEntry.saveSession(day, listOf(StrengthEntry.Row("Fentes", 8, 40.0)), day) as StrengthEntry.Result.Saved).labelId)
        assertEquals(listOf("Fentes"), names("80"))
        assertEquals(listOf("Gainage"), names("90"))
    }

    @Test
    fun `montre lancee avant la seance en salle - c'est la meme seance`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { name, _ -> if (name == "queryActivityLapData") FakeCoros.Reply.Text(com.timot.coroscoach.agent.StrengthTest().free) else FakeCoros.Reply.Text("{}") }
        val begun = LocalDateTime.of(2026, 12, 23, 17, 55).atZone(container.clock.zone).toEpochSecond()
        container.db.metrics().upsertActivities(listOf(ActivityLogEntity("78", "2026-12-23", "Musculation", "Muscu", durationSeconds = 1800, sportType = "402", startEpochSec = begun)))
        log()
        assertEquals("78", (GymFlow.save(app, container) as StrengthEntry.Result.Saved).labelId)
        assertEquals(1, StrengthParser.labels(container.db.strength().get("78")).sumOf { it.sets })
    }

    @Test
    fun `enregistrer avec la seance COROS du jour - le programme de la montre est remplace`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { name, _ -> if (name == "queryActivityLapData") FakeCoros.Reply.Text(com.timot.coroscoach.agent.StrengthTest().free) else FakeCoros.Reply.Text("{}") }
        container.db.metrics().upsertActivities(listOf(ActivityLogEntity("77", "2026-12-23", "Musculation", "Muscu", sportType = "402")))
        repeat(2) { log() }
        val result = GymFlow.save(app, container)
        assertTrue(result.text, result is StrengthEntry.Result.Saved)
        assertEquals("77", (result as StrengthEntry.Result.Saved).labelId)
        assertEquals(1, app.coros.count("tools/call:queryActivityLapData"))
        assertEquals(listOf(StrengthLabel("Squat", 2, reps = 5, weightKg = 102.5)), StrengthParser.labels(container.db.strength().get("77")))
    }

    @Test
    fun `erreur d'enregistrement - la seance reste`() = runBlocking {
        val result = GymFlow.save(app, container)
        assertTrue(result is StrengthEntry.Result.Error)
        assertNotNull(container.gym.session.value)
    }
}
