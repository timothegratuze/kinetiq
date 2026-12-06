package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class AgendaRulesTest {
    private val from = LocalDate.of(2026, 10, 15)
    private fun at(day: Int, month: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, month, day, h, m)
    private fun event(title: String, start: LocalDateTime, end: LocalDateTime, allDay: Boolean = false, busy: Boolean = true, calendar: String = "Perso") =
        AgendaEvent(title.hashCode().toLong(), title, calendar, start, end, allDay, busy)

    private val events = listOf(
        // Vacances sur 3 jours (journées entières, fin exclusive le 3/11 à minuit).
        event("Vacances France", at(31, 10, 0), at(3, 11, 0), allDay = true, busy = false),
        event("Train Barcelone → Paris", at(31, 10, 7), at(31, 10, 14)),
        event("Entraînement club", at(20, 10, 19), at(20, 10, 21)),
        event("Anniversaire de Léa", at(22, 10, 0), at(23, 10, 0), allDay = true, calendar = "Anniversaires"),
        event("Réunion", at(21, 10, 8), at(21, 10, 13)),
        event("Atelier client", at(21, 10, 13), at(21, 10, 18)),
    )

    @Test
    fun `indisponibilites reperees, faux positifs evites`() {
        val u = AgendaRules.unavailability(events, from).associateBy { it.date }
        assertEquals(setOf(LocalDate.of(2026, 10, 21), LocalDate.of(2026, 10, 31), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2)), u.keys)
        assertTrue(u[LocalDate.of(2026, 10, 31)]!!.reasons.any { it.startsWith("Train Barcelone") })
        assertTrue(u[LocalDate.of(2026, 10, 21)]!!.reasons.single().startsWith("journée chargée (10 h"))
        // « Entraînement » ne déclenche pas « train », l'anniversaire d'un contact est ignoré.
        assertTrue(LocalDate.of(2026, 10, 20) !in u && LocalDate.of(2026, 10, 22) !in u)
    }

    @Test
    fun `conflits avec les seances prevues et message prerempli`() {
        val plan = listOf(
            PlanRow("Vélo facile 1:30", "sam. 31 oct.", "", isoDate = "2026-10-31"),
            PlanRow("SL 18 km", "dim. 1 nov.", "", isoDate = "2026-11-01"),
            PlanRow("EF 40'", "mer. 4 nov.", "", isoDate = "2026-11-04"),
        )
        val conflicts = AgendaRules.conflicts(AgendaRules.unavailability(events, from), plan)
        assertEquals(listOf(LocalDate.of(2026, 10, 31), LocalDate.of(2026, 11, 1)), conflicts.map { it.date })
        val draft = AgendaRules.draft(conflicts)
        assertTrue(draft, draft.contains("prévu : Vélo facile 1:30") && draft.endsWith("en préservant l'essentiel."))
    }
}
