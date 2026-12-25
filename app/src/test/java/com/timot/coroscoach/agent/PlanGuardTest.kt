package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.mcp.ToolOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Faits réunis par le correcteur : calendrier COROS relu plus loin, moyennes sur ce qui est vraiment connu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlanGuardTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries().build()

    @After
    fun close() = db.close()

    private val today = LocalDate.of(2026, 12, 2)

    /** Calendrier COROS : [answer] reçoit le numéro de la lecture ; null = lecture en échec. */
    private class Calendar(val answer: (Int) -> String?) : CorosTools {
        var reads = 0
        override suspend fun tools() = listOf(ToolSpec(SnapshotSection.SCHEDULE.tool, "", JsonObject(emptyMap()), emptyList(), null, true))
        override suspend fun call(name: String, arguments: JsonObject): ToolOutcome =
            answer(++reads)?.let { ToolOutcome(it, isError = false) } ?: ToolOutcome("Service indisponible", isError = true)
        override suspend fun snapshot() = ""
    }

    private fun args(date: LocalDate, name: String, zone: Int): JsonObject = Json.parseToJsonElement(
        """{"date":"${date.format(DateTimeFormatter.BASIC_ISO_DATE)}","course":{"courseName":"$name","courseDescription":"d","sportType":1,"sections":[{"sectionType":2,"targetType":2,"targetValue":3000,"intensityType":2,"sectionIntensity":$zone}]}}""",
    ).jsonObject

    private suspend fun PlanGuard.key(conversation: Long, date: LocalDate) = review(conversation, "createScheduledWorkout", args(date, "Seuil 2 x 15'", 4))

    private fun List<PlanRules.Violation>.backToBack() = any { it.level == PlanRules.Level.HARD && it.text.contains("Deux séances clés de suite") }

    @Test
    fun `calendrier relu plus loin en echec - les semaines deja lues restent comptees`() = runBlocking {
        val conv = db.conversations().insert(ConversationEntity(title = "Plan"))
        val coros = Calendar { if (it == 1) "2026-12-05\n6x1000 @ 3:45\nEstimated Time: 55:00\nidInPlan: 77" else null }
        val guard = PlanGuard(db, coros, today)
        assertTrue(guard.key(conv, LocalDate.of(2026, 12, 6)).backToBack())
        assertTrue(guard.scheduleRead)

        // Séance à J+50 : la relecture échoue ; dit sur la carte, et la carte ancienne ne passe pas pour revérifiée.
        val far = guard.key(conv, today.plusDays(50))
        assertTrue(far.toString(), far.any { it.level == PlanRules.Level.SOFT && it.text.startsWith("Calendrier COROS lu jusqu'au") })
        assertFalse(guard.scheduleRead)

        // La séance clé du 5 est toujours connue : le 6 reste bloqué.
        assertTrue(guard.key(conv, LocalDate.of(2026, 12, 6)).backToBack())
        assertTrue(guard.scheduleRead)
        assertEquals(2, coros.reads)
    }

    @Test
    fun `calendrier illisible - une seule lecture pour le tour, signalee sur chaque carte`() = runBlocking {
        val conv = db.conversations().insert(ConversationEntity(title = "Plan"))
        val coros = Calendar { null }
        val guard = PlanGuard(db, coros, today)
        repeat(3) { i ->
            val v = guard.key(conv, today.plusDays(3L + i))
            assertTrue(v.toString(), v.any { it.level == PlanRules.Level.SOFT && it.text.startsWith("Calendrier COROS non lu") })
        }
        assertFalse(guard.scheduleRead)
        assertEquals(1, coros.reads)
    }

    @Test
    fun `charge de fond - moyenne sur les semaines vraiment connues`() = runBlocking {
        // Fiches COROS depuis 3 semaines seulement (téléphone neuf) : 300 de charge par semaine, 60 min de course.
        suspend fun runs(weeks: Int) = (0 until weeks).forEach { w ->
            listOf(2L, 4L, 6L).forEach { d ->
                val date = today.minusDays(w * 7L + d).toString()
                val id = "$date"
                db.metrics().upsertActivities(listOf(ActivityLogEntity(id, date, "Outdoor Run", "Footing", 3_600, 11.0)))
                db.details().upsert(ActivityDetailEntity(labelId = id, date = date, corosLoad = 100))
            }
            Unit
        }
        val conv = db.conversations().insert(ConversationEntity(title = "Plan"))
        suspend fun ratio(): String = PlanGuard(db, Calendar { "" }, today)
            .review(conv, "createScheduledWorkout", args(today.plusDays(6), "Footing", 2)).joinToString("\n") { it.text }
        runs(3)
        db.details().upsert(ActivityDetailEntity(labelId = "first", date = today.minusDays(21).toString(), corosLoad = 0))
        // Semaine suivante : une séance de 50 min, soit 83 de charge, loin de la moyenne ; aucune alerte dans les deux cas.
        assertFalse(ratio().contains("Charge COROS prévue"))
        val others = (0..3).map { today.plusDays(5L + it) }
        others.forEach { d ->
            db.actions().insert(
                com.timot.coroscoach.data.db.PendingActionEntity(
                    conversationId = conv, toolCallId = "c$d", toolName = "createScheduledWorkout", argumentsJson = args(d, "Footing", 2).toString(), title = "Footing",
                ),
            )
        }
        // 5 footings de 50 min (≈ 417) pour 300 de moyenne : 1,39, vigilance ; divisée par 4 semaines, elle aurait dit 1,85.
        val text = ratio()
        assertTrue(text, text.contains("fois la moyenne des 4 dernières semaines (300)"))
    }
}
