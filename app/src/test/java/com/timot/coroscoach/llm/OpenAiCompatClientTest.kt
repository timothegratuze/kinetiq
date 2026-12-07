package com.timot.coroscoach.llm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatClientTest {
    private val client = OpenAiCompatClient(HttpClient(MockEngine { respond("") }))

    private val freeTier429 = """
        {"error": {"code": 429, "message": "You exceeded your current quota, please check your plan and billing details.
        * Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 20, model: gemini-3.8-flash
        Please retry in 14h18m46.591121709s.", "status": "RESOURCE_EXHAUSTED"}}
    """.trimIndent()

    @Test
    fun `quota gratuit epuise donne un message clair et un delai`() {
        val e = client.quotaExhausted(429, freeTier429)!!
        assertEquals(
            "Quota Gemini épuisé (20 requêtes/jour sur gemini-3.8-flash), réessaie dans 14h18m. " +
                "Ta clé est sur le palier gratuit : active la facturation du projet dans AI Studio (crédits Google AI Pro) pour lever la limite.",
            e.message,
        )
        assertEquals((14 * 3600 + 18 * 60) * 1000L + 46_591, e.retryAfterMs)
    }

    @Test
    fun `solde prepaye a zero`() {
        val body = """{"error": {"code": 402, "message": "Your prepayment credits are depleted.", "status": "RESOURCE_EXHAUSTED"}}"""
        val e = client.quotaExhausted(402, body)!!
        assertTrue(e.message!!.contains("Buy credits"))
        assertNull(e.retryAfterMs)
        assertTrue(client.quotaExhausted(402, body, provider = "MiMo")!!.message!!.startsWith("Solde MiMo"))
    }

    @Test
    fun `delai de reprise sous la seconde lu en millisecondes, pas en minutes`() {
        assertEquals(500L, client.retryAfterMs("Please retry in 500ms."))
        assertEquals(513L, client.retryAfterMs("Please retry in 513.248715ms."))
        assertEquals(1L, client.retryAfterMs("Please retry in 250µs."))
        assertEquals(36_500L, client.retryAfterMs("Please retry in 36.5s."))
        assertEquals(5 * 60_000L, client.retryAfterMs("Please retry in 5m0s."))
        assertNull(client.retryAfterMs("Please retry later."))
        // Le message ne présente pas des millisecondes comme des minutes.
        val e = client.quotaExhausted(429, """{"error": {"message": "Quota exceeded for metric: x, limit: 15, model: gemini-3.8-flash\nPlease retry in 500ms."}}""")!!
        assertFalse(e.message, e.message!!.contains("500m"))
        assertEquals(500L, e.retryAfterMs)
    }

    @Test
    fun `429 de debit ponctuel reste reessayable`() {
        assertNull(client.quotaExhausted(429, """{"error": {"message": "Resource has been exhausted (e.g. check quota)."}}"""))
        assertNull(client.quotaExhausted(500, freeTier429))
    }

    @Test
    fun `parse un appel d'outil et le reasoning_content`() {
        val response = client.parse(
            """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
            "reasoning_content":"Je dois lire la VFC.",
            "tool_calls":[{"id":"","type":"function","function":{"name":"querySleepHrv","arguments":"{}"},
            "extra_content":{"google":{"thought_signature":"abc"}}}]}}]}""",
        )
        assertEquals("querySleepHrv", response.toolCalls.single().name)
        assertTrue(response.toolCalls.single().id.startsWith("call_"))
        assertTrue(response.rawToolCalls.toString().contains("thought_signature"))
        assertEquals("Je dois lire la VFC.", response.reasoning)
    }

    @Test
    fun `usage des jetons et part en cache`() {
        val r = client.parse(
            """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"OK"}}],
            "usage":{"prompt_tokens":12345,"completion_tokens":321,"prompt_tokens_details":{"cached_tokens":10240}}}""",
        )
        assertEquals(Triple(12345, 10240, 321), Triple(r.promptTokens, r.cachedTokens, r.outputTokens))
        assertEquals("Gemini · gemini-flash-latest · 12,3 k jetons en entrée dont 10,2 k en cache", r.copy(servedBy = "Gemini · gemini-flash-latest").caption())
        val noUsage = client.parse("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"OK"}}]}""")
        assertEquals(null, noUsage.promptTokens)
        assertEquals("MiMo · x", noUsage.copy(servedBy = "MiMo · x").caption())
        assertEquals(800, client.parse("""{"choices":[{"message":{"content":"OK"}}],"usage":{"prompt_tokens":900,"prompt_cache_hit_tokens":800}}""").cachedTokens)
    }

    @Test
    fun `champs proprietaires retires selon le fournisseur`() {
        val history = listOf(
            Msg.user("nuit ?"),
            Msg.assistant(
                null,
                Json.parseToJsonElement(
                    """[{"id":"c1","type":"function","function":{"name":"q","arguments":"{}"},"extra_content":{"google":{"thought_signature":"s"}}}]""",
                ).jsonArray,
                reasoning = "pensée MiMo",
            ),
        )
        val gemini = client.adapt(history, LlmEndpoint("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/", "k"))
        assertFalse(gemini[1].containsKey("reasoning_content"))
        assertTrue(gemini[1].toString().contains("thought_signature"))

        val mimo = client.adapt(history, LlmEndpoint("MiMo", "https://api.xiaomimimo.com/v1", "k"))
        assertEquals("pensée MiMo", mimo[1]["reasoning_content"].toString().trim('"'))
        assertFalse(mimo[1]["tool_calls"]!!.jsonArray[0].jsonObject.containsKey("extra_content"))
    }

    @Test
    fun `champs a null tolerés (MiMo Token Plan)`() {
        val r = client.parse(
            """{"id":"x","model":"mimo-v2.6-flash","choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"OK","tool_calls":null,"reasoning_content":null}}]}""",
        )
        assertEquals("OK", r.content)
        assertEquals(0, r.toolCalls.size)
        assertEquals(null, r.rawToolCalls)
        assertEquals(null, r.reasoning)
        assertEquals("mimo-v2.6-flash", r.model)
    }
}
