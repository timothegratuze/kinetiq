package com.timot.coroscoach.ui

import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatItemsTest {
    private fun action(id: Long, at: Long, batch: Long?) =
        PendingActionEntity(id = id, conversationId = 1, toolCallId = "c$id", toolName = "createScheduledWorkout", argumentsJson = "{}", title = "S$id", createdAt = at, batchId = batch)

    @Test
    fun `propositions d'un meme tour groupees, seules ou sans lot a part, dans l'ordre du fil`() {
        val messages = listOf(
            MessageEntity(id = 1, conversationId = 1, role = Role.USER, content = "Prépare ma semaine", createdAt = 10),
            MessageEntity(id = 2, conversationId = 1, role = Role.ASSISTANT, content = "Voici la semaine.", createdAt = 40),
        )
        val actions = listOf(action(1, 20, 100), action(2, 21, 100), action(3, 22, 100), action(4, 50, 200), action(5, 60, null))
        val items = buildItems(messages, actions)
        assertEquals(listOf("m1", "b1", "m2", "a4", "a5"), items.map { it.key })
        assertEquals(listOf(1L, 2L, 3L), (items[1] as ChatItem.Batch).actions.map { it.id })
    }
}
