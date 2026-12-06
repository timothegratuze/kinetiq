package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HydrationTest {
    @Test
    fun `sortie velo de 4 h a 28 degres et humide`() {
        val plan = Hydration.estimate(4.0, 28.0, humidityPct = 75, intensity = Hydration.Intensity.MODERATE, bodyWeightKg = 70.0)
        assertEquals(1.089, plan.sweatLh, 0.001) // (0,75 + 0,03 × 8) × 1,1
        assertEquals(0.817, plan.drinkLh, 0.001)
        assertEquals(5, plan.bottles) // 3,27 L / 750 ml
        assertEquals(572, plan.sodiumMgH) // 0,817 L/h × 700 mg/L
        assertEquals(60..90, plan.carbsGh)
        assertTrue(plan.notes.any { it.contains("Chaleur forte") })
    }

    @Test
    fun `sortie courte et fraiche bornee au minimum`() {
        val plan = Hydration.estimate(2.0, 15.0, intensity = Hydration.Intensity.EASY)
        assertEquals(0.4, plan.drinkLh, 0.001)
        assertEquals(2, plan.bottles)
        assertEquals(200, plan.sodiumMgH)
        assertEquals(30..60, plan.carbsGh)
        assertTrue(plan.notes.first().startsWith("Poids inconnu"))
    }

    @Test
    fun `texte pour le coach`() {
        val plan = Hydration.estimate(4.0, 28.0, humidityPct = 75, bodyWeightKg = 70.0)
        val text = Hydration.describe(plan, 4.0, 28.0, Hydration.Intensity.MODERATE)
        assertTrue(text, text.contains("boire 0,8 L/h"))
        assertTrue(text, text.contains("5 bidon(s) de 750 ml"))
        assertTrue(text, text.contains("Sodium : 572 mg/h"))
    }
}
