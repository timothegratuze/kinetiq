package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RaceDetectorTest {
    private val schedule = """
        Training Schedule
        ========================

        2026-10-17
        20' très facile + 3 lignes droites (veille de course)
        idInPlan: 87

        2026-10-18
        CROS DE VAISE 10 km — course B : pacing imposé
        Distance: 9.87 km

        2026-10-24
        Cursa i Caminada Louis Pradel — accompagnement lent
        Distance: 11.10 km

        2026-10-25
        SL 16 km dont 2 x 3 km @ 4:35-4:40

        2026-12-06
        Marathon de Valencia
    """.trimIndent()

    @Test
    fun `repere les courses du calendrier et ignore les seances`() {
        val races = RaceDetector.detect(ScheduleParser.parse(schedule))
        assertEquals(listOf("2026-10-18", "2026-10-24", "2026-12-06"), races.map { it.date })
        val vaise = races[0]
        assertEquals("B", vaise.priority)
        assertEquals(10.0, vaise.distanceKm!!, 0.01)
        assertEquals(42.2, races[2].distanceKm!!, 0.01)
    }

    @Test
    fun `mots proches qui ne sont pas des courses`() {
        assertFalse(RaceDetector.isRace("Parcours vallonné en EF"))
        assertFalse(RaceDetector.isRace("SL 16 km dont 2 x 3 km @ 4:35-4:40"))
        assertFalse(RaceDetector.isRace("20' très facile + 3 lignes droites (veille de course)"))
        assertTrue(RaceDetector.isRace("Semi-marathon de Lyon"))
    }

    @Test
    fun `seance d'entrainement qui cite une distance de course - pas une course, sauf priorite ecrite`() {
        assertFalse(RaceDetector.isRace("Footing récup 40' (post-10k)"))
        assertFalse(RaceDetector.isRace("SL 18 km prépa semi"))
        assertFalse(RaceDetector.isRace("6 x 800 m allure 5k"))
        assertFalse(RaceDetector.isRace("Seuil 3 x 10 min (marathon)"))
        // Mots proches d'un début de séance : toujours des courses.
        assertTrue(RaceDetector.isRace("Course du Seuil 10 km"))
        assertTrue(RaceDetector.isRace("Côtes du Rhône semi-marathon"))
        assertTrue(RaceDetector.isRace("Sortie longue 1h + Course C 5 km tempo"))
        assertTrue(RaceDetector.isRace("5k de Vaise"))
    }

    @Test
    fun `description pour le coach`() {
        val race = RaceEntity(id = 3, name = "Vaise 10 km", date = "2026-10-18", distanceKm = 10.0, priority = "B", goal = "39:30")
        val text = RaceDetector.describe(race, LocalDate.of(2026, 10, 14))
        assertTrue(text.startsWith("[course #3] Vaise 10 km · 2026-10-18 (J-4)"))
        assertTrue(text.contains("objectif : 39:30"))
    }
}
