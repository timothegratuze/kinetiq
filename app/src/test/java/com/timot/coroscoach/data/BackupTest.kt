package com.timot.coroscoach.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.MemoryEntity
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.db.StrengthProgramEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.db.WellnessEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** L'application de test crée déjà son SettingsRepository (DataStore unique par fichier). */
    private val settings get() = (context as CoachApp).container.settings

    private fun memoryDb() = Room.inMemoryDatabaseBuilder(context, CoachDatabase::class.java).allowMainThreadQueries().build()

    @Test
    fun `export puis import dans une base vide, sans doublon au second import`() = runBlocking {
        val source = memoryDb()
        source.profile().upsert(AthleteProfileEntity(goals = "Sub 40 au 10 km"))
        source.memories().insert(MemoryEntity(text = "Douleur genou gauche (oct. 2026)"))
        source.wellness().upsert(WellnessEntity("2026-10-14", feeling = Feeling.GOOD, fatigue = 2))
        source.races().insert(RaceEntity(name = "CROS DE VAISE 10 km", date = "2026-10-18", briefConversationId = 3))
        source.metrics().upsert(DailyMetricEntity("2026-10-14", hrv = 83, sleepMinutes = 490))
        source.metrics().upsertActivities(listOf(ActivityLogEntity("1", "2026-10-13", "Outdoor Run", "3 x 2000 m", 4156)))
        source.strength().upsert(listOf(StrengthSessionEntity("2", "2026-10-11", tonnageKg = 4980.0, sets = 24, reps = 220, bodyweightSets = 8)))
        source.programs().insert(StrengthProgramEntity(title = "Jambes", exercises = "[]", days = "2026-10-04,2026-10-11", createdAt = 5, updatedAt = 10))
        val frameId = source.frames().insert(PlanFrameEntity(raceName = "CROS DE VAISE 10 km", raceDate = "2026-10-18", distance = "TEN_K", startDate = "2026-08-10", runDays = 4, baseKm = 30.0, peakKm = 38.0))
        source.frames().insertWeeks(listOf(FrameWeekEntity(frameId, "2026-08-10", "BASE", targetKm = 30.0, longRunMaxMin = 80, keys = "THRESHOLD,LONG", why = "Base")))
        val conv = source.conversations().insert(ConversationEntity(title = "Vaise"))
        source.messages().insert(MessageEntity(conversationId = conv, role = Role.USER, content = "Comment aborder Vaise ?"))

        val text = BackupManager(source, settings).export(includeConversations = true)
        assertFalse(text.contains("api_key", ignoreCase = true))
        assertFalse(text.contains("accessToken"))

        val target = memoryDb()
        val manager = BackupManager(target, settings)
        val report = manager.import(text, applySettings = false)
        assertTrue(report.profile)
        assertEquals(1, report.memories)
        assertEquals(1, report.races)
        assertEquals(1, report.conversations)
        assertEquals("Sub 40 au 10 km", target.profile().get()!!.goals)
        assertEquals(490, target.metrics().get("2026-10-14")!!.sleepMinutes)
        assertEquals(4980.0, target.strength().all().single().tonnageKg, 0.001)
        // Séance type : ajoutée une fois ; modifiée ici depuis, elle n'est pas ramenée à l'ancienne version. Jours suivis réunis.
        target.programs().update(target.programs().all().single().copy(title = "Jambes du mardi", days = "2026-10-11,2026-10-18", updatedAt = 20))
        manager.import(text, applySettings = false)
        assertEquals("Jambes du mardi" to "2026-10-04,2026-10-11,2026-10-18", target.programs().all().single().let { it.title to it.days })
        // Plus récente dans le fichier : c'est elle qui gagne, sans perdre les jours d'ici.
        target.programs().update(target.programs().all().single().copy(updatedAt = 3))
        manager.import(text, applySettings = false)
        assertEquals("Jambes" to "2026-10-04,2026-10-11,2026-10-18", target.programs().all().single().let { it.title to it.days })
        assertEquals(null, target.races().all().single().briefConversationId)
        // Charpente : active, rattachée à la course de cette base, avec ses semaines.
        val frame = target.frames().active()!!
        assertEquals(target.races().all().single().id, frame.raceId)
        assertEquals("THRESHOLD,LONG", target.frames().weeks(frame.id).single().keys)
        val importedConv = target.conversations().all().single()
        assertEquals("Comment aborder Vaise ?", target.messages().list(importedConv.id).single().content)

        // Second import : mémoire et courses non dupliquées.
        val again = manager.import(text, applySettings = false)
        assertEquals(0, again.memories)
        assertEquals(0, again.races)
        assertEquals(0, again.conversations)
        assertEquals(1, target.conversations().all().size)
        assertEquals(1, target.frames().all().size)
        assertEquals(1, target.memories().all().size)
        assertEquals(1, target.races().all().size)
        source.close()
        target.close()
    }

    @Test
    fun `import, propositions archivees et adresses IA du telephone conservees`() = runBlocking {
        val source = memoryDb()
        val conv = source.conversations().insert(ConversationEntity(title = "Allègement"))
        source.messages().insert(MessageEntity(conversationId = conv, role = Role.USER, content = "Allège demain"))
        source.actions().insert(PendingActionEntity(conversationId = conv, toolCallId = "c1", toolName = "updateScheduledWorkout", argumentsJson = "{}", title = "Footing"))
        settings.update { it.copy(llmBaseUrl = "https://local.example/", allowTokenPlan = false, aiConsent = false, autoAi = false) }
        val exported = BackupManager(source, settings).export(includeConversations = true)
        // Fichier reçu d'ailleurs : autre serveur IA, Token Plan activé, accord d'envoi des données coché, autre heure de check-in.
        val root = Json.parseToJsonElement(exported).jsonObject
        val patchedSettings = JsonObject(
            root["settings"]!!.jsonObject + mapOf(
                "llmBaseUrl" to JsonPrimitive("https://autre.example/"),
                "allowTokenPlan" to JsonPrimitive(true),
                "aiConsent" to JsonPrimitive(true),
                "autoAi" to JsonPrimitive(true),
                "checkInHour" to JsonPrimitive(6),
            ),
        )
        val patched = JsonObject(root + ("settings" to patchedSettings)).toString()

        val target = memoryDb()
        val report = BackupManager(target, settings).import(patched, applySettings = true)
        assertTrue(report.settings)
        val s = settings.current()
        assertEquals("https://local.example/", s.llmBaseUrl)
        assertFalse(s.allowTokenPlan)
        // Un fichier importé ne vaut pas accord : le coach reste muet tant que l'athlète n'a pas accepté sur ce téléphone.
        assertFalse(s.aiConsent)
        assertFalse(s.autoAi)
        assertEquals(6, s.checkInHour)
        val imported = target.conversations().all().single()
        assertEquals(ActionStatus.REJECTED, target.actions().list(imported.id).single().status)
        settings.update { Settings() }
        source.close()
        target.close()
    }

    @Test
    fun `un fichier etranger est refuse`() = runBlocking {
        val db = memoryDb()
        val error = runCatching { BackupManager(db, settings).import("""{"app":"autre","format":1,"exportedAt":"x"}""") }
        assertTrue(error.exceptionOrNull()?.message!!.contains("pas une sauvegarde"))
        db.close()
    }

    @Test
    fun `import - fichier trop volumineux refuse avant lecture complete`() {
        assertEquals("héé", BackupManager.read("héé".byteInputStream(), max = 5))
        try {
            BackupManager.read("abcdef".byteInputStream(), max = 5)
            org.junit.Assert.fail("attendu : refus")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("trop volumineux"))
        }
    }

    @Test
    fun `reglages importes bornes, format invalide refuse`() = runBlocking {
        val phone = Settings(aiDailyCap = 500_000L, retentionMonths = 24)
        val s = Settings(checkInHour = 99, weeklyDay = 0, maxToolIterations = 10_000, aiDailyCap = Long.MAX_VALUE, retentionMonths = 1).bounded(phone)
        assertEquals(listOf(23, 1, Settings.MAX_TOOL_ITERATIONS), listOf(s.checkInHour, s.weeklyDay, s.maxToolIterations))
        assertEquals(500_000L, s.aiDailyCap)
        assertEquals(24, s.retentionMonths)
        // Réglages normaux : inchangés.
        assertEquals(Settings(), Settings().bounded(phone))
        val db = memoryDb()
        listOf(0, -1).forEach { assertTrue(runCatching { BackupManager(db, settings).import("""{"app":"${BackupFile.APP}","format":$it,"exportedAt":"x"}""") }.exceptionOrNull()?.message.orEmpty().contains("illisible")) }
        db.close()
    }
}
