package com.timot.coroscoach.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ModelPricesTest {
    private val today = LocalDate.of(2026, 10, 14)

    @Test
    fun `prix de lancement puis tarif normal`() {
        val argon = ModelPrices.of("models/gemini-4-argon")!!
        assertEquals(2.0 to 10.0, argon.at(today))
        assertEquals(4.0 to 20.0, argon.at(LocalDate.of(2026, 12, 1)))
        assertEquals(0.06, ModelPrices.typicalCost(argon, today), 1e-9) // 20 k × 2 $ + 2 k × 10 $
        assertTrue(ModelPrices.label(argon, today).contains("dès le 01/12/2026"))
        assertNull(ModelPrices.of("gemini-flash-latest")) // alias : prix du modèle servi
        // Au 1er décembre, Neon devient moins cher qu'Argon et Carbon ; Hydrogen reste le moins cher des Gemini 4.
        val december = LocalDate.of(2026, 12, 1)
        val cost = listOf("gemini-4-hydrogen", "gemini-4-neon", "gemini-4-argon", "gemini-4-carbon").map { ModelPrices.typicalCost(ModelPrices.of(it)!!, december) }
        assertEquals(listOf(0.045, 0.09, 0.12, 0.12), cost.map { Math.round(it * 1000) / 1000.0 })
    }

    @Test
    fun `seuls les modeles texte sont listes`() {
        assertTrue(ModelPrices.isText("gemini-3.8-flash"))
        assertFalse(ModelPrices.isText("gemini-embedding-001"))
        assertFalse(ModelPrices.isText("gemini-3.8-live"))
        assertFalse(ModelPrices.isText("imagen-4.0-generate-001"))
    }

    @Test
    fun `rapport avec alias resolu et modele refuse`() {
        val report = ModelPrices.report(
            available = Result.success(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-argon", "gemini-embedding-001", "gemini-flash-latest")),
            configured = listOf("léger" to "gemini-flash-lite-latest", "principal" to "gemini-flash-latest", "approfondi" to "gemini-4-argon"),
            probes = mapOf(
                "gemini-flash-lite-latest" to Result.success(RoutingLlmProvider.Probe(1200, "gemini-3.5-flash-lite")),
                "gemini-flash-latest" to Result.success(RoutingLlmProvider.Probe(1900, "gemini-3.8-flash")),
                "gemini-4-argon" to Result.failure(LlmException("Gemini HTTP 403 : not available on your plan")),
            ),
            date = today,
        )
        assertTrue(report.contains("✓ principal · gemini-flash-latest (→ gemini-3.8-flash)"))
        assertTrue(report.contains("0,75 / 3,75 $"))
        assertTrue(report.contains("✗ approfondi · gemini-4-argon : Gemini HTTP 403"))
        assertTrue(report.contains("Modèles texte de ta clé (4 sur 5)"))
        assertTrue(report.contains("Alias (prix du modèle visé, voir ci-dessus) : gemini-flash-latest"))
        // Tri par prix d'entrée : Flash-Lite avant Flash avant Argon.
        assertTrue(report.indexOf("• gemini-3.5-flash-lite") < report.indexOf("• gemini-3.8-flash"))
        assertTrue(report.indexOf("• gemini-3.8-flash") < report.indexOf("• gemini-4-argon"))
    }

    @Test
    fun `rapport partiel pendant le test`() {
        val report = ModelPrices.report(
            available = null,
            configured = listOf("léger" to "gemini-flash-lite-latest", "approfondi" to "gemini-4-argon"),
            probes = mapOf("gemini-flash-lite-latest" to Result.success(RoutingLlmProvider.Probe(800, null))),
            date = today,
        )
        assertTrue(report.contains("✓ léger · gemini-flash-lite-latest · répond en 0,8 s · alias : modèle visé non communiqué"))
        assertTrue(report.contains("… approfondi · gemini-4-argon : test en cours"))
        assertTrue(report.contains("Liste des modèles : en cours…"))
        assertFalse(ModelPrices.isText("gemini-3.5-transcribe"))
    }

    @Test
    fun `le modele servi est lu dans la reponse`() {
        val r = OpenAiCompatClient(io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { error("pas d'appel") }))
            .parse("""{"model":"gemini-3.8-flash","choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"OK"}}]}""")
        assertEquals("gemini-3.8-flash", r.model)
    }
}
