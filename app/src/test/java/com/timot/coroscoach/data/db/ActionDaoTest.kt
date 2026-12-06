package com.timot.coroscoach.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActionDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    @After
    fun tearDown() = db.close()

    @Test
    fun `double tap, une seule execution, refus impossible une fois prise`() = runBlocking {
        val conv = db.conversations().insert(ConversationEntity(title = "t"))
        val id = db.actions().insert(PendingActionEntity(conversationId = conv, toolCallId = "c1", toolName = "updateScheduledWorkout", argumentsJson = "{}", title = "Allègement"))
        assertEquals(1, db.actions().claim(id))
        assertEquals(0, db.actions().claim(id))
        assertEquals(0, db.actions().claimReject(id))
        assertEquals(ActionStatus.EXECUTING, db.actions().get(id)!!.status)
        // Échec COROS : la proposition peut être revalidée.
        db.actions().update(db.actions().get(id)!!.copy(status = ActionStatus.FAILED))
        assertEquals(1, db.actions().claim(id))
    }
}
