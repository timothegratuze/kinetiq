package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrengthStatsTest {
    private fun session(id: String, date: String, sets: List<StrengthSet>) =
        StrengthParser.summarize(ActivityLogEntity(id, date, "Strength", "Muscu", 3000, sportType = "402"), sets)

    @Test
    fun `1RM estime et progression par exercice`() {
        assertEquals(81.67, StrengthParser.e1rm(70.0, 5), 0.01) // 70 × (1 + 5/30)
        assertEquals(0.0, StrengthParser.e1rm(0.0, 10), 0.0) // poids du corps
        assertEquals(100.0, StrengthParser.e1rm(100.0, 1), 0.0) // une répétition : la charge levée, sans majoration
        val a = session("1", "2026-09-20", listOf(StrengthSet("Bench Press", 5, 70.0, 30.0), StrengthSet("Bench Press", 8, 60.0, 30.0)))
        val b = session("2", "2026-10-11", listOf(StrengthSet("Bench Press", 5, 72.5, 30.0), StrengthSet("Pull Up", 8, 0.0, 30.0)))
        val p = StrengthStats.progression(listOf(a, b)).single()
        assertEquals("Bench Press", p.name)
        assertEquals(StrengthParser.e1rm(72.5, 5) - StrengthParser.e1rm(70.0, 5), p.delta, 0.01)
        assertTrue(p.bestSet, p.bestSet.startsWith("5 × 72"))
    }

    @Test
    fun `cible de series et desequilibres`() {
        assertEquals(StrengthStats.Level.LOW, StrengthStats.level(6.0))
        assertEquals(StrengthStats.Level.OK, StrengthStats.level(12.0))
        assertEquals(StrengthStats.Level.HIGH, StrengthStats.level(24.0))
        val muscles = listOf(
            StrengthParser.MuscleVolume(MuscleGroup.CHEST, 3000.0, 12),
            StrengthParser.MuscleVolume(MuscleGroup.SHOULDERS, 1000.0, 8),
            StrengthParser.MuscleVolume(MuscleGroup.BACK, 2000.0, 8),
            StrengthParser.MuscleVolume(MuscleGroup.QUADS, 1000.0, 4),
        )
        val alerts = StrengthStats.imbalances(muscles)
        assertTrue(alerts.toString(), alerts.any { it.startsWith("Plus de poussée que de tirage (20 contre 8") })
        assertTrue(alerts.toString(), alerts.any { it.startsWith("Bas du corps peu travaillé (4 séries") })
        assertEquals(emptyList<String>(), StrengthStats.imbalances(listOf(StrengthParser.MuscleVolume(MuscleGroup.CHEST, 500.0, 4)))) // trop peu de séries
    }
}
