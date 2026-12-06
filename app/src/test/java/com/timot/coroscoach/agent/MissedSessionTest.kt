package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MissedSessionTest {
    private val today = LocalDate.of(2026, 10, 20)
    private val plan = listOf(
        PlanRow("6x1000 @ 3:45", null, "Estimated Time: 55:00", isoDate = "2026-10-20"),
        PlanRow("Muscu jambes", null, "", isoDate = "2026-10-20"),
        PlanRow("SL 18 km", null, "Estimated Time: 1:35:00", isoDate = "2026-10-22"),
    )

    private fun run(date: String, title: String, seconds: Int = 3000, sport: String = "Outdoor Run") =
        ActivityLogEntity("$date-$title", date, sport, title, seconds, 10.0)

    @Test
    fun `seance cle du jour absente de COROS`() {
        val missed = MissedSession.find(plan, emptyList(), emptyList(), today).single()
        assertEquals("missed:2026-10-20:6x1000 @ 3:45", missed.key)
        assertEquals("« 6x1000 @ 3:45 », prévue aujourd'hui, n'apparaît pas dans COROS.", MissedSession.describe(missed, today))
        assertTrue(MissedSession.draft(listOf(missed), today).startsWith("Je n'ai pas fait ma séance clé :\n- aujourd'hui (mardi 20 oct.) : « 6x1000 @ 3:45 »\n"))
        // Un vélo ne remplace pas la course prévue ; un footing la veille non plus.
        assertEquals(1, MissedSession.find(plan, listOf(run("2026-10-20", "Vélo", sport = "Road Bike"), run("2026-10-19", "EF 40'", 2400)), emptyList(), today).size)
    }

    @Test
    fun `faite, faite la veille ou jour de course`() {
        assertTrue(MissedSession.find(plan, listOf(run("2026-10-20", "Course à pied")), emptyList(), today).isEmpty())
        assertTrue(MissedSession.find(plan, listOf(run("2026-10-19", "VMA 6x1000")), emptyList(), today).isEmpty())
        val race = RaceEntity(id = 1, name = "10 km", date = "2026-10-20", priority = "B")
        assertTrue(MissedSession.find(plan, emptyList(), listOf(race), today).isEmpty())
        assertEquals(1, MissedSession.find(plan, emptyList(), listOf(race.copy(dismissed = true)), today).size)
        // Pas de séance clé ce jour-là.
        assertTrue(MissedSession.find(plan, emptyList(), emptyList(), today.plusDays(1)).isEmpty())
    }
}
