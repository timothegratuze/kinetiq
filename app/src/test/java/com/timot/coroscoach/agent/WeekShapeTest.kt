package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WeekShapeTest {

    @Test
    fun `semaine type par defaut - 4 courses, 2 natations, 2 muscu, 1 velo`() {
        val shape = WeekShape.from(Settings())
        assertEquals(4, shape.run)
        assertEquals(2, shape.swim)
        assertEquals(2, StrengthTarget.base(shape.strength))
        assertEquals(1, shape.bike)
        assertEquals("Course 4 · natation 2 · muscu 2 (priorité course, défaut de l'app) · vélo 1, par semaine.", shape.describe())
    }

    @Test
    fun `reglage a la main, bornes respectees`() {
        val shape = WeekShape.from(Settings(runSessions = 9, swimSessions = -1, bikeSessions = 3, strengthSessions = 4, strengthPriority = "STRENGTH"))
        assertEquals(7, shape.run)
        assertEquals(0, shape.swim)
        assertEquals(3, shape.bike)
        assertTrue(shape.describe(), shape.describe().contains("muscu 4 (priorité force, réglage de l'athlète)"))
        assertEquals("Pas de vélo cette semaine (réglage de l'athlète).", WeekShape(bike = 0).bikeLine())
        assertEquals("Vélo d'endurance : 1 sortie cette semaine, en complément de la course (réglage de l'athlète).", WeekShape(bike = 1).bikeLine())
        // Semaine de récup : une sortie facile et courte, quel que soit le réglage ; 0 reste 0.
        assertEquals("Vélo : 1 sortie facile cette semaine, 1 h 30 au plus (semaine de récup).", WeekShape(bike = 3).bikeLine(recovery = true))
        assertEquals("Pas de vélo cette semaine (réglage de l'athlète).", WeekShape(bike = 0).bikeLine(recovery = true))
    }

    @Test
    fun `natation de la semaine type - planifiee meme sans natation recente, 0 = rien`() {
        val monday = LocalDate.of(2026, 11, 30)
        val two = SwimLadder.briefLine(emptyList(), monday, perWeek = 2)!!
        assertTrue(two, two.contains("2 séances cette semaine avec le modèle « Natation S1 »"))
        val one = SwimLadder.briefLine(emptyList(), monday, perWeek = 1)!!
        assertTrue(one, one.contains("1 séance cette semaine"))
        assertNull(SwimLadder.briefLine(emptyList(), monday, perWeek = 0))
        // Sans réglage : comportement d'avant (rien sans natation récente).
        assertNull(SwimLadder.briefLine(emptyList(), monday))
    }

    @Test
    fun `contexte du coach - section semaine type`() {
        val context = Prompts.context(
            now = java.time.ZonedDateTime.of(2026, 12, 1, 9, 0, 0, 0, java.time.ZoneId.of("Europe/Paris")),
            profile = null, memories = emptyList(), weeklies = emptyList(), wellness = emptyList(), debriefs = emptyList(), races = emptyList(),
            weather = null, snapshot = null, corosAvailable = false, weekShape = WeekShape().describe(),
        )
        assertTrue(context, context.contains("## Semaine type (réglée par l'athlète dans l'app : Réglages › Semaine type)\nCourse 4 · natation 2"))
    }
}
