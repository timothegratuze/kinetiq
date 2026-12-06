package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RacePacingTest {
    private fun race(goal: String, km: Double = 10.0, name: String = "Cursa Sant Martí") =
        RaceEntity(name = name, date = "2026-11-15", distanceKm = km, priority = "A", goal = goal)

    @Test
    fun `fourchette de temps vise, allure, passages et ecart de la montre`() {
        assertEquals(2580 to 2610, RacePacing.goal("43:00 - 43:30", 10.0))
        assertEquals(2580 to 2610, RacePacing.goal("43:30-43:00", 10.0))
        assertEquals(2400 to 2400, RacePacing.goal("sub 40", 10.0))
        val text = RacePacing.describe(RacePacing.plan(race("43:00 - 43:30"))!!)
        assertTrue(text, text.startsWith("Allure visée : 4:18 à 4:21/km (43:00-43:30 sur 10 km)."))
        assertTrue(text, "Passages : 1 km 4:18-4:21 · 2 km 8:36-8:42 · " in text)
        assertTrue(text, "5 km 21:30-21:45" in text && "10 km 43:00-43:30." in text)
        assertTrue(text, "vise 4:15 à 4:18/km à l'allure affichée" in text)
        assertFalse(text, "Météo" in text)
    }

    @Test
    fun `semi au temps unique, passages tous les 5 km`() {
        val plan = RacePacing.plan(race("1:32:00", km = 21.1, name = "Semi de Barcelone"))!!
        assertEquals(21.0975, plan.distanceKm, 1e-9)
        assertEquals(listOf(5.0, 10.0, 15.0, 20.0, 21.0975), RacePacing.marks(plan.distanceKm))
        val text = RacePacing.describe(plan)
        assertTrue(text, text.startsWith("Allure visée : 4:22/km (1:32:00 sur 21,1 km)."))
        assertTrue(text, "21,1 km 1:32:00." in text)
    }

    @Test
    fun `pas de plan sans temps vise, en trail ou en accompagnement`() {
        assertNull(RacePacing.plan(race("")))
        assertNull(RacePacing.plan(race("finir")))
        assertNull(RacePacing.plan(race("50:00", name = "Trail des Collines 10 km")))
        assertNull(RacePacing.plan(race("50:00 accompagnement")))
        assertNull(RacePacing.plan(race("43:00", km = 0.0)))
    }

    @Test
    fun `meteo au depart`() {
        val calm = RacePacing.weather(RacePacing.Weather(9, 14.0, 13.0, 10.0, 15.0, 10))
        assertEquals("Météo prévue vers 9 h : 14 °C, vent 10 km/h, pluie 10 % ; pas d'ajustement d'allure (l'heure de départ réelle peut changer la donne).", calm)
        val rough = RacePacing.weather(RacePacing.Weather(9, 27.0, 29.0, 30.0, 45.0, 70))
        assertTrue(rough, "rafales 45" in rough && "chaleur" in rough && "vent :" in rough && "pluie :" in rough)
        assertTrue(RacePacing.weather(RacePacing.Weather(9, 21.0, 22.0, 5.0, null, null)).contains("un peu chaud"))
        // Humidité prévue : correction de la table de Hadley appliquée à l'allure visée.
        val plan = RacePacing.plan(race("43:00"))!!
        val humid = RacePacing.weather(RacePacing.Weather(9, 22.0, 22.0, 5.0, null, null, humidity = 70), plan)
        assertTrue(humid, "environ 2,5 % pour le même effort (point de rosée 16 °C ; table de Hadley), soit 4:24/km" in humid && "un peu chaud" !in humid)
        assertTrue(RacePacing.weather(RacePacing.Weather(15, 38.0, 45.0, 5.0, null, null, humidity = 60), plan).contains("trop chaud pour viser un temps"))
        assertTrue(RacePacing.describe(plan, RacePacing.Weather(9, 22.0, 22.0, 5.0, null, null, humidity = 70)).contains("soit 4:24/km"))
    }

    @Test
    fun `fourchette acceptee comme objectif`() {
        assertTrue(GoalSuggestion.isValidGoal("43:00-43:30"))
        assertTrue(GoalSuggestion.isValidGoal("43:00 – 43:30 si beau temps"))
        assertFalse(GoalSuggestion.isValidGoal("43-44"))
    }
}
