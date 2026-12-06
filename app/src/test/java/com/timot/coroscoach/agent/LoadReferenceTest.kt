package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LoadReferenceTest {
    /** Mercredi : la semaine en cours commence le lundi 23/11. */
    private val today = LocalDate.of(2026, 11, 25)
    private val monday = PlanRules.monday(today)

    /** Volume par « il y a N semaines » (1 = la dernière semaine complète). */
    private fun weeks(vararg agoKm: Pair<Int, Double>): Map<LocalDate, Double> = agoKm.associate { (ago, km) -> monday.minusWeeks(ago.toLong()) to km }

    @Test
    fun `meilleure moyenne de 4 semaines consecutives`() {
        val ref = LoadReference.compute(weeks(1 to 30.0, 2 to 30.0, 3 to 30.0, 4 to 30.0, 20 to 55.0, 21 to 50.0, 22 to 50.0, 23 to 55.0), today)!!
        assertEquals(52.5, ref.km, 0.001)
        assertEquals(monday.minusWeeks(23), ref.from)
        assertEquals(monday.minusWeeks(20), ref.until)
    }

    @Test
    fun `semaine en cours et semaines trop anciennes ignorees`() {
        assertNull(LoadReference.compute(weeks(0 to 80.0, -1 to 80.0), today))
        assertNull(LoadReference.compute(weeks(27 to 60.0, 28 to 60.0, 29 to 60.0, 30 to 60.0), today))
        // Il y a 26 semaines : la plus ancienne comptée.
        assertEquals(60.0, LoadReference.compute(weeks(23 to 60.0, 24 to 60.0, 25 to 60.0, 26 to 60.0), today)!!.km, 0.001)
    }

    @Test
    fun `sous 15 km par semaine pas de reference, une semaine manquante vaut zero`() {
        assertNull(LoadReference.compute(weeks(1 to 14.0, 2 to 14.0, 3 to 14.0, 4 to 14.0), today))
        assertEquals(30.0, LoadReference.compute(weeks(2 to 40.0, 3 to 40.0, 4 to 40.0), today)!!.km, 0.001)
    }

    @Test
    fun `km par lundi`() {
        val weekly = LoadReference.weekly(listOf("2026-11-02" to 10.0, "2026-11-08" to 5.0, "2026-11-09" to 7.0))
        assertEquals(mapOf(LocalDate.of(2026, 11, 2) to 15.0, LocalDate.of(2026, 11, 9) to 7.0), weekly)
    }

    // --- Charpente : reconstruction vers le volume de référence ---

    private val planToday = LocalDate.of(2026, 10, 26)

    private fun inputs(referenceKm: Double?) = FramePlanner.Inputs(
        today = planToday,
        race = RaceEntity(id = 1, name = "Cursa", date = "2027-01-17", distanceKm = 10.0, priority = RacePriority.A),
        baseKm = 30.0,
        longestKm = 14.0,
        easyPaceSec = 330.0,
        runDays = 4,
        referenceKm = referenceKm,
    )

    @Test
    fun `reconstruction - le pic remonte vers la reference, a 15 pour cent au plus`() {
        val without = FramePlanner.build(inputs(null))
        val rebuilt = FramePlanner.build(inputs(45.0))
        // Départ 30 km, pic du modèle 10 km : 39 km. Référence 45 km : le pic peut monter jusque-là.
        assertTrue("${rebuilt.peakKm} contre ${without.peakKm}", rebuilt.peakKm > without.peakKm)
        assertTrue(rebuilt.peakKm <= 45.0 + 0.5)
        assertEquals(1, rebuilt.notes.size)
        assertTrue(rebuilt.notes.single(), rebuilt.notes.single().startsWith("Volume de référence 45 km par semaine"))
        assertTrue(rebuilt.weeks.first().why, rebuilt.weeks.first().why.contains("reconstruction"))
        // Jamais plus de 15 % sur la moyenne des 3 semaines de charge précédentes (semaine allégée hors moyenne) : le
        // correcteur en laisse passer 20 %.
        val history = mutableListOf(30.0, 30.0, 30.0)
        rebuilt.weeks.forEach { w ->
            assertTrue("${w.start} : ${w.targetKm} km", w.targetKm <= history.takeLast(3).average() * FramePlanner.REBUILD_RISE + 0.5)
            if (!w.deload) history += w.targetKm
        }
        // La semaine allégée reste allégée.
        assertEquals(listOf(3, 7), rebuilt.weeks.indices.filter { rebuilt.weeks[it].deload })
    }

    @Test
    fun `reconstruction - jamais au-dela du double du depart`() {
        val huge = FramePlanner.build(inputs(100.0))
        assertTrue(huge.peakKm <= 30.0 * LoadReference.REBUILD_LIMIT + 0.5)
        assertTrue(huge.notes.single(), huge.notes.single().contains("le pic remonte vers 60 km"))
    }

    @Test
    fun `reference sous le pic du modele - charpente inchangee, aucune note`() {
        val without = FramePlanner.build(inputs(null))
        val low = FramePlanner.build(inputs(35.0))
        assertEquals(without.weeks.map { it.targetKm to it.why }, low.weeks.map { it.targetKm to it.why })
        assertEquals(emptyList<String>(), low.notes)
    }
}
