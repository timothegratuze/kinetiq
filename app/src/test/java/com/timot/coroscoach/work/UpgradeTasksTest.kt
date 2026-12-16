package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.data.BackupFile
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/** Données déjà en base corrigées une fois, import sans doublon, bilan du mois sauté après un bilan de bloc. Courses fictives. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpgradeTasksTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val db get() = app.container.db

    private val original = RaceEntity(name = "10 km de Vaise", date = "2026-10-18", distanceKm = 10.0, priority = "A", officialSeconds = 2600)
    private val copy = RaceEntity(name = "10 km Strava", date = "2026-10-17", distanceKm = 10.1, priority = "B", resultSeconds = 2606)

    @Test
    fun `doublons ignores une seule fois - une course reactivee le reste`() = runBlocking {
        val kept = db.races().insert(original)
        val extra = db.races().insert(copy)
        UpgradeTasks.runOnce(app, db)
        assertFalse(db.races().get(kept)!!.dismissed)
        assertTrue(db.races().get(extra)!!.dismissed)

        db.races().update(db.races().get(extra)!!.copy(dismissed = false))
        UpgradeTasks.runOnce(app, db)
        assertFalse(db.races().get(extra)!!.dismissed)
    }

    @Test
    fun `anciens titres dates, titre change par l'athlete garde`() = runBlocking {
        suspend fun debrief(id: String, date: String, title: String): Long {
            val conversation = db.conversations().insert(ConversationEntity(title = title, kind = ConversationKind.DEBRIEF))
            db.debriefs().upsert(
                ActivityDebriefEntity(labelId = id, date = date, sport = "Outdoor Run", sportType = "100", title = "Lyon Course", stats = "", details = "", keySession = false, status = DebriefStatus.COACH, conversationId = conversation),
            )
            return conversation
        }
        val first = debrief("1", "2026-12-08", "Débrief · Lyon Course")
        val renamed = debrief("2", "2026-12-10", "Ma meilleure sortie")
        val brief = db.conversations().insert(ConversationEntity(title = "Briefing de course", kind = ConversationKind.RACE))
        db.races().insert(original.copy(briefConversationId = brief))
        UpgradeTasks.dateTitles(db)
        assertEquals("Débrief 8/12 · Lyon Course", db.conversations().get(first)!!.title)
        assertEquals("Ma meilleure sortie", db.conversations().get(renamed)!!.title)
        assertEquals("Briefing 18/10 · 10 km de Vaise", db.conversations().get(brief)!!.title)
    }

    @Test
    fun `import - historique Strava d'une course deja la pas ajoute, sauvegarde nettoyee restauree telle quelle`() = runBlocking {
        fun file(vararg races: RaceEntity) = Json.encodeToString(BackupFile.serializer(), BackupFile(exportedAt = "2026-12-06", races = races.toList()))
        db.races().insert(original)
        assertEquals(0, app.container.backup.import(file(copy), applySettings = false).races)
        assertEquals(1, app.container.backup.import(file(copy.copy(name = "5 km Strava", distanceKm = 5.0, resultSeconds = 1250)), applySettings = false).races)

        // Doublon écarté, daté d'avant la course gardée : il ne prend pas sa place à la restauration.
        db.races().all().forEach { db.races().update(it.copy(date = "2020-01-01", name = "ancienne ${it.id}")) }
        app.container.backup.import(file(copy.copy(id = 9, dismissed = true), original.copy(id = 3)), applySettings = false)
        assertEquals(listOf("10 km de Vaise"), db.races().all().filter { !it.dismissed && it.date.startsWith("2026") }.map { it.name })
    }

    @Test
    fun `restauration - course deja reperee dans COROS completee par la sauvegarde, rien de perdu ni de remplace`() = runBlocking {
        val id = db.races().insert(RaceEntity(name = "Course A : 10 km", date = "2026-10-18", distanceKm = 10.0, priority = "A", source = "coros", resultSeconds = 2610))
        val saved = original.copy(id = 3, goal = "43:00", notes = "Parcours plat", lessons = "Partir calme", debriefLabelId = "42", resultSeconds = 2606)
        val file = Json.encodeToString(BackupFile.serializer(), BackupFile(exportedAt = "2026-12-06", races = listOf(saved)))
        assertEquals(0, app.container.backup.import(file, applySettings = false).races)
        val race = db.races().all().single()
        assertEquals(id, race.id)
        assertEquals(listOf("43:00", "Parcours plat", "Partir calme", "42"), listOf(race.goal, race.notes, race.lessons, race.debriefLabelId))
        assertEquals(2600, race.officialSeconds)
        assertEquals(2610, race.resultSeconds)
    }

    @Test
    fun `journal rempli le soir sans check-in du matin - ressenti note, pas de discussion, avis donne sur demande`() = runBlocking {
        app.connectCoros()
        app.container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        app.clock.set(LocalDateTime.now().withHour(22).withMinute(0))
        val today = app.container.today().toString()
        // VFC sous la plage normale : le matin, ce signal appelle le coach.
        app.coros.onTool = { name, _ ->
            FakeCoros.Reply.Text(if (name == SnapshotSection.RECOVERY.tool) "Recovery: 40%" else "{}")
        }
        db.wellness().upsert(WellnessEntity(date = today, fatigue = 2))
        suspend fun run(anyTime: Boolean) = TestListenableWorkerBuilder<MorningCheckInWorker>(app)
            .setInputData(workDataOf(MorningCheckInWorker.KEY_MANUAL to true, MorningCheckInWorker.KEY_ANY_TIME to anyTime)).build().doWork()
        run(anyTime = false)
        assertEquals(0, app.coros.count("llm"))
        assertEquals(null, db.dailyChecks().get(today)!!.conversationId)
        run(anyTime = true)
        assertTrue(app.coros.count("llm") > 0)
    }

    @Test
    fun `bilan du mois - saute quand un bilan de bloc le couvre, fait sinon`() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.connectCoros()
        app.container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        app.clock.set(LocalDateTime.of(2026, 12, 1, 19, 0))
        suspend fun run() = TestListenableWorkerBuilder<MonthlyReviewWorker>(app).setTags(listOf("monthly_review")).build().doWork()
        val race = db.races().insert(original.copy(date = "2026-11-29"))
        assertTrue(run() is ListenableWorker.Result.Success)
        assertEquals(0, app.coros.count("llm"))

        db.races().update(db.races().get(race)!!.copy(priority = "C"))
        assertTrue(run() is ListenableWorker.Result.Success)
        assertTrue(app.coros.count("llm") > 0)
    }
}
