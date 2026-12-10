package com.timot.coroscoach.widget

import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WidgetContentTest {
    private val state = WidgetState(
        date = "2026-10-14",
        todayWorkouts = listOf("EF 40' + 4 lignes droites"),
        tomorrowWorkouts = listOf("EF 30' (ou repos si fatigue)"),
        summary = "Récup 90 % · VFC 83 ms (72-100) · Sommeil 8h10 (82) · FC repos 50",
        alerts = emptyList(),
    )
    private val vaise = RaceEntity(id = 1, name = "CROS DE VAISE 10 km", date = "2026-10-18")

    @Test
    fun `le matin, seance du jour, recup et rappel du ressenti`() {
        val c = WidgetContent.from(state, vaise, feelingFilled = false, now = LocalDateTime.of(2026, 10, 14, 8, 0))
        assertEquals("Coach · mer. 14/10", c.header)
        assertEquals("Aujourd'hui", c.workoutLabel)
        assertEquals("EF 40' + 4 lignes droites", c.workouts)
        assertEquals("Course : CROS DE VAISE 10 km dans 4 j", c.race)
        assertTrue(c.askFeeling)
        assertFalse(c.stale)
    }

    @Test
    fun `le soir, la seance du lendemain`() {
        val c = WidgetContent.from(state, null, feelingFilled = true, now = LocalDateTime.of(2026, 10, 14, 21, 0))
        assertEquals("Demain", c.workoutLabel)
        assertEquals("EF 30' (ou repos si fatigue)", c.workouts)
        assertFalse(c.askFeeling)
        assertNull(c.race)
    }

    @Test
    fun `donnees d'hier signalees comme a actualiser`() {
        val c = WidgetContent.from(state, vaise, feelingFilled = false, now = LocalDateTime.of(2026, 10, 15, 8, 0))
        assertTrue(c.stale)
        assertEquals("Touche ↻ pour actualiser", c.workouts)
        assertNull(c.summary)
        assertFalse(c.askFeeling)
    }

    @Test
    fun `alerte et course lointaine`() {
        val alerted = state.copy(alerts = listOf("Sommeil court (5h40)"))
        val far = vaise.copy(date = "2026-12-06")
        val c = WidgetContent.from(alerted, far, feelingFilled = true, now = LocalDateTime.of(2026, 10, 14, 9, 0))
        assertEquals("À surveiller : Sommeil court (5h40)", c.alert)
        assertNull(c.race)
    }
}
