package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Ultra en boucles : objectif en boucles, plan par boucle, type de course à part, repères donnés au coach. */
class BackyardTest {
    private fun race(name: String = "Backyard de Barcelone", km: Double? = 100.0, sport: String = Backyard.SPORT) =
        RaceEntity(id = 1, name = name, date = "2027-05-08", distanceKm = km, sport = sport, priority = RacePriority.A)

    @Test
    fun `objectif en boucles porte par la distance`() {
        assertEquals(15, Backyard.loops(100.0))
        assertEquals(24, Backyard.loops(160.9))
        assertEquals(100.59, Backyard.km(15), 0.01)
        assertEquals("15 boucles (100,6 km)", Backyard.label(Backyard.plan(race())!!))
        assertNull(Backyard.plan(race(km = null)))
        assertNull(Backyard.plan(race(name = "100 km de Millau", sport = "run")))
        // Reconnu au nom, comme dans le calendrier COROS.
        assertTrue(Backyard.isBackyard("", "Backyard Ultra Barcelona"))
        assertEquals(15, Backyard.plan(race(name = "Backyard Ultra", sport = "run"))!!.loops)
    }

    @Test
    fun `ni route ni trail - pas de temps vise ni d'allure continue`() {
        val r = race(name = "Backyard Ultra Barcelona")
        assertFalse(GoalSuggestion.isRoadRun(r))
        assertFalse(RaceHistory.isTrail(r))
        assertEquals(RaceHistory.Kind.OTHER, RaceHistory.kind(r))
        assertEquals("Backyard 15 boucles (100,6 km)", RaceHistory.distanceLabel(r))
        assertFalse(GoalSuggestion.needsGoal(r, LocalDate.of(2026, 11, 18)))
        assertNull(RacePacing.plan(r))
        // Heures et boucles : acceptées pour un backyard seulement (sur une course classique, « 15 h » deviendrait un temps visé).
        assertTrue(GoalSuggestion.isValidGoal("15 boucles", backyard = true))
        assertTrue(GoalSuggestion.isValidGoal("15 h", backyard = true))
        assertTrue(GoalSuggestion.isValidGoal("3 h 30 au plus", backyard = true))
        assertFalse(GoalSuggestion.isValidGoal("100 h", backyard = true))
        assertFalse(GoalSuggestion.isValidGoal("15 trucs", backyard = true))
        assertFalse(GoalSuggestion.isValidGoal("15 boucles"))
        assertFalse(GoalSuggestion.isValidGoal("15 h"))
    }

    @Test
    fun `plan par boucle`() {
        val text = Backyard.describe(Backyard.Plan(15))
        assertTrue(text, text.contains("Format : boucle de 6,706 km, un départ toutes les heures"))
        assertTrue(text, text.contains("Objectif : 15 boucles (100,6 km) en 15 h."))
        assertTrue(text, text.contains("finir sous 60 min (8:57/km). Repère : 50 à 55 min (7:27 à 8:12/km), pas plus vite, soit 5 à 10 min de pause"))
        assertTrue(text, text.contains("Passages : boucle 5 = 33,5 km à 5 h · boucle 10 = 67,1 km à 10 h · boucle 15 = 100,6 km à 15 h."))
        assertEquals(listOf(1, 2, 3, 4), Backyard.marks(4))
        assertEquals(listOf(5, 10, 15, 20, 24), Backyard.marks(24))
    }

    @Test
    fun `reperes donnes au coach`() {
        val text = Backyard.guidance(race())
        assertTrue(text, text.contains("Objectif : 15 boucles (100,6 km) en 15 h."))
        assertTrue(text, text.contains("au plus une séance de qualité par semaine (seuil ou fractionné long)"))
        assertTrue(text, text.contains("simulations de 3 à 6 boucles de 6,7 km en repartant à l'heure pile"))
        assertTrue(text, text.contains("nomme-les « Simulation backyard N boucles »"))
        assertTrue(text, text.contains("Ravitaillement par boucle : 30 à 50 g de glucides dans 150 à 400 kcal"))
        // Ravitaillement d'un ultra : repères de l'ISSN, pas ceux d'une sortie longue.
        val ultra = Hydration.estimate(15.0, 20.0, ultra = true)
        assertEquals(30..50, ultra.carbsGh)
        assertTrue(ultra.drinkLh in 0.45..0.75)
        // 0,75 L/h de sudation × 75 % bus = 0,5625 L/h, à 575 mg de sodium par litre.
        assertEquals(323, ultra.sodiumMgH)
        assertEquals(60..90, Hydration.estimate(15.0, 20.0).carbsGh)
        assertTrue(Backyard.guidance(race(km = null)).contains("Objectif en boucles non renseigné"))
        // Dans le contexte seulement quand une telle course est à venir.
        val context = Prompts.context(
            now = java.time.ZonedDateTime.of(2026, 11, 18, 9, 0, 0, 0, java.time.ZoneId.of("Europe/Madrid")),
            profile = null, memories = emptyList(), weeklies = emptyList(), wellness = emptyList(), debriefs = emptyList(), races = emptyList(),
            weather = null, snapshot = null, corosAvailable = false, raceFormat = text,
        )
        assertTrue(context, context.contains("## Format de la course visée"))
    }

    @Test
    fun `charpente - sorties enchainees comptees comme sortie longue`() {
        val week = FrameWeekEntity(frameId = 1, weekStart = "2026-11-02", phase = "SPECIFIC", targetKm = 50.0, longRunMaxMin = 200, keys = "THRESHOLD,LONG_DOUBLE", why = "")
        assertEquals(listOf(RaceModels.Slot.THRESHOLD, RaceModels.Slot.LONG_DOUBLE), FrameText.effectiveSlots(week))
        val line = FrameText.line(week)
        assertTrue(line, line.contains("sortie longue ≤ ") && line.endsWith("seuil, sorties longues enchaînées samedi et dimanche"))
    }
}
