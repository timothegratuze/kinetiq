package com.timot.coroscoach.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SyncMemoTest {
    @Test
    fun `seuls les jours assez anciens deviennent definitifs`() {
        val store = mutableMapOf<String, Long>()
        val memo = SyncMemo({ store[it] ?: 0L }, { k, v -> store[k] = v }, clock = { 1_000L })
        val today = LocalDate.of(2026, 10, 15)
        memo.settle(listOf(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 13)), today)
        assertTrue(memo.daySettled(LocalDate.of(2026, 10, 10)))
        // Avant-hier : la montre peut encore synchroniser, on relira.
        assertFalse(memo.daySettled(LocalDate.of(2026, 10, 13)))
    }

    @Test
    fun `derniere lecture, toutes donnees ou par type`() {
        val store = mutableMapOf<String, Long>()
        var now = 1_000L
        val memo = SyncMemo({ store[it] ?: 0L }, { k, v -> store[k] = v }, clock = { now })
        assertNull(memo.lastAt())
        memo.mark(SyncMemo.Kind.ACTIVITIES)
        now = 5_000L
        memo.mark(SyncMemo.Kind.FITNESS)
        assertEquals(5_000L, memo.lastAt())
        assertEquals(1_000L, memo.lastAt(SyncMemo.Kind.ACTIVITIES))
        assertNull(memo.lastAt(SyncMemo.Kind.WEEK_METRICS))
    }
}
