package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format texte de querySportRecords constaté le 14/10/2026 (valeurs d'exemple). */
class ActivityRecordsTest {
    private val sample = """
        Sport Records — 2026-10-01 to 2026-10-14 (4 records)
        ========================

        1. Outdoor Run — 2026-10-13
           Location: 3 x 2000 m @ 4:18-4:22 — dernière qualité
           Start Coordinates: 41.0, 2.0
           Time Window: startTimestamp=1791910857 | endTimestamp=1791915225
           Duration: 1:09:16 | Distance: 13.20 km
           Average Pace: 5:15 /km | Avg HR: 158 bpm | Calories: 1280 kcal
           LabelId: 481013624102486016 | SportType: 100
        2. Strength — 2026-10-11
           Location: Musculation
           Duration: 52:01 | Sets: 24 | Avg HR: 98 bpm | Calories: 404 kcal
           LabelId: 480960328121745708 | SportType: 402
        3. Cycling — 2026-10-10
           Location: Barcelone Vélo de route
           Duration: 4:05:04 | Distance: 107.70 km
           Average Speed: 26.4 km/h | Avg HR: 138 bpm | Calories: 2901 kcal
           LabelId: 480942707481542755 | SportType: 200
        4. Padel — 2026-10-10
           Location: Barcelone Padel
           Duration: 1:04:20 | Distance: 672 m
           LabelId: 480942725464621062 | SportType: 1006
        5. Outdoor Run — 2026-10-07
           Location: EF 48' + 5 lignes droites
           Duration: 54:48 | Distance: 9.60 km
           Average Pace: 5:43 /km | Avg HR: 148 bpm | Calories: 921 kcal
           LabelId: 480874374283427842 | SportType: 100
    """.trimIndent()

    @Test
    fun `lit chaque activite avec ses champs`() {
        val records = ActivityRecordsParser.parse(sample)
        assertEquals(5, records.size)
        val run = records[0]
        assertEquals("Outdoor Run", run.sport)
        assertEquals("2026-10-13", run.date)
        assertEquals("3 x 2000 m @ 4:18-4:22 — dernière qualité", run.title)
        assertEquals("481013624102486016", run.labelId)
        assertEquals("100", run.sportType)
        assertEquals(4156, run.durationSeconds)
        assertEquals("13.20 km · 1:09:16 · 5:15 /km · FC 158", run.stats())
        assertFalse(run.block.contains("Coordinates"))
        assertFalse(run.block.contains("Time Window"))
        assertEquals(1791910857L, run.startEpochSec)
        assertNull(records[1].startEpochSec)
        assertEquals("26.4 km/h", records[2].speed)
    }

    @Test
    fun `debrief uniquement course et velo`() {
        val bySport = ActivityRecordsParser.parse(sample).associate { it.sport to it.isRunOrBike }
        assertEquals(mapOf("Outdoor Run" to true, "Strength" to false, "Cycling" to true, "Padel" to false), bySport)
    }

    @Test
    fun `seances cles`() {
        val records = ActivityRecordsParser.parse(sample)
        assertTrue(KeySession.matches(records[0])) // fractionné
        assertFalse(KeySession.matches(records[1])) // salle
        assertTrue(KeySession.matches(records[2])) // vélo > 90 min
        assertFalse(KeySession.matches(records[3])) // padel
        assertFalse(KeySession.matches(records[4])) // EF
    }

    @Test
    fun `vitesse et sprints sont des seances cles, pas les lignes droites d'un footing`() {
        assertTrue(KeySession.matches("Séance de vitesse", 2400, true))
        assertTrue(KeySession.matches("Sprints courts", 2400, true))
        assertFalse(KeySession.matches("EF 48' + 5 lignes droites", 2880, true))
    }

    @Test
    fun `fonctionne sans retours ligne`() {
        val records = ActivityRecordsParser.parse(sample.replace("\n", " "))
        assertEquals(5, records.size)
        assertEquals("3 x 2000 m @ 4:18-4:22 — dernière qualité", records[0].title)
        assertEquals(158, records[0].avgHr)
    }

    @Test
    fun `nom coupe par COROS au milieu d'un mot-cle, recolle`() {
        assertEquals("20' très facile + 3 lignes droites (veille de course)", CorosTitles.repair("20' très facile + 3 lignes droites (ve ille de course)"))
        assertEquals("CROS DE SANTS 10 km — course B : pacing imposé", CorosTitles.repair("CROS DE SANTS 10 km — course B : paci ng imposé"))
        // Deux vrais mots ne sont jamais recollés.
        assertEquals("semi marathon de Sitges", CorosTitles.repair("semi marathon de Sitges"))
        assertEquals("EF 48' + 5 lignes droites", CorosTitles.repair("EF 48' + 5 lignes droites"))
        assertEquals("3 x 2000 m @ 4:18-4:22 — dernière qualité", CorosTitles.repair("3 x 2000 m @ 4:18-4:22 — dernière qualité"))
        // Déblocage de veille de course : pas une séance clé, même avec le nom coupé (titre déjà en base).
        assertFalse(KeySession.matches("20' très facile + 3 lignes droites (ve ille de course)", 1437, true))
    }
}
