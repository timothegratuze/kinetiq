package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.PaceCalibration.Source
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaceCalibrationTest {
    private val today = LocalDate.of(2026, 10, 26)

    private fun race(name: String, date: String, km: Double, seconds: Int, priority: String = RacePriority.B) =
        RaceEntity(name = name, date = date, distanceKm = km, priority = priority, officialSeconds = seconds)

    private fun run(date: String, title: String, km: Double, seconds: Int) =
        ActivityLogEntity(labelId = "$date-$title", date = date, sport = "Run", title = title, durationSeconds = seconds, distanceKm = km)

    @Test
    fun `seuil = allure tenable une heure, par Riegel, et retour aux temps de course`() {
        // 10 km en 43:00 : 13,69 km en une heure, soit 4:23/km.
        assertEquals(263, PaceCalibration.thresholdFrom(2580, 10.0, 1.06))
        val set = PaceCalibration.PaceSet(Source.RACE, "r", today, 263, 1.06, false, null)
        assertEquals(2580.0, set.raceSeconds(10.0).toDouble(), 2.0)
        assertTrue(set.raceSeconds(5.0) < set.raceSeconds(21.0975))
    }

    @Test
    fun `course recente d abord, la meilleure, puis test, puis seuil COROS`() {
        val races = listOf(
            race("Cros de Sants", "2026-10-18", 10.0, 2550),
            race("Cursa lente", "2026-10-04", 10.0, 2700),
            // Plus de 8 semaines : ignorée.
            race("Semi de Nantes", "2026-04-12", 21.0975, 5760),
            // Course C (accompagnement) : ignorée.
            race("Cursa Lluís Companys", "2026-10-24", 10.0, 3300, RacePriority.C),
        )
        val fromRace = PaceCalibration.calibrate(races, emptyList(), 260, null, today)!!
        assertEquals(Source.RACE, fromRace.source)
        assertEquals("Cros de Sants du 18/10 : 10 km en 42:30", fromRace.reference)
        assertEquals(PaceCalibration.thresholdFrom(2550, 10.0, 1.06), fromRace.thresholdSec)

        val tests = listOf(run("2026-10-10", "Test 5 km", 5.0, 1230), run("2026-10-12", "Footing", 8.0, 2700))
        val fromTest = PaceCalibration.calibrate(races.drop(2), tests, 260, 1.08, today)!!
        assertEquals(Source.TEST, fromTest.source)
        assertEquals(1.08, fromTest.riegel, 0.0)
        assertTrue(fromTest.personalRiegel)

        val fromCoros = PaceCalibration.calibrate(emptyList(), listOf(run("2026-10-12", "Footing", 8.0, 2700)), 260, null, today)!!
        assertEquals(listOf<Any>(Source.COROS, 260), listOf(fromCoros.source, fromCoros.thresholdSec))
        assertNull(PaceCalibration.calibrate(emptyList(), emptyList(), null, null, today))
    }

    @Test
    fun `test du apres 7 semaines sans reference, jamais en affutage ni en recuperation`() {
        val old = PaceCalibration.PaceSet(Source.RACE, "r", today.minusDays(50), 263, 1.06, false, null)
        val recent = old.copy(date = today.minusDays(20))
        val coros = old.copy(source = Source.COROS, date = today)
        assertTrue(PaceCalibration.testDue(old, emptyList(), today))
        assertTrue(PaceCalibration.testDue(coros, emptyList(), today))
        assertTrue(PaceCalibration.testDue(null, emptyList(), today))
        assertFalse(PaceCalibration.testDue(recent, emptyList(), today))
        assertFalse("affûtage d'une course B", PaceCalibration.testDue(coros, listOf(race("Cursa Sant Martí", "2026-11-15", 10.0, 0)), today))
        assertFalse("récupération", PaceCalibration.testDue(coros, listOf(race("Cursa", "2026-10-24", 10.0, 0, RacePriority.C)), today))
        assertTrue("course C à venir : pas d'affûtage", PaceCalibration.testDue(coros, listOf(race("Cursa", "2026-11-05", 10.0, 0, RacePriority.C)), today))
    }

    @Test
    fun `texte du contexte`() {
        val set = PaceCalibration.PaceSet(Source.RACE, "Cros de Sants du 18/10 : 10 km en 42:30", LocalDate.of(2026, 10, 18), 260, 1.06, false, 258)
        val text = PaceCalibration.describe(set, testDue = false)
        assertEquals(
            listOf(
                "Seuil 4:20/km (allure tenable environ 1 h, Daniels) d'après Cros de Sants du 18/10 : 10 km en 42:30 ; seuil COROS 4:18/km.",
                "Zones (Friel) : récup > 5:35 · endurance 4:56–5:35 · tempo 4:36–4:54 · seuil 4:17–4:33 · VMA < 4:12 /km",
            ),
            text.lines().take(2),
        )
        assertTrue(text.lines()[2], text.lines()[2].startsWith("Allures de course (Riegel 1,06) : 5 km "))
        assertTrue(text.lines()[3].startsWith("Au-delà du semi, Riegel surestime l'amateur"))
        assertTrue(PaceCalibration.describe(set.copy(source = Source.COROS), testDue = true).endsWith("un test de 5 km à fond, hors affûtage, recalerait ces allures."))
    }
}
