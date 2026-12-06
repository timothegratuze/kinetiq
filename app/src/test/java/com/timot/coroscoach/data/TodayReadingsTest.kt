package com.timot.coroscoach.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Dernière récup lue : gardée entre deux lancements, datée, relue au-delà de 3 h. */
class TodayReadingsTest {
    private val store = mutableMapOf<String, Long>()
    private var now = LocalDate.of(2026, 10, 17).atTime(7, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun readings() = TodayReadings({ store[it] ?: 0L }, { k, v -> store[k] = v }, { now })

    @Test
    fun `lecture gardee, valeur precedente rendue, relue au dela de 3 h`() {
        val r = readings()
        assertTrue(r.stale())
        assertNull(r.save(92))
        now += 10 * 60 * 60_000L
        assertTrue(r.stale())
        assertEquals(92, r.save(58)!!.percent)
        assertFalse(r.stale())
        // Nouveau lancement de l'app : la valeur est relue des préférences.
        val reloaded = readings().recovery.value!!
        assertEquals(58, reloaded.percent)
        assertTrue(reloaded.on(LocalDate.of(2026, 10, 17), ZoneOffset.UTC))
        assertFalse(reloaded.on(LocalDate.of(2026, 10, 18), ZoneOffset.UTC))
    }
}
