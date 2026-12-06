package com.timot.coroscoach.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.Role
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

/** Rétention : seules les discussions automatiques anciennes partent, sans lien mort. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetentionTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries().build()

    @After fun close() = db.close()

    private val today = LocalDate.of(2026, 10, 19)
    private val now = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun at(date: LocalDate) = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

    private suspend fun conversation(kind: String, date: LocalDate): Long {
        val id = db.conversations().insert(ConversationEntity(title = kind, kind = kind, createdAt = at(date), updatedAt = at(date)))
        db.messages().insert(MessageEntity(conversationId = id, role = Role.ASSISTANT, content = "…", reasoning = "réflexion", createdAt = at(date)))
        return id
    }

    private fun debrief(labelId: String, date: LocalDate, conversationId: Long) = ActivityDebriefEntity(
        labelId = labelId, date = date.toString(), sport = "run", title = labelId, stats = "10 km", details = "bloc COROS",
        keySession = false, status = "done", rpe = 6, conversationId = conversationId,
    )

    @Test
    fun `purge les check-ins et debriefs anciens, garde le reste`() = runBlocking {
        val old = today.minusMonths(14)
        val oldCheckin = conversation(ConversationKind.CHECKIN, old)
        val oldDebrief = conversation(ConversationKind.DEBRIEF, old)
        val raceDebrief = conversation(ConversationKind.DEBRIEF, old)
        val oldChat = conversation(ConversationKind.CHAT, old)
        val oldWeekly = conversation(ConversationKind.WEEKLY, old)
        val recentCheckin = conversation(ConversationKind.CHECKIN, today.minusMonths(2))
        db.dailyChecks().upsert(DailyCheckEntity(date = old.toString(), summary = "", alerts = "", todayWorkouts = "", conversationId = oldCheckin))
        db.debriefs().upsert(debrief("seance", old, oldDebrief))
        db.debriefs().upsert(debrief("course", old, raceDebrief))
        db.races().insert(RaceEntity(name = "10 km", date = old.toString(), debriefLabelId = "course"))

        assertEquals(2, Retention.purge(db, months = 12, now = now, today = today))

        val left = db.conversations().all().map { it.id }.toSet()
        assertEquals(setOf(raceDebrief, oldChat, oldWeekly, recentCheckin), left)
        assertEquals(emptyList<MessageEntity>(), db.messages().list(oldCheckin))
        assertNull(db.dailyChecks().get(old.toString())!!.conversationId)
        val seance = db.debriefs().get("seance")!!
        assertNull(seance.conversationId)
        assertEquals(6, seance.rpe) // RPE gardé, texte brut COROS effacé
        assertEquals("", seance.details)
        assertEquals(raceDebrief, db.debriefs().get("course")!!.conversationId)
        // Raisonnement de plus de 30 jours effacé partout.
        assertNull(db.messages().list(oldChat).single().reasoning)
    }

    @Test
    fun `toujours garder ne touche a rien`() = runBlocking {
        val id = conversation(ConversationKind.CHECKIN, today.minusYears(3))
        assertEquals(0, Retention.purge(db, months = 0, now = now, today = today))
        assertEquals("réflexion", db.messages().list(id).single().reasoning)
    }
}
