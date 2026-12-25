package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SameSessionTest {
    private fun rep(meters: Double, seconds: Double, hr: Int? = 165) =
        LapAnalysis.Lap(meters, seconds, seconds / meters * 1000, null, hr, null, null, null, null, null)

    private fun reps(n: Int, meters: Double, seconds: Double, hr: Int = 165) = List(n) { rep(meters, seconds, hr) }

    @Test
    fun `meme structure retrouvee et comparee a la derniere fois`() {
        val current = reps(6, 1000.0, 221.0, 165)
        val older = SameSession.Previous("2026-09-10", reps(6, 1000.0, 230.0, 170))
        val last = SameSession.Previous("2026-10-02", reps(5, 1000.0, 224.0, 168) + rep(1000.0, 228.0, 168))
        val found = SameSession.find(current, "2026-10-16", listOf(older, last))!!
        assertEquals("2026-10-02", found.date)
        val line = SameSession.describe(current, found)!!
        assertTrue(line, line.startsWith("Même séance que le 2 oct. (6 × 1000 m) : 3:45 → 3:41/km en moyenne (4 s/km plus rapide)"))
        assertTrue(line, "FC moyenne 168 → 165 bpm" in line)
        assertTrue(line, "dernière répétition 3:48 → 3:41/km" in line)
    }

    @Test
    fun `autre structure, autre intensite ou trop ancienne ignorees`() {
        val current = reps(6, 1000.0, 221.0)
        assertFalse(SameSession.matches(current, reps(5, 1000.0, 221.0)))
        // 6 × 3 min (≈ 800 m) : ni la distance ni la durée ne correspondent.
        assertFalse(SameSession.matches(current, reps(6, 800.0, 180.0)))
        // Même format au seuil (4:10/km) : allure trop différente pour comparer.
        assertFalse(SameSession.matches(current, reps(6, 1000.0, 250.0)))
        assertNull(SameSession.find(current, "2026-10-16", listOf(SameSession.Previous("2026-03-01", reps(6, 1000.0, 225.0)))))
        assertNull(SameSession.find(current, "2026-10-16", listOf(SameSession.Previous("2026-10-16", reps(6, 1000.0, 225.0)))))
    }

    @Test
    fun `fractions au temps reconnues a leur duree`() {
        val thirty = List(10) { i -> rep(160.0 + i % 3 * 4, 30.0) }
        assertEquals("10 × 30 s", SameSession.structure(thirty))
        assertEquals("6 × 3 min", SameSession.structure(List(6) { i -> rep(780.0 + i * 10, 180.0) }))
        assertEquals("6 × 1000 m", SameSession.structure(List(6) { i -> rep(1000.0, 220.0 + i * 2) }))
        assertEquals("4 répétitions", SameSession.structure(listOf(rep(400.0, 80.0), rep(800.0, 170.0), rep(1200.0, 260.0), rep(400.0, 78.0))))
        // Même 30/30 avec des distances un peu différentes : comparé.
        assertTrue(SameSession.matches(thirty, List(10) { rep(155.0, 30.0) }))
    }

    @Test
    fun `tours gardes relus a l'identique`() {
        val laps = listOf(
            LapAnalysis.Lap(1000.0, 221.4, 221.4, 219.0, 165, 300, 180, 240, 120, 80, maxHr = 178),
            LapAnalysis.Lap(12.0, 60.0, null, null, null, null, null, null, null, null),
        )
        val back = LapAnalysis.decode(LapAnalysis.encode(laps))
        assertEquals(listOf(1000.0 to 221.4, 12.0 to 60.0), back.map { it.distanceM to it.seconds })
        assertEquals(listOf(219.0, null), back.map { it.adjustedPaceSec })
        assertEquals(listOf(165 to 178, null to null), back.map { it.hr to it.maxHr })
        assertEquals(emptyList<LapAnalysis.Lap>(), LapAnalysis.decode(null))
        assertEquals(emptyList<LapAnalysis.Lap>(), LapAnalysis.decode("pas du json"))
    }

    @Test
    fun `tours gardes avant leur FC max, toujours lisibles`() {
        val before = """[{"d":1000.0,"s":221.4,"p":221.4,"a":219.0,"h":165},{"d":12.0,"s":60.0}]"""
        assertEquals(
            listOf(
                LapAnalysis.Lap(1000.0, 221.4, 221.4, 219.0, 165, null, null, null, null, null),
                LapAnalysis.Lap(12.0, 60.0, null, null, null, null, null, null, null, null),
            ),
            LapAnalysis.decode(before),
        )
        assertTrue(LapAnalysis.lacksMaxHr(before))
        // Gardés depuis, avec ou sans valeur de COROS ; aucune FC ; aucun tour : rien à relire.
        assertFalse(LapAnalysis.lacksMaxHr(LapAnalysis.encode(LapAnalysis.decode(before))))
        assertFalse(LapAnalysis.lacksMaxHr("""[{"d":1000.0,"s":120.0,"p":120.0}]"""))
        assertFalse(LapAnalysis.lacksMaxHr("") || LapAnalysis.lacksMaxHr("[]") || LapAnalysis.lacksMaxHr(null))
    }
}
