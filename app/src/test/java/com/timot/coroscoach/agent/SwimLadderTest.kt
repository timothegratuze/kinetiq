package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class SwimLadderTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun done(date: String, m: Double) = SwimLadder.Done(d(date), m)

    @Test
    fun `sans natation on commence a S1`() {
        assertEquals(1, SwimLadder.step(emptyList(), d("2026-11-30")).n)
    }

    @Test
    fun `deux seances et la serie tenue font monter d'une etape`() {
        val s = listOf(done("2026-11-23", 60.0), done("2026-11-26", 60.0))
        assertEquals(2, SwimLadder.step(s, d("2026-11-30")).n)
    }

    @Test
    fun `serie ramenee a la longueur du bassin`() {
        val s1 = SwimLadder.STEPS[0]
        assertEquals(60, SwimLadder.mainM(s1, 20.0))
        assertEquals(50, SwimLadder.mainM(s1, 25.0))
        assertEquals(50, SwimLadder.mainM(s1, 50.0))
        assertEquals(100, SwimLadder.mainM(SwimLadder.STEPS[2], 25.0))
        assertEquals(60, SwimLadder.mainM(s1, null))
        // En 25 m, 2 longueurs enchaînées tiennent les 60 m de S1 ; bassin inconnu : 60 m pleins.
        val in25 = listOf(SwimLadder.Done(d("2026-11-23"), 50.0, 25.0), SwimLadder.Done(d("2026-11-26"), 50.0, 25.0))
        assertEquals(2, SwimLadder.step(in25, d("2026-11-30")).n)
        assertEquals(1, SwimLadder.step(in25.map { it.copy(poolLengthM = null) }, d("2026-11-30")).n)
    }

    @Test
    fun `une seule seance ou serie non tenue gardent l'etape`() {
        assertEquals(1, SwimLadder.step(listOf(done("2026-11-23", 60.0)), d("2026-11-30")).n)
        assertEquals(1, SwimLadder.step(listOf(done("2026-11-23", 40.0), done("2026-11-26", 40.0)), d("2026-11-30")).n)
    }

    @Test
    fun `la semaine en cours ne compte pas`() {
        val s = listOf(done("2026-11-30", 60.0), done("2026-12-03", 60.0))
        assertEquals(1, SwimLadder.step(s, d("2026-11-30")).n)
    }

    @Test
    fun `progression jusqu'a S6 puis entretien`() {
        val s = (0 until 8).flatMap { w ->
            val monday = d("2026-11-23").plusWeeks(w.toLong())
            listOf(SwimLadder.Done(monday, 200.0), SwimLadder.Done(monday.plusDays(3), 200.0))
        }
        assertEquals(6, SwimLadder.step(s, d("2027-01-18")).n)
    }

    @Test
    fun `deux semaines sans natation font redescendre d'une etape`() {
        val s = listOf(
            done("2026-11-23", 60.0), done("2026-11-26", 60.0), // S1 tenue : S2
            done("2026-11-30", 60.0), done("2026-12-03", 60.0), // S2 tenue : S3
        )
        assertEquals(3, SwimLadder.step(s, d("2026-12-07")).n)
        assertEquals(2, SwimLadder.step(s, d("2026-12-21")).n)
    }

    @Test
    fun `jours habituels`() {
        val s = listOf(done("2026-11-16", 40.0), done("2026-11-19", 40.0), done("2026-11-23", 60.0), done("2026-11-26", 60.0), done("2026-11-22", 40.0))
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), SwimLadder.habitualDays(s, d("2026-11-30")))
    }

    @Test
    fun `semaine de recup - meme etape que la semaine d'avant`() {
        val held = listOf(done("2026-11-23", 60.0), done("2026-11-26", 60.0)) // S1 tenue : S2
        val line = SwimLadder.briefLine(held, d("2026-11-30"), perWeek = 2, recovery = true)!!
        assertTrue(line, "2 séances cette semaine avec le modèle « Natation S1 »" in line)
        assertTrue(line, line.endsWith("semaine de récup : nage facile, l'étape suivante attendra la semaine d'après."))
        // Étape redescendue faute de natation : la récup ne la remonte pas.
        val idle = held + listOf(done("2026-11-30", 60.0), done("2026-12-03", 60.0))
        assertTrue("« Natation S2 »" in SwimLadder.briefLine(idle, d("2026-12-21"), perWeek = 2, recovery = true)!!)
    }

    @Test
    fun `ligne du brief`() {
        assertNull(SwimLadder.briefLine(emptyList(), d("2026-11-30")))
        assertNull(SwimLadder.briefLine(listOf(done("2026-09-01", 60.0)), d("2026-11-30")))
        val line = SwimLadder.briefLine(listOf(done("2026-11-23", 60.0), done("2026-11-26", 60.0)), d("2026-11-30"))!!
        assertTrue(line, "« Natation S2 »" in line)
        assertTrue(line, "scheduleWorkout" in line)
        assertTrue(line, "lun. et jeu." in line)
        assertTrue(line, "8 × 60 m" in line)
        assertTrue(line, "Course et natation le même jour : autorisé par l'athlète" in line)
    }
}
