package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.SwimSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwimParserTest {
    /** Tours réels de la séance du 23/11/2026 (MCP officiel, sonde du 24/11), labelId anonymisé. */
    private val text = javaClass.getResource("/swim/laps-2026-11-23.json")!!.readText()
    private val activity = ActivityLogEntity("1", "2026-11-23", "Pool Swim", "Natation S1", durationSeconds = 1938, distanceKm = 0.88, sportType = "300")

    @Test
    fun `seance reelle du 23 novembre`() {
        val s = SwimParser.summarize(activity, text)!!
        assertEquals(20.0, s.poolLengthM!!, 0.0)
        assertEquals(36, s.lengths)
        assertEquals(33.0, s.swolfCrawl!!, 0.0)
        // Les 80 m enchaînés de l'échauffement (étape 1, 200 m) ne comptent pas : 60 m de la série principale.
        assertEquals(60.0, s.longestContinuousM, 0.0)
    }

    @Test
    fun `echauffement et retour au calme retires seulement dans une seance structuree`() {
        val crawl = SwimParser.Lap(2000.0, 21.0, 8, 30)
        val rest = SwimParser.Lap(0.0, 20.0, 0, 0)
        fun step(m: Int) = SwimParser.Lap(m * 100.0, m.toDouble(), m / 5, 30)
        // 80 m d'échauffement, 60 m de série, 80 m de retour au calme, sans pause dans chacun.
        val ordered = List(4) { crawl } + rest + List(3) { crawl } + rest + List(4) { crawl } + rest
        val steps = listOf(step(80), rest, step(60), rest, step(80))
        assertEquals(listOf(rest, crawl, crawl, crawl, rest), SwimParser.mainSet(ordered, steps))
        assertEquals(60.0, SwimParser.longestContinuous(SwimParser.mainSet(ordered, steps), 31.0), 0.0)
        // Deux étapes nagées : échauffement seul retiré (la dernière est la série).
        assertEquals(80.0, SwimParser.longestContinuous(SwimParser.mainSet(ordered, steps.take(3)), 31.0), 0.0)
        // Séance libre (pas d'étapes, ou une seule) : rien n'est retiré.
        assertEquals(ordered, SwimParser.mainSet(ordered, null))
        assertEquals(ordered, SwimParser.mainSet(ordered, steps.take(1)))
    }

    @Test
    fun `reference sur la meilleure moitie`() {
        fun l(swolf: Int) = SwimParser.Lap(2000.0, 20.0, 8, swolf)
        // 6 longueurs : meilleure moitié 30, 31, 32 -> 31 ; la brasse (45+) n'y entre pas.
        assertEquals(31.0, SwimParser.reference(listOf(45, 30, 48, 31, 32, 50).map(::l))!!, 0.0)
        assertNull(SwimParser.reference(listOf(30, 31, 32).map(::l)))
    }

    @Test
    fun `distance sans pause coupee par repos, educatif ou longueur de brasse`() {
        val crawl = SwimParser.Lap(2000.0, 21.0, 8, 30)
        val rest = SwimParser.Lap(0.0, 20.0, 0, 0)
        val drill = SwimParser.Lap(2000.0, 30.0, 0, 0)
        val breast = SwimParser.Lap(2000.0, 33.0, 14, 47)
        val laps = listOf(crawl, crawl, rest, crawl, crawl, crawl, breast, crawl, drill, crawl, crawl)
        assertEquals(60.0, SwimParser.longestContinuous(laps, 31.0), 0.0)
    }

    @Test
    fun `reponse illisible`() {
        assertNull(SwimParser.summarize(activity, "Pas de tours"))
    }

    @Test
    fun `piscine et eau libre`() {
        assertTrue(SwimParser.isPool(activity))
        assertTrue(SwimParser.isPool(activity.copy(sportType = null)))
        assertFalse(SwimParser.isPool(activity.copy(sport = "Open Water Swim", sportType = null)))
        assertFalse(SwimParser.isPool(activity.copy(sport = "Outdoor Run", sportType = "100")))
    }

    @Test
    fun `bassin le plus frequent pour le SWOLF`() {
        fun s(id: String, pool: Double, swolf: Double) = SwimSessionEntity(id, "2026-11-2$id", poolLengthM = pool, swolfCrawl = swolf)
        val sessions = listOf(s("1", 20.0, 33.0), s("2", 25.0, 40.0), s("3", 20.0, 31.0))
        assertEquals(listOf("1", "3"), SwimStats.swolfSessions(sessions).map { it.labelId })
    }
}
