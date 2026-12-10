package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TaperTest {
    private val cursa = RaceEntity(id = 1, name = "Cursa", date = "2026-11-15", distanceKm = 10.0, priority = "A", goal = "43:00")

    private fun run(date: LocalDate, title: String = "EF", seconds: Int = 3600) =
        ActivityLogEntity("run-$date", date.toString(), "Outdoor Run", title, seconds, 10.0)

    /** Quatre sorties d'une heure par semaine, du [from] au [to] inclus. */
    private fun usual(from: LocalDate, to: LocalDate) =
        generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.filter { (it.toEpochDay() - from.toEpochDay()) % 7 in setOf(0L, 2L, 4L, 6L) }.map { run(it) }.toList()

    private fun row(date: String, title: String, time: String, load: Int? = null) =
        PlanRow(title, null, listOfNotNull("Estimated Time: $time", load?.let { "Load: $it TL" }).joinToString(" · "), isoDate = date)

    @Test
    fun `affutage prevu dans le repere`() {
        val today = LocalDate.of(2026, 11, 3)
        val activities = usual(LocalDate.of(2026, 10, 4), LocalDate.of(2026, 10, 31)) + run(LocalDate.of(2026, 11, 1), seconds = 3000)
        val plan = listOf(
            row("2026-11-04", "6x1000 @ 3:45", "55:00"),
            row("2026-11-06", "EF 40'", "40:00"),
            row("2026-11-08", "SL 1h", "1:00:00"),
            row("2026-11-11", "4x1000 @ 3:45", "45:00"),
            row("2026-11-13", "EF 30'", "30:00"),
            row("2026-11-15", "CURSA 10 km — course A", "43:00"),
        )
        assertEquals(cursa, Taper.target(listOf(cursa), today))
        val a = Taper.assess(cursa, plan, activities, emptyList(), emptyList(), today)!!
        assertEquals(42, a.cutPct)
        assertEquals(3, a.keySessions)
        assertFalse(a.offTrack)
        assertNull(a.ratioRace) // moins de 42 jours d'historique
        assertEquals("+11 %", Taper.change(-11)) // volume en hausse
        assertEquals("volume en hausse au lieu de baisser", Taper.verdict(a.copy(taperWeeklySec = 16000.0)))
        assertEquals(
            "Affûtage pour Cursa (15 nov., dans 12 jours), du 1 nov. au 14 nov. : 2 h 20 de course par semaine contre 4 h avant, soit −42 % " +
                "(repère −23 à −60 % pour un 10 km) : dans le repère. Intensité : 3 séance(s) clé(s), à garder. Sorties : 4,0 → 3,0 par semaine.",
            Taper.describe(a, today),
        )
    }

    @Test
    fun `calendrier pas encore rempli, fourchette a viser`() {
        val today = LocalDate.of(2026, 10, 20)
        val activities = usual(LocalDate.of(2026, 9, 22), LocalDate.of(2026, 10, 19))
        val a = Taper.assess(cursa, listOf(row("2026-10-21", "EF 40'", "40:00")), activities, emptyList(), emptyList(), today)!!
        assertFalse(a.complete)
        assertFalse(a.offTrack)
        assertEquals(
            "Affûtage pour Cursa (15 nov., dans 26 jours), du 1 nov. au 14 nov. : viser environ 1 h 36 à 3 h 05 de course par semaine " +
                "(−23 à −60 % de tes 4 h habituelles, repère pour un 10 km), en gardant l'intensité et le nombre de sorties (Bosquet 2007). " +
                "Calendrier COROS rempli jusqu'au 21 oct. : la suite n'est pas encore prévue.",
            Taper.describe(a, today),
        )
        // Course trop loin, de priorité C ou d'accompagnement : pas d'affûtage.
        assertNull(Taper.target(listOf(cursa), LocalDate.of(2026, 10, 10)))
        assertNull(Taper.target(listOf(cursa.copy(priority = "C")), today))
        assertNull(Taper.target(listOf(cursa.copy(goal = "accompagnement")), today))
    }

    @Test
    fun `trop peu reduit, et charge du jour J`() {
        // Course sans distance connue : repère de Bosquet (−41 à −60 %) sur 14 jours.
        val cursa = cursa.copy(distanceKm = null)
        val today = LocalDate.of(2026, 11, 8)
        val days = generateSequence(LocalDate.of(2026, 9, 13)) { it.plusDays(1) }.takeWhile { it.isBefore(today) }.toList()
        val activities = days.map { run(it) }
        val details = days.map { ActivityDetailEntity("run-$it", it.toString(), corosLoad = 50) }
        val plan = listOf(
            row("2026-11-09", "EF 40'", "40:00", 30),
            row("2026-11-11", "3x1000 @ 3:45", "40:00", 40),
            row("2026-11-13", "EF 20'", "20:00", 15),
        )
        val a = Taper.assess(cursa, plan, activities, details, listOf(DailyMetricEntity("2026-11-08", loadRatio = 1.05)), today)!!
        assertEquals(38, a.cutPct)
        assertTrue(a.offTrack)
        assertEquals(1.0, a.ratioToday!!, 0.001)
        assertEquals(0.28, a.ratioRace!!, 0.01)
        val text = Taper.describe(a, today)
        assertTrue(text, ": moins réduit que le repère." in text && "ratio 7 j / 42 j de 0,28 (aujourd'hui 1,00)" in text)
        assertTrue(Taper.draft(a, today).startsWith("Mon affûtage sort du repère :\nAffûtage pour Cursa"))
        // Le même calcul ne retrouve pas le ratio COROS : pas d'estimation du jour J.
        assertNull(Taper.assess(cursa, plan, activities, details, listOf(DailyMetricEntity("2026-11-08", loadRatio = 1.4)), today)!!.ratioRace)
    }

    @Test
    fun `fenetre et repere selon la distance`() {
        assertEquals(Taper.Rule(7, 30, 60, "5 km"), Taper.rule(cursa.copy(distanceKm = 5.0)))
        assertEquals(Taper.Rule(14, 23, 60, "10 km"), Taper.rule(cursa))
        assertEquals(Taper.Rule(14, 25, 60, "semi"), Taper.rule(cursa.copy(distanceKm = 21.1)))
        assertEquals(Taper.Rule(21, 27, 60, "marathon"), Taper.rule(cursa.copy(distanceKm = 42.2)))
        assertEquals(Taper.Rule(14, 41, 60, null), Taper.rule(cursa.copy(distanceKm = null)))
    }

    @Test
    fun `5 km, une semaine d'affutage jugee comme le modele de la charpente`() {
        val race = RaceEntity(id = 2, name = "Jean Moulin", date = "2026-11-29", distanceKm = 5.0, priority = "A")
        val today = LocalDate.of(2026, 11, 20)
        val activities = usual(LocalDate.of(2026, 10, 20), LocalDate.of(2026, 11, 19))
        val plan = listOf(
            row("2026-11-22", "EF 50'", "50:00"),
            row("2026-11-24", "4x1000 @ 3:55", "45:00"),
            row("2026-11-26", "EF 36'", "36:00"),
            row("2026-11-28", "EF 25' + 4 lignes droites", "25:00"),
            row("2026-11-29", "JEAN MOULIN 5 km — course A", "20:00"),
        )
        val a = Taper.assess(race, plan, activities, emptyList(), emptyList(), today)!!
        assertEquals(7L, a.days)
        assertEquals(LocalDate.of(2026, 11, 22), a.start)
        // Semaine de course à 65 % des 4 semaines d'avant : −35 %, hors repère de Bosquet mais conforme au modèle 5 km.
        assertEquals(35, a.cutPct)
        assertEquals(1, a.keySessions)
        assertFalse(a.offTrack)
        assertTrue(Taper.describe(a, today), "du 22 nov. au 28 nov." in Taper.describe(a, today))
        assertTrue(Taper.describe(a, today), "(repère −30 à −60 % pour un 5 km) : dans le repère." in Taper.describe(a, today))
        // Aucune baisse : signalé.
        assertTrue(a.copy(taperWeeklySec = 230 * 60.0).offTrack)
        assertTrue(Taper.draft(a, today).contains("volume réduit de 30 à 60 %"))
    }
}
