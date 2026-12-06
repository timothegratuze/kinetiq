package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleParserTest {
    private val sample = """
        Training Schedule
        ========================

        2026-10-14
        EF 40' + 4 lignes droites
        Standalone workout (scheduled from the workout library)
        idInPlan: 85
        Distance: 7.43 km
        Estimated Time: 45:16
        Load: 49 TL
        To view or modify this workout, use queryScheduledWorkoutDetails then updateScheduledWorkout.

        2026-10-15
        EF 30'
        Distance: 5.00 km

        Renfo gainage
        Estimated Time: 20:00
    """.trimIndent()

    @Test
    fun `lit les seances par date et ignore l'en-tete et les consignes`() {
        val rows = ScheduleParser.parse(sample)
        assertEquals(listOf("EF 40' + 4 lignes droites", "EF 30'", "Renfo gainage"), rows.map { it.title })
        assertEquals("Distance: 7.43 km · Estimated Time: 45:16 · Load: 49 TL", rows[0].details)
        assertFalse(rows[0].details.contains("idInPlan"))
        assertEquals(listOf(85, null, null), rows.map { it.idInPlan })
        assertTrue(rows[0].date!!.startsWith("Mercredi 14"))
        // Bloc sans date : hérite du 15
        assertEquals(rows[1].date, rows[2].date)
    }
}
