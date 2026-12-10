package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaceResultsTest {
    @Test
    fun `lecture des objectifs en temps`() {
        assertEquals(39 * 60 + 30, RaceResults.goalSeconds("39:30", 10.0))
        assertEquals(3 * 3600 + 15 * 60, RaceResults.goalSeconds("3h15", 42.2))
        assertEquals(3 * 3600 + 15 * 60, RaceResults.goalSeconds("3:15", 42.2)) // h:mm sur longue distance
        assertEquals(3600 + 32 * 60 + 48, RaceResults.goalSeconds("1:32:48", 21.1))
        assertEquals(40 * 60, RaceResults.goalSeconds("sub 40", 10.0))
        assertEquals(3 * 3600, RaceResults.goalSeconds("moins de 3h", 42.2))
        assertNull(RaceResults.goalSeconds("finir sans se blesser", 10.0))
    }

    @Test
    fun `format et ecart`() {
        assertEquals("39:47", RaceResults.format(2387))
        assertEquals("1:32:48", RaceResults.format(5568))
        assertEquals("+0:17", RaceResults.delta(2387, 2370))
        assertEquals("−1:05", RaceResults.delta(2305, 2370))
    }

    @Test
    fun `resume du resultat et ressenti`() {
        val race = RaceEntity(
            name = "CROS DE VAISE 10 km", date = "2026-10-18", distanceKm = 10.0, goal = "39:30",
            resultSeconds = 2387, resultPace = "3:59 /km", resultAvgHr = 172,
            startFeeling = "trop rapide", pacingFeeling = "coup de mou",
        )
        assertEquals("39:47 montre (objectif 39:30, +0:17) · 3:59 /km · FC 172", RaceResults.summary(race))
        assertEquals("départ : trop rapide ; gestion : coup de mou", RaceResults.feelings(race))
    }

    @Test
    fun `records par distance de reference`() {
        val races = listOf(
            RaceEntity(id = 1, name = "Vaise", date = "2026-10-18", distanceKm = 10.0, resultSeconds = 2387),
            RaceEntity(id = 2, name = "Pompiers", date = "2026-04-12", distanceKm = 10.0, resultSeconds = 2410),
            RaceEntity(id = 3, name = "Semi LYN", date = "2026-02-15", resultDistanceKm = 21.2, resultSeconds = 5568),
            RaceEntity(id = 4, name = "Trail 15 km", date = "2026-05-01", distanceKm = 15.0, resultSeconds = 5000),
            RaceEntity(id = 5, name = "Pas couru", date = "2026-11-01", distanceKm = 5.0),
        )
        val records = RaceResults.records(races)
        assertEquals(setOf(RaceResults.Standard.TEN, RaceResults.Standard.HALF), records.keys)
        assertEquals("Vaise", records.getValue(RaceResults.Standard.TEN).name)
    }

    @Test
    fun `distance depuis le texte COROS`() {
        assertEquals(9.87, RaceResults.distanceKm("9.87 km")!!, 0.001)
        assertEquals(0.672, RaceResults.distanceKm("672 m")!!, 0.001)
    }
}
