package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryWeekTest {
    private val week = FrameWeekEntity(frameId = 1, weekStart = "2026-12-28", phase = "BASE", deload = true, targetKm = 24.0, longRunMaxMin = 70, keys = "THRESHOLD,LONG", why = "")

    @Test
    fun `temps vise - 30 pour cent de moins que les semaines d'avant, au quart d'heure`() {
        assertEquals(RecoveryWeek.Hours(usual = 480, target = 330), RecoveryWeek.hours(listOf(470, 480, 490)))
        // Semaine vide ignorée ; une seule semaine ne fait pas une habitude.
        assertEquals(RecoveryWeek.Hours(usual = 480, target = 330), RecoveryWeek.hours(listOf(480, 0, 480)))
        assertNull(RecoveryWeek.hours(listOf(480, 0, 0)))
        assertNull(RecoveryWeek.hours(emptyList()))
    }

    @Test
    fun `annonce - seulement les disciplines de la semaine type`() {
        val text = RecoveryWeek.notice(week, WeekShape(swim = 0, bike = 0), hours = null)
        assertEquals(
            "Semaine de récup : course 24 km ; muscu 1 séance (charges −10 à −15 %, moitié moins de séries, 3 à 4 répétitions en réserve) ; " +
                "un jour de repos complet. En tout, environ 30 % de temps en moins.",
            text,
        )
        // Volume ajusté pour la semaine : c'est lui qui est annoncé.
        assertTrue(RecoveryWeek.notice(week.copy(adjustedKm = 21.5), WeekShape(), null).startsWith("Semaine de récup : course 21,5 km"))
    }
}
