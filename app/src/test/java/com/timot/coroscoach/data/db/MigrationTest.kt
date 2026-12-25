package com.timot.coroscoach.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Reproduit une base d'une version antérieure (comme celle du téléphone) et vérifie les AutoMigrations jusqu'à la version courante. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    private companion object {
        /** Pas « coach.db » : l'app (créée par Robolectric) ouvre sa propre base au démarrage. */
        const val TEST_DB = "migration-test.db"
    }

    @Test
    fun `migration 1 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(1) }

    @Test
    fun `migration 2 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(2) }

    @Test
    fun `migration 3 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(3) }

    @Test
    fun `migration 4 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(4) }

    @Test
    fun `migration 5 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(5) }

    @Test
    fun `migration 6 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(6) }

    @Test
    fun `migration 7 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(7) }

    @Test
    fun `migration 8 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(8) }

    @Test
    fun `migration 9 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(9) }

    @Test
    fun `migration 10 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(10) }

    @Test
    fun `migration 11 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(11) }

    @Test
    fun `migration 12 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(12) }

    @Test
    fun `migration 13 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(13) }

    @Test
    fun `migration 14 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(14) }

    @Test
    fun `migration 15 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(15) }

    @Test
    fun `migration 16 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(16) }

    @Test
    fun `migration 17 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(17) }

    @Test
    fun `migration 18 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(18) }

    @Test
    fun `migration 19 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(19) }

    @Test
    fun `migration 20 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(20) }

    @Test
    fun `migration 22 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(22) }

    @Test
    fun `migration 33 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(33) }

    @Test
    fun `migration 35 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(35) }

    @Test
    fun `migration 34 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(34) }

    @Test
    fun `migration 36 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(36) }

    @Test
    fun `migration 33 vers 34, activites sans startEpochSec`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(33, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "INSERT INTO activity_log (labelId, date, sport, title, durationSeconds, distanceKm, avgHr, sportType) " +
                    "VALUES ('a1', '2026-10-13', 'Outdoor Run', 'Footing', 3000, 10.0, 145, '100')",
            )
            db.version = 33
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val legacy = room.metrics().activity("a1")!!
        assertEquals(null, legacy.startEpochSec)
        assertEquals("Footing", legacy.title)
        room.metrics().upsertActivities(
            listOf(
                ActivityLogEntity(
                    labelId = "a2",
                    date = "2026-10-14",
                    sport = "Outdoor Run",
                    title = "Seuil",
                    durationSeconds = 3600,
                    distanceKm = 12.0,
                    avgHr = 160,
                    sportType = "100",
                    startEpochSec = 1791910857L,
                ),
            ),
        )
        assertEquals(1791910857L, room.metrics().activity("a2")!!.startEpochSec)
        room.close()
    }

    @Test
    fun `migration 29 vers 30, charpente sans recalage des allures`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(29, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO plan_frames (id, startDate, status, runDays, baseKm, peakKm, notes, createdAt) VALUES (1, '2026-10-26', 'active', 4, 30.0, 36.0, '', 0)")
            db.version = 29
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val frame = room.frames().active()!!
        assertEquals(listOf<Any?>(4, null, null), listOf(frame.runDays, frame.paceOffsetSec, frame.paceDriftDismissed))
        room.close()
    }

    @Test
    fun `migration 28 vers 29, propositions sans seance remplacee`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(28, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "INSERT INTO pending_actions (id, conversationId, toolCallId, toolName, argumentsJson, title, status, batchId, createdAt, updatedAt) " +
                    "VALUES (5, 1, 'c1', 'createScheduledWorkout', '{}', 'Footing', 'pending', 7, 0, 0)",
            )
            db.version = 28
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val action = room.actions().get(5)!!
        assertEquals(listOf<Any?>("Footing", 7L, null, null), listOf(action.title, action.batchId, action.replacesIdInPlan, action.replacesLabel))
        room.close()
    }

    @Test
    fun `migration 27 vers 28, semaine sans brief du dimanche`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(27, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO plan_frames (id, startDate, status, runDays, baseKm, peakKm, notes, createdAt) VALUES (1, '2026-10-26', 'active', 4, 30.0, 36.0, '', 0)")
            db.execSQL("INSERT INTO frame_weeks (frameId, weekStart, phase, deload, targetKm, longRunMaxMin, keys, why, adjustedKm, adjustmentReason) VALUES (1, '2026-10-26', 'BASE', 0, 33.0, 80, 'THRESHOLD,LONG', 'Base', 30.0, 'fatigue')")
            db.version = 27
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val week = room.frames().weeks(1).single()
        assertEquals(listOf<Any?>(30.0, "fatigue", null, null), listOf(week.effectiveKm, week.adjustmentReason, week.weekKind, week.briefSentAt))
        room.close()
    }

    @Test
    fun `migration 26 vers 27, semaines de la charpente intactes sans ajustement`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(26, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO plan_frames (id, startDate, status, runDays, baseKm, peakKm, notes, createdAt) VALUES (1, '2026-10-26', 'active', 4, 30.0, 36.0, '', 0)")
            db.execSQL("INSERT INTO frame_weeks (frameId, weekStart, phase, deload, targetKm, longRunMaxMin, keys, why) VALUES (1, '2026-10-26', 'BASE', 0, 33.0, 80, 'THRESHOLD,LONG', 'Base')")
            db.version = 26
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val week = room.frames().weeks(1).single()
        assertEquals(listOf<Any?>(33.0, 33.0, null), listOf(week.targetKm, week.effectiveKm, week.adjustmentReason))
        room.close()
    }

    @Test
    fun `migration 25 vers 26, tables de la charpente creees`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(25, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO races (id, name, date, sport, goal, priority, notes, source, dismissed, briefSent, createdAt) VALUES (4, 'Cursa', '2026-11-15', 'run', '', 'A', '', 'manual', 0, 0, 0)")
            db.version = 25
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        assertEquals("Cursa", room.races().get(4)!!.name)
        val id = room.frames().insert(PlanFrameEntity(raceId = 4, startDate = "2026-10-26", runDays = 4, baseKm = 30.0, peakKm = 36.0))
        room.frames().insertWeeks(listOf(FrameWeekEntity(id, "2026-10-26", "BASE", targetKm = 30.0, longRunMaxMin = 80, keys = "THRESHOLD,LONG", why = "Base")))
        assertEquals(1, room.frames().weeks(room.frames().active()!!.id).size)
        room.close()
    }

    @Test
    fun `migration 24 vers 25, propositions intactes hors lot`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(24, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "INSERT INTO pending_actions (id, conversationId, toolCallId, toolName, argumentsJson, title, status, warnings, createdAt, updatedAt) " +
                    "VALUES (5, 1, 'c1', 'createScheduledWorkout', '{}', 'Footing', 'pending', 'Hausse', 0, 0)",
            )
            db.version = 24
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val action = room.actions().get(5)!!
        assertEquals(listOf("Footing", "Hausse"), listOf(action.title, action.warnings))
        assertEquals(null, action.batchId)
        room.close()
    }

    @Test
    fun `migration 23 vers 24, propositions intactes sans point de vigilance`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(23, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "INSERT INTO pending_actions (id, conversationId, toolCallId, toolName, argumentsJson, title, status, createdAt, updatedAt) " +
                    "VALUES (5, 1, 'c1', 'createScheduledWorkout', '{}', 'Footing', 'pending', 0, 0)",
            )
            db.version = 23
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val action = room.actions().get(5)!!
        assertEquals(listOf("Footing", "pending"), listOf(action.title, action.status))
        assertEquals(null, action.warnings)
        room.close()
    }

    @Test
    fun `migration 22 vers 23, conflits agenda et debriefs intacts, index des debriefs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(22, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO agenda_conflicts (`key`, date, notifiedAt) VALUES ('missed:2026-10-22:SL', '2026-10-22', 1)")
            db.execSQL("INSERT INTO activity_debriefs (labelId, date, sport, sportType, title, stats, details, keySession, status, pain, painNote, note, createdAt) VALUES ('9', '2026-10-22', 'Outdoor Run', '100', 'SL', '', '', 1, 'awaiting', 0, '', '', 0)")
            db.version = 22
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        assertEquals(listOf("missed:2026-10-22:SL"), room.agenda().keys())
        assertEquals("awaiting", room.debriefs().get("9")!!.status)
        val indexes = room.openHelper.readableDatabase.query("PRAGMA index_list('activity_debriefs')").use { c ->
            generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }.toList()
        }
        assertEquals(listOf("index_activity_debriefs_date", "index_activity_debriefs_status"), indexes.filter { it.startsWith("index_") }.sorted())
        room.close()
    }

    @Test
    fun `migration 21 vers la version courante conserve profil et discussions`() = runBlocking { checkMigrationFrom(21) }

    @Test
    fun `migration 21 vers 22, activites intactes et index sur la date`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(21, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO activity_log (labelId, date, sport, title, durationSeconds) VALUES ('8', '2026-10-14', 'Outdoor Run', 'Cursa', 2472)")
            db.version = 21
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        assertEquals("Cursa", room.metrics().activity("8")!!.title)
        assertEquals(listOf("8"), room.metrics().activitiesSince("2026-10-01").map { it.labelId })
        val indexes = room.openHelper.readableDatabase.query("PRAGMA index_list('activity_log')").use { c ->
            generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }.toList()
        }
        assertEquals(listOf("index_activity_log_date"), indexes.filter { it.startsWith("index_") })
        room.close()
    }

    @Test
    fun `migration 20 vers 21, course intacte, temps officiel et triathlon vides`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(20, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO races (id, name, date, sport, goal, priority, notes, source, dismissed, briefSent, createdAt, resultSeconds) VALUES (5, 'Cursa', '2025-11-16', 'run', '', 'B', '', 'manual', 0, 1, 0, 2472)")
            db.version = 20
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val race = room.races().get(5)!!
        assertEquals(2472 to null, race.resultSeconds to race.officialSeconds)
        assertEquals(null to null, race.triFormat to race.swimSeconds)
        room.races().update(race.copy(officialSeconds = 2465, triFormat = "m", runSeconds = 2675))
        assertEquals(2465 to 2675, room.races().get(5)!!.officialSeconds to room.races().get(5)!!.runSeconds)
        room.close()
    }

    @Test
    fun `migration 19 vers 20, activites intactes et etiquettes vides`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(19, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO activity_log (labelId, date, sport, title, durationSeconds) VALUES ('8', '2026-10-14', 'Outdoor Run', 'Lyon Course', 2700)")
            db.version = 19
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        assertEquals("Lyon Course", room.metrics().activitiesBetween("2026-10-14", "2026-10-14").single().title)
        assertEquals(emptyList<SessionLabelEntity>(), room.sessionLabels().all())
        room.sessionLabels().upsert(SessionLabelEntity("8", "2026-10-14", "fractionne", "10 x 400 m", "Lyon Course"))
        assertEquals("10 x 400 m", room.sessionLabels().get("8")!!.structure)
        room.close()
    }

    @Test
    fun `migration 18 vers 19, detail et course intacts, tours et bilan de bloc vides`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(18, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO activity_details (labelId, date, lapSummary, efficiency, fetchedAt) VALUES ('7', '2026-10-14', 'Fractionné : 6 répétitions', 1.5, 0)")
            db.execSQL("INSERT INTO races (id, name, date, sport, goal, priority, notes, source, dismissed, briefSent, createdAt) VALUES (3, 'Cursa', '2026-11-15', 'run', '43:00', 'A', '', 'coros', 0, 0, 0)")
            db.version = 18
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val detail = room.details().get("7")!!
        assertEquals("Fractionné : 6 répétitions" to null, detail.lapSummary to detail.laps)
        room.details().upsert(detail.copy(laps = "[]"))
        assertEquals("[]", room.details().get("7")!!.laps)
        val race = room.races().get(3)!!
        assertEquals("43:00" to null, race.goal to race.blockReviewConversationId)
        room.races().update(race.copy(blockReviewConversationId = 12))
        assertEquals(12L, room.races().get(3)!!.blockReviewConversationId)
        room.close()
    }

    @Test
    fun `migration 15 vers 16, journal existant intact et habitudes vides`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        createAt(15, file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("INSERT INTO wellness (date, feeling, fatigue, soreness, stress, pain, painNote, note, updatedAt) VALUES ('2026-10-15', 'good', 2, 4, 1, 1, 'mollet', 'bien dormi', 0)")
            db.version = 15
        }
        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        val w = room.wellness().get("2026-10-15")!!
        assertEquals(listOf("good", "mollet", "bien dormi"), listOf(w.feeling, w.painNote, w.note))
        assertEquals(4, w.soreness)
        assertEquals(false, w.habitsLogged)
        assertEquals("", w.caffeineSources)
        assertEquals(null, room.status().current())
        room.status().insert(AthleteStatusEntity(kind = "sick_head", startDate = "2026-10-15"))
        assertEquals("sick_head", room.status().current()!!.kind)
        room.close()
    }

    /** Crée une base vide au schéma [version] exporté. */
    private fun createAt(version: Int, file: File) {
        val schema = Json.parseToJsonElement(
            File("schemas/com.timot.coroscoach.data.db.CoachDatabase/$version.json").readText(),
        ).jsonObject["database"]!!.jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
        }
    }

    private suspend fun checkMigrationFrom(version: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath(TEST_DB).apply { parentFile?.mkdirs(); delete() }
        val schema = Json.parseToJsonElement(
            File("schemas/com.timot.coroscoach.data.db.CoachDatabase/$version.json").readText(),
        ).jsonObject["database"]!!.jsonObject

        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL("INSERT INTO athlete_profile (id, goals, targetRace, targetDate, level, weeklyVolume, availability, injuries, preferences, zones, notes, updatedAt) VALUES (1, 'Sub 40 au 10 km', 'Vaise', '2026-10-18', '', '', '', '', '', '', '', 0)")
            db.execSQL("INSERT INTO conversations (id, title, kind, createdAt, updatedAt) VALUES (9, 'Vaise', 'chat', 0, 0)")
            db.version = version
        }

        val room = Room.databaseBuilder(context, CoachDatabase::class.java, TEST_DB).allowMainThreadQueries().build()
        assertEquals("Sub 40 au 10 km", room.profile().get()!!.goals)
        assertEquals("Vaise", room.conversations().get(9)!!.title)
        assertEquals(null to 0L, room.conversations().get(9)!!.let { it.summary to it.summaryUpTo })
        assertEquals(null, room.conversations().get(9)!!.focus)
        room.conversations().setSummary(9, "- objectif sub 40", 42)
        assertEquals("- objectif sub 40" to 42L, room.conversations().get(9)!!.let { it.summary to it.summaryUpTo })
        room.wellness().upsert(WellnessEntity(date = "2026-10-14", feeling = Feeling.GOOD))
        room.dailyChecks().upsert(DailyCheckEntity(date = "2026-10-14", summary = "Récup 90 %", alerts = "", todayWorkouts = "EF 40'"))
        assertEquals(Feeling.GOOD, room.wellness().get("2026-10-14")!!.feeling)
        room.debriefs().upsert(
            ActivityDebriefEntity(
                labelId = "1", date = "2026-10-14", sport = "Outdoor Run", title = "EF", stats = "", details = "",
                keySession = false, status = DebriefStatus.AWAITING,
            ),
        )
        assertEquals(1, room.debriefs().allIds().size)
        val raceId = room.races().insert(RaceEntity(name = "Vaise 10 km", date = "2026-10-18"))
        assertEquals("Vaise 10 km", room.races().on("2026-10-18")!!.name)
        room.races().update(room.races().get(raceId)!!.copy(resultSeconds = 2387, lessons = "Partir moins vite"))
        assertEquals("Partir moins vite", room.races().get(raceId)!!.lessons)
        assertEquals(raceId, room.races().get(raceId)!!.id)
        room.metrics().upsert(DailyMetricEntity(date = "2026-10-14", hrv = 83))
        assertEquals(83, room.metrics().get("2026-10-14")!!.hrv)
        room.strength().upsert(listOf(StrengthSessionEntity("1", "2026-10-11", tonnageKg = 4980.0, sets = 24, reps = 220, bodyweightSets = 8)))
        assertEquals(listOf("1"), room.strength().ids(1))
        assertEquals(emptyList<String>(), room.strength().ids(2)) // calcul antérieur : à relire
        room.programs().insert(StrengthProgramEntity(title = "Jambes", exercises = "[]"))
        assertEquals(false, room.programs().all().single().archived)
        room.predictions().upsert(listOf(RacePredictionEntity("2026-10-15", tenKSec = 2484)))
        assertEquals(2484, room.predictions().all().single().tenKSec)
        val messageId = room.messages().insert(MessageEntity(conversationId = 9, role = Role.ASSISTANT, content = "ok", model = "MiMo · mimo-v2.6-flash (secours)"))
        assertEquals("MiMo · mimo-v2.6-flash (secours)", room.messages().list(9).single { it.id == messageId }.model)
        room.close()
    }
}
