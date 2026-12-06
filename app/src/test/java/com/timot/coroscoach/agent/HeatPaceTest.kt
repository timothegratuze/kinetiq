package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatPaceTest {
    @Test
    fun `table de Hadley au prorata`() {
        assertEquals(0.0, HeatPace.raw(100.0), 0.001)
        assertEquals(0.25, HeatPace.raw(105.0), 0.001)
        assertEquals(2.5, HeatPace.raw(135.0), 0.001)
        assertEquals(10.0, HeatPace.raw(190.0), 0.001)
        assertEquals(19.5, HeatPace.dewPoint(28.0, 60), 0.1)
        val hot = HeatPace.of(28.0, 60)!!
        assertEquals(149.5, hot.sumF, 0.1)
        assertEquals(4.5, hot.pct, 0.001) // 4,43 % arrondi à 0,5
        assertEquals(235, HeatPace.slower(225, hot))
        assertFalse(hot.tooHot)
        assertTrue(HeatPace.of(38.0, 60)!!.tooHot)
        assertFalse(HeatPace.of(14.0, 60)!!.shown)
        assertEquals(null, HeatPace.of(28.0, null))
    }

    @Test
    fun `allures du titre et conseil`() {
        assertEquals(listOf(225), HeatPace.paces("6x1000 @ 3:45"))
        assertEquals(listOf(245), HeatPace.paces("3 x 2000 m à 4:05"))
        assertEquals(listOf(250), HeatPace.paces("Tempo 20' 4:10/km"))
        assertEquals(emptyList<Int>(), HeatPace.paces("10 x 1:00/1:00"))
        assertEquals(emptyList<Int>(), HeatPace.paces("SL 1:30:00"))
        val hot = HeatPace.of(28.0, 60)!!
        assertEquals(
            "allures à ralentir d'environ 4,5 % pour le même effort (28 °C, point de rosée 20 °C ; table de Hadley) : 3:45 → 3:55/km",
            HeatPace.advice(hot, listOf(225)),
        )
        assertTrue(HeatPace.advice(hot, listOf(260), "au seuil").endsWith(" : au seuil 4:20 → 4:32/km"))
        assertTrue(HeatPace.advice(HeatPace.of(38.0, 60)!!).startsWith("trop chaud pour un effort intense"))
    }
}
