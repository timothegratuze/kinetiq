package com.timot.coroscoach.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LegSwitchTest {
    private val thursday = LocalDate.of(2026, 12, 3)

    private fun row(date: LocalDate, title: String, id: Int, time: String = "50:00") =
        PlanRow(title, null, "Estimated Time: $time", isoDate = date.toString(), idInPlan = id)

    private fun state(zone: MuscleFreshness.Zone, freeFrom: LocalDate?) = MuscleFreshness.ZoneState(zone, freeFrom, freeFrom?.let { "Squat : 5 séries, lourd (mer.)" })

    /** Quadriceps chargés jusqu'au jeudi inclus (squat lourd mercredi). */
    private val loaded = MuscleFreshness.Zone.entries.map { state(it, if (it == MuscleFreshness.Zone.QUADS) thursday.plusDays(1) else null) }
    private val fresh = MuscleFreshness.Zone.entries.map { state(it, null) }

    private val vma = row(thursday, "VMA 6 x 1000", 412)
    private fun args(date: LocalDate, name: String) = Json.parseToJsonElement(
        """{"date":"${date.toString().replace("-", "")}","course":{"courseName":"$name","courseDescription":"d","sportType":1,"sections":[{"sectionType":2,"targetType":2,"targetValue":3000}]}}""",
    ).jsonObject

    private fun session(r: PlanRow) = SwapPlanner.Session(r, "createScheduledWorkout", args(LocalDate.parse(r.isoDate), r.title))

    @Test
    fun `conflit - seance cle sur jambes chargees, sortie longue en endurance exclue`() {
        val c = LegSwitch.conflict(listOf(vma), thursday, loaded, emptyList())!!
        assertEquals(vma, c.row)
        assertEquals("legs:2026-12-03:VMA 6 x 1000", c.key)
        assertEquals(listOf(MuscleFreshness.Zone.QUADS), c.loaded.map { it.zone })
        assertNull(LegSwitch.conflict(listOf(vma), thursday, fresh, emptyList()))
        assertNull(LegSwitch.conflict(listOf(row(thursday, "Sortie longue", 1, "1:45:00")), thursday, loaded, emptyList()))
        assertNull(LegSwitch.conflict(listOf(row(thursday, "EF 1h40", 1, "1:40:00")), thursday, loaded, emptyList()))
        assertNull(LegSwitch.conflict(listOf(row(thursday, "EF 45'", 1)), thursday, loaded, emptyList()))
        // Sortie longue avec de l'allure : concernée.
        assertTrue(LegSwitch.conflict(listOf(row(thursday, "SL 1h40 dont 3 x 15' allure semi", 1, "1:40:00")), thursday, loaded, emptyList()) != null)
        // Muscu jambes prévue la veille : chargées par projection.
        val planned = PlanRules.plannedLegLoads(listOf(row(thursday.minusDays(1), "Muscu jambes", 2)))
        assertTrue(LegSwitch.conflict(listOf(vma), thursday, fresh, planned) != null)
    }

    @Test
    fun `candidats - jour libre d'abord, puis echange avec un footing connu, dans les 3 jours`() {
        val footing = row(thursday.plusDays(1), "Footing 40'", 413, "40:00")
        val plan = listOf(vma, footing, row(thursday.plusDays(2), "Sortie longue", 414, "1:30:00"))
        val known = mapOf(vma to session(vma), footing to session(footing))
        val c = LegSwitch.conflict(plan, thursday, loaded, emptyList())!!
        val candidates = LegSwitch.candidates(c, plan, known, loaded, emptyList())
        assertEquals(listOf(LegSwitch.Kind.MOVE to thursday.plusDays(3), LegSwitch.Kind.SWAP to thursday.plusDays(1)), candidates.map { it.kind to it.target })
        val move = candidates.first().writes.single()
        assertEquals("20261206", move.args["date"]!!.jsonPrimitive.content)
        assertEquals("412", move.replaces)
        assertFalse("idInPlan" in move.args)
        val swap = candidates.last()
        assertEquals(footing, swap.partner)
        assertEquals(mapOf("412" to thursday.plusDays(1), "413" to thursday), swap.writes.associate { it.replaces to it.target })
        // Contenu inconnu (séance créée dans l'app COROS) : aucun déplacement.
        assertTrue(LegSwitch.candidates(c, plan, emptyMap(), loaded, emptyList()).isEmpty())
        // Jambes encore chargées le vendredi : il est écarté.
        val longer = MuscleFreshness.Zone.entries.map { state(it, if (it == MuscleFreshness.Zone.QUADS) thursday.plusDays(2) else null) }
        assertEquals(listOf(thursday.plusDays(3)), LegSwitch.candidates(c, plan, known, longer, emptyList()).map { it.target })
    }

    @Test
    fun `footing de remplacement - meme duree, zone facile, jamais une seance cle`() {
        val c = LegSwitch.conflict(listOf(vma), thursday, loaded, emptyList())!!
        val easy = LegSwitch.easyRun(c, null, thresholdSec = 250)!!
        assertEquals("Footing 50 min", easy.title)
        assertEquals("412", easy.replaces)
        assertEquals(thursday, easy.target)
        val course = easy.args["course"]!!.jsonObject
        val section = course["sections"]!!.jsonArray.single().jsonObject
        assertEquals(3000, section["targetValue"]!!.jsonPrimitive.int)
        // Seuil 250 s/km : zone facile de 122 % (305) à 129 % (323).
        assertEquals(305, section["intensityValueStart"]!!.jsonPrimitive.int)
        assertEquals(323, section["intensityValueEnd"]!!.jsonPrimitive.int)
        assertFalse(KeySession.matches(easy.title, null, runOrBike = true))
        val parsed = PlanRules.parse(easy.tool, easy.args, null)!!
        assertEquals(PlanRules.Sport.RUN, parsed.sport)
        assertFalse(parsed.key)
        assertFalse(parsed.intense)
        assertEquals(3000, parsed.seconds)
        // Sans seuil : pas d'allure cible ; durée lue dans la séance écrite par l'app si COROS n'en donne pas.
        val noPace = LegSwitch.easyRun(c, null, null)!!.args["course"]!!.jsonObject["sections"]!!.jsonArray.single().jsonObject
        assertFalse("intensityType" in noPace)
        val bare = vma.copy(details = "")
        val c2 = c.copy(row = bare)
        assertEquals(3000, LegSwitch.easyRun(c2, session(bare), null)!!.args["course"]!!.jsonObject["sections"]!!.jsonArray.single().jsonObject["targetValue"]!!.jsonPrimitive.int)
        assertNull(LegSwitch.easyRun(c2, null, 250))
    }

    @Test
    fun `pre-activation vide, rien dans la description`() {
        assertNull(TendonPrep.text())
        val c = LegSwitch.conflict(listOf(vma), thursday, loaded, emptyList())!!
        val description = LegSwitch.easyRun(c, null, 250)!!.args["course"]!!.jsonObject["courseDescription"]!!.jsonPrimitive.content
        assertEquals(1, description.lines().size)
    }
}
