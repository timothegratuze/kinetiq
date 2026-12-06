package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.PaceDrift.Direction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaceDriftTest {
    private val day = LocalDate.of(2026, 10, 20)

    private fun lap(m: Double, s: Double) = LapAnalysis.Lap(m, s, s / (m / 1000), null, null, null, null, null, null, null)

    /** Échauffement, 5 x 1000 m à [workPace] s/km, récupérations de 200 m. */
    private fun laps(workPace: Double) = List(2) { lap(1000.0, 330.0) } + List(5) { lap(1000.0, workPace) } + List(4) { lap(200.0, 80.0) }

    @Test
    fun `allure prevue lue dans le nom, sinon dans les fractions de la seance ecrite`() {
        assertEquals(258 to 262, PaceDrift.range("4 x 1000 m @ 4:18-4:22 (récup 1:30)", null))
        val args = Json.parseToJsonElement(
            """{"course":{"sections":[{"sectionType":1,"targetType":2,"targetValue":900,"intensityType":2,"intensityValueStart":320,"intensityValueEnd":330},
            {"intervalGroup":true,"repeats":5,"sets":[{"sectionType":2,"targetType":1,"targetValue":1000,"intensityType":2,"intensityValueStart":245,"intensityValueEnd":250},
            {"sectionType":3,"targetType":2,"targetValue":90}]},
            {"intervalGroup":true,"repeats":4,"sets":[{"sectionType":2,"targetType":2,"targetValue":20,"intensityType":2,"intensityValueStart":200,"intensityValueEnd":200}]}]}}""",
        ).jsonObject
        assertEquals(245 to 250, PaceDrift.range("Mardi", args))
        assertNull(PaceDrift.range("EF 40'", null))
    }

    @Test
    fun `blocs continus et tours au km reperes, sortie progressive ignoree`() {
        // 2 x 20 min en étapes de la montre : échauffement, bloc, récup, bloc, retour au calme.
        val steps = listOf(lap(2730.0, 900.0), lap(4580.0, 1200.0), lap(450.0, 180.0), lap(4580.0, 1200.0), lap(1820.0, 600.0))
        assertEquals(2, PaceDrift.work(steps).size)
        assertEquals(Direction.ON_TARGET, PaceDrift.check(day, "Seuil 2 x 20' @ 4:20-4:28", 260 to 268, steps)!!.direction)
        // Même séance en tours au km.
        val km = List(3) { lap(1000.0, 330.0) } + List(9) { lap(1000.0, 262.0) } + lap(1000.0, 400.0) + List(2) { lap(1000.0, 330.0) }
        assertEquals(9, PaceDrift.work(km).size)
        // Sortie progressive : aucun écart net, pas de bloc de travail.
        assertEquals(emptyList<LapAnalysis.Lap>(), PaceDrift.work((0 until 10).map { lap(1000.0, 330.0 - it * 3) }))
        assertEquals(260 to 268, PaceDrift.range("Tempo 4:20-4:28/km", null))
    }

    @Test
    fun `fractions face a la cible a 2 pourcent`() {
        assertEquals(Direction.FASTER, PaceDrift.check(day, "VMA", 258 to 262, laps(245.0))!!.direction)
        assertEquals(245, PaceDrift.check(day, "VMA", 258 to 262, laps(245.0))!!.actualSec)
        assertEquals(Direction.ON_TARGET, PaceDrift.check(day, "VMA", 258 to 262, laps(264.0))!!.direction)
        assertEquals(Direction.SLOWER, PaceDrift.check(day, "VMA", 258 to 262, laps(270.0))!!.direction)
        // Footing continu : pas de fractions repérées.
        assertNull(PaceDrift.check(day, "EF", 300 to 320, List(8) { lap(1000.0, 330.0) }))
    }

    @Test
    fun `trois seances de suite dans le meme sens - recalage de 3 s par km, borne a 6`() {
        fun c(d: Int, dir: Direction) = PaceDrift.Check(day.plusDays(d.toLong()), "S$d", 258, 262, 250, dir)
        val faster = listOf(c(0, Direction.FASTER), c(3, Direction.FASTER), c(6, Direction.FASTER))
        val p = PaceDrift.propose(faster, 0, null, null)!!
        assertEquals(-3, p.offsetSec)
        assertEquals("2026-10-20,2026-10-23,2026-10-26", p.signature)
        assertEquals(-6, PaceDrift.propose(faster, -3, null, null)!!.offsetSec)
        assertNull(PaceDrift.propose(faster, -6, null, null))
        assertNull(PaceDrift.propose(faster.dropLast(1) + c(6, Direction.ON_TARGET), 0, null, null))
        assertNull(PaceDrift.propose(faster, 0, null, p.signature))
        // Seules les séances après le dernier recalage comptent.
        assertNull(PaceDrift.propose(faster, -3, day.plusDays(1), null))
        assertEquals(3, PaceDrift.propose(List(3) { c(it, Direction.SLOWER) }, 0, null, null)!!.offsetSec)
    }

    @Test
    fun `recalage applique aux allures de reference, remplace par une reference plus recente`() {
        val coros = PaceCalibration.PaceSet(PaceCalibration.Source.COROS, "seuil COROS", day, 250, 1.06, false, 250)
        val shifted = PaceCalibration.withOffset(coros, -3, day.minusDays(5))
        assertEquals(listOf(247, -3), listOf(shifted.thresholdSec, shifted.offsetSec))
        assertTrue(PaceCalibration.describe(shifted, false).lines().first().endsWith("Recalé de −3 s/km d'après les séances clés (accepté par l'athlète)."))
        val race = coros.copy(source = PaceCalibration.Source.RACE, date = day)
        assertEquals(250, PaceCalibration.withOffset(race, -3, day.minusDays(5)).thresholdSec)
        assertEquals(247, PaceCalibration.withOffset(race, -3, day.plusDays(1)).thresholdSec)
    }
}
