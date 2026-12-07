package com.timot.coroscoach.llm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoutingLlmProviderTest {
    private val gemini = LlmEndpoint("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/", "g-key")
    private val mimo = LlmEndpoint("MiMo", "https://api.xiaomimimo.com/v1", "sk-mimo")
    private val geminiModels = ModelSet(light = "gemini-flash-lite-latest", main = "gemini-flash-latest", deep = "gemini-pro-latest")
    private val mimoModels = ModelSet(light = "mimo-v2.6-flash", main = "mimo-v2.6-flash", deep = "mimo-v2.6-pro")

    private val quota = """{"error":{"code":429,"message":"Quota exceeded for metric: x, limit: 20, model: gemini-3.8-flash\nPlease retry in 2h0m0s.","status":"RESOURCE_EXHAUSTED"}}"""
    private fun ok(text: String) = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"$text"}}]}"""

    private class Calls {
        val hosts = mutableListOf<String>()
        val models = mutableListOf<String>()
        val apiKeyHeaders = mutableListOf<String?>()
    }

    private fun provider(geminiQuota: Boolean, fallback: LlmEndpoint?, calls: Calls, now: () -> Long = { 0L }): RoutingLlmProvider {
        val engine = MockEngine { request ->
            calls.hosts += request.url.host
            calls.apiKeyHeaders += request.headers["api-key"]
            val body = Json.parseToJsonElement(String(request.body.toByteArray())).jsonObject
            calls.models += body["model"]!!.jsonPrimitive.content
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (request.url.host.startsWith("generativelanguage") && geminiQuota) {
                respond(quota, HttpStatusCode.TooManyRequests, json)
            } else {
                respond(ok("réponse de ${request.url.host}"), HttpStatusCode.OK, json)
            }
        }
        return RoutingLlmProvider(
            OpenAiCompatClient(HttpClient(engine)),
            config = { RoutingConfig(gemini, geminiModels, fallback, mimoModels) },
            clock = now,
        )
    }

    /** Gemini en panne (HTTP [status] à chaque essai) ; MiMo répond. */
    private fun outage(status: HttpStatusCode, fallback: LlmEndpoint?, calls: Calls, now: () -> Long = { 0L }): RoutingLlmProvider {
        val engine = MockEngine { request ->
            calls.hosts += request.url.host
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (request.url.host.startsWith("generativelanguage")) respond("""{"error":{"message":"backend error"}}""", status, json)
            else respond(ok("réponse de ${request.url.host}"), HttpStatusCode.OK, json)
        }
        return RoutingLlmProvider(OpenAiCompatClient(HttpClient(engine)), config = { RoutingConfig(gemini, geminiModels, fallback, mimoModels) }, clock = now)
    }

    @Test
    fun `panne Gemini (503 persistant) bascule sur MiMo, puis Gemini est retente apres 5 min`() = kotlinx.coroutines.test.runTest {
        val calls = Calls()
        var now = 0L
        val p = outage(HttpStatusCode.ServiceUnavailable, mimo, calls) { now }
        val r = p.chat(ModelTier.MAIN, listOf(Msg.user("bonjour")), emptyList())
        assertTrue(r.fallback)
        assertEquals(3, calls.hosts.count { it.startsWith("generativelanguage") })
        // Pendant la panne : MiMo directement, sans réinterroger Gemini.
        calls.hosts.clear()
        p.chat(ModelTier.MAIN, listOf(Msg.user("encore")), emptyList())
        assertEquals(listOf("api.xiaomimimo.com"), calls.hosts)
        // Après le délai de panne : Gemini est réessayé.
        now = RoutingLlmProvider.OUTAGE_BLOCK_MS + 1
        calls.hosts.clear()
        p.chat(ModelTier.MAIN, listOf(Msg.user("et maintenant")), emptyList())
        assertTrue(calls.hosts.first().startsWith("generativelanguage"))
    }

    @Test
    fun `panne Gemini sans secours configure - l'erreur remonte`() = kotlinx.coroutines.test.runTest {
        val p = outage(HttpStatusCode.InternalServerError, null, Calls())
        try {
            p.chat(ModelTier.MAIN, listOf(Msg.user("bonjour")), emptyList())
            fail("une panne sans secours doit remonter")
        } catch (e: LlmServerException) {
            assertEquals(500, e.status)
        }
    }

    @Test
    fun `erreur client (400) - pas de bascule, l'erreur remonte`() = kotlinx.coroutines.test.runTest {
        val calls = Calls()
        val p = outage(HttpStatusCode.BadRequest, mimo, calls)
        try {
            p.chat(ModelTier.MAIN, listOf(Msg.user("bonjour")), emptyList())
            fail("une requête invalide ne doit pas partir chez le secours")
        } catch (e: LlmException) {
            assertFalse(e is LlmServerException)
        }
        assertTrue(calls.hosts.none { it == "api.xiaomimimo.com" })
    }

    @Test
    fun `le niveau choisit le modele Gemini`() = runBlocking {
        val calls = Calls()
        val p = provider(geminiQuota = false, fallback = mimo, calls = calls)
        val r = p.chat(ModelTier.LIGHT, listOf(Msg.user("check-in")), emptyList())
        p.chat(ModelTier.DEEP, listOf(Msg.user("plan")), emptyList())
        assertEquals(listOf("gemini-flash-lite-latest", "gemini-pro-latest"), calls.models)
        assertEquals("Gemini · gemini-flash-lite-latest", r.servedBy)
        assertFalse(r.fallback)
        assertEquals(listOf<String?>(null, null), calls.apiKeyHeaders)
    }

    @Test
    fun `quota Gemini epuise bascule sur MiMo puis ne reinterroge plus Gemini`() = runBlocking {
        val calls = Calls()
        var now = 0L
        val p = provider(geminiQuota = true, fallback = mimo, calls = calls, now = { now })

        val first = p.chat(ModelTier.MAIN, listOf(Msg.user("salut")), emptyList())
        assertTrue(first.fallback)
        assertEquals("MiMo · mimo-v2.6-flash (secours)", first.servedBy)
        assertEquals(listOf("generativelanguage.googleapis.com", "api.xiaomimimo.com"), calls.hosts)
        assertEquals("sk-mimo", calls.apiKeyHeaders.last())

        // Pendant la fenêtre annoncée (2 h), Gemini n'est plus appelé.
        now = 60 * 60_000L
        p.chat(ModelTier.DEEP, listOf(Msg.user("plan")), emptyList())
        assertEquals("api.xiaomimimo.com", calls.hosts.last())
        assertEquals("mimo-v2.6-pro", calls.models.last())
        assertEquals(3, calls.hosts.size)

        // Après l'heure de reprise, Gemini est retenté.
        now = 3 * 60 * 60_000L
        p.chat(ModelTier.MAIN, listOf(Msg.user("re")), emptyList())
        assertEquals("generativelanguage.googleapis.com", calls.hosts[3])
    }

    /** Gemini dont le modèle approfondi est refusé par le palier de la clé (Argon hors Google AI Pro). */
    private fun deepRefused(status: HttpStatusCode, body: String, calls: Calls): RoutingLlmProvider {
        val engine = MockEngine { request ->
            val model = Json.parseToJsonElement(String(request.body.toByteArray())).jsonObject["model"]!!.jsonPrimitive.content
            calls.hosts += request.url.host
            calls.models += model
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (model == "gemini-4-argon") respond(body, status, json) else respond(ok("réponse de $model"), HttpStatusCode.OK, json)
        }
        return RoutingLlmProvider(
            OpenAiCompatClient(HttpClient(engine)),
            config = { RoutingConfig(gemini, geminiModels.copy(deep = "gemini-4-argon"), mimo, mimoModels) },
        )
    }

    @Test
    fun `modele approfondi refuse, repli sur le principal sans bloquer Gemini`() = runBlocking {
        val calls = Calls()
        val p = deepRefused(HttpStatusCode.Forbidden, """{"error":{"code":403,"message":"Model not available on your plan","status":"PERMISSION_DENIED"}}""", calls)
        val r = p.chat(ModelTier.DEEP, listOf(Msg.user("plan")), emptyList())
        assertEquals(listOf("gemini-4-argon", "gemini-flash-latest"), calls.models)
        assertEquals("Gemini · gemini-flash-latest (repli : gemini-4-argon a échoué)", r.servedBy)
        assertFalse(r.fallback)
        assertEquals(null, p.primaryBlock.value)
        assertTrue(p.probe("gemini-4-argon").isFailure)
        assertTrue(p.probe("gemini-flash-latest").isSuccess)
    }

    @Test
    fun `quota propre au modele approfondi, Gemini reste utilisable`() = runBlocking {
        val calls = Calls()
        val zero = """{"error":{"code":429,"message":"Quota exceeded for metric: x, limit: 0, model: gemini-4-argon","status":"RESOURCE_EXHAUSTED"}}"""
        val p = deepRefused(HttpStatusCode.TooManyRequests, zero, calls)
        val r = p.chat(ModelTier.DEEP, listOf(Msg.user("briefing")), emptyList())
        assertEquals("gemini-flash-latest", calls.models.last())
        assertEquals("generativelanguage.googleapis.com", calls.hosts.last())
        assertFalse(r.fallback)
        assertEquals(null, p.primaryBlock.value)
    }

    /** Gemini dont le modèle approfondi ne répond pas (gemini-pro-latest bloqué 180 s le 14/10/2026). */
    private fun deepHangs(calls: Calls, requestTimeoutMs: Long?): RoutingLlmProvider {
        val engine = MockEngine { request ->
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (request.url.encodedPath.endsWith(":generateContent")) {
                calls.models += "natif"
                return@MockEngine respond("""{"modelVersion":"gemini-3.8-flash","candidates":[]}""", HttpStatusCode.OK, json)
            }
            val model = Json.parseToJsonElement(String(request.body.toByteArray())).jsonObject["model"]!!.jsonPrimitive.content
            calls.models += model
            if (model == "gemini-pro-latest") kotlinx.coroutines.delay(5_000)
            respond(ok("réponse de $model"), HttpStatusCode.OK, json)
        }
        val http = HttpClient(engine) {
            if (requestTimeoutMs != null) install(io.ktor.client.plugins.HttpTimeout) { requestTimeoutMillis = requestTimeoutMs }
        }
        return RoutingLlmProvider(OpenAiCompatClient(http), config = { RoutingConfig(gemini, geminiModels, mimo, mimoModels) }, deepTimeoutMs = 200)
    }

    @Test
    fun `modele approfondi sans reponse, repli sur le principal`() = runBlocking {
        val calls = Calls()
        val r = deepHangs(calls, requestTimeoutMs = 200).chat(ModelTier.DEEP, listOf(Msg.user("plan")), emptyList())
        assertEquals(listOf("gemini-pro-latest", "gemini-flash-latest"), calls.models)
        assertEquals("Gemini · gemini-flash-latest (repli : gemini-pro-latest a échoué)", r.servedBy)
    }

    @Test
    fun `le test d'un modele bloque s'arrete au delai et resout les alias`() = runBlocking {
        val calls = Calls()
        val p = deepHangs(calls, requestTimeoutMs = null)
        val stuck = p.probe("gemini-pro-latest", timeoutMs = 1_000)
        assertTrue(stuck.exceptionOrNull() is LlmTimeoutException)
        assertEquals("pas de réponse en 1 s", stuck.exceptionOrNull()!!.message)
        val alias = p.probe("gemini-flash-latest").getOrThrow()
        assertEquals("gemini-3.8-flash", alias.servedModel) // via modelVersion de l'API native
        assertEquals("natif", calls.models.last())
    }

    @Test
    fun `le test montre la premiere erreur sans la rejouer`() = runBlocking {
        val calls = Calls()
        val p = deepRefused(HttpStatusCode.ServiceUnavailable, """{"error":{"code":503,"message":"The model is overloaded.","status":"UNAVAILABLE"}}""", calls)
        val r = p.probe("gemini-4-argon")
        assertTrue(r.exceptionOrNull()!!.message!!.contains("HTTP 503"))
        assertEquals(listOf("gemini-4-argon"), calls.models) // un seul appel, pas trois
    }

    @Test
    fun `sans secours, l'erreur de quota remonte`() = runBlocking {
        val p = provider(geminiQuota = true, fallback = null, calls = Calls())
        try {
            p.chat(ModelTier.MAIN, listOf(Msg.user("salut")), emptyList())
            fail("quota attendu")
        } catch (e: LlmQuotaException) {
            assertTrue(e.message!!.startsWith("Quota Gemini épuisé"))
        }
    }

    /** Gemini : modèle léger inconnu (404), modèle principal en panne (503 à chaque essai) ; MiMo répond. */
    private fun lightRefusedMainDown(fallback: LlmEndpoint?, calls: Calls): RoutingLlmProvider {
        val engine = MockEngine { request ->
            val model = Json.parseToJsonElement(String(request.body.toByteArray())).jsonObject["model"]!!.jsonPrimitive.content
            calls.hosts += request.url.host
            calls.models += model
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                !request.url.host.startsWith("generativelanguage") -> respond(ok("réponse de ${request.url.host}"), HttpStatusCode.OK, json)
                model == geminiModels.light -> respond("""{"error":{"code":404,"message":"model not found"}}""", HttpStatusCode.NotFound, json)
                else -> respond("""{"error":{"message":"backend error"}}""", HttpStatusCode.ServiceUnavailable, json)
            }
        }
        return RoutingLlmProvider(OpenAiCompatClient(HttpClient(engine)), config = { RoutingConfig(gemini, geminiModels, fallback, mimoModels) }, clock = { 0L })
    }

    @Test
    fun `modele leger refuse puis principal en panne, bascule sur le secours`() = kotlinx.coroutines.test.runTest {
        val calls = Calls()
        val p = lightRefusedMainDown(mimo, calls)
        val r = p.chat(ModelTier.LIGHT, listOf(Msg.user("check-in")), emptyList())
        assertTrue(r.fallback)
        // Léger refusé une fois, principal essayé trois fois (503 persistant), puis le secours.
        assertEquals(listOf(geminiModels.light) + List(3) { geminiModels.main } + mimoModels.light, calls.models)
        assertEquals("api.xiaomimimo.com", calls.hosts.last())
        // Panne : Gemini mis de côté quelques minutes, pas une heure.
        assertEquals(RoutingLlmProvider.OUTAGE_BLOCK_MS, p.primaryBlock.value!!.until)
    }

    @Test
    fun `modele leger refuse puis principal en panne, sans secours l'erreur remonte sans bloquer`() = kotlinx.coroutines.test.runTest {
        val calls = Calls()
        val p = lightRefusedMainDown(null, calls)
        try {
            p.chat(ModelTier.LIGHT, listOf(Msg.user("check-in")), emptyList())
            fail("attendu : LlmServerException")
        } catch (e: LlmServerException) {
            assertEquals(503, e.status)
        }
        assertEquals(null, p.primaryBlock.value)
    }

    @Test
    fun `sans accord d'envoi des donnees, aucun appel ne part`() = runBlocking {
        val calls = Calls()
        val engine = MockEngine { request ->
            calls.hosts += request.url.host
            respond(ok("ne doit pas partir"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val p = RoutingLlmProvider(
            OpenAiCompatClient(HttpClient(engine)),
            config = { RoutingConfig(gemini, geminiModels, mimo, mimoModels, consent = false) },
        )
        try {
            p.chat(ModelTier.MAIN, listOf(Msg.user("bonjour")), emptyList())
            fail("attendu : refus faute d'accord")
        } catch (e: LlmException) {
            assertEquals(RoutingLlmProvider.CONSENT_MISSING, e.message)
        }
        // Ni le fournisseur principal ni le secours n'ont été contactés.
        assertEquals(emptyList<String>(), calls.hosts)
        assertEquals(null, p.primaryBlock.value)
    }

    @Test
    fun `une cle Token Plan est refusee`() {
        assertTrue(RoutingLlmProvider.isForbiddenKey("tp-abc123"))
        assertFalse(RoutingLlmProvider.isForbiddenKey("sk-abc123"))
        assertFalse(RoutingLlmProvider.isForbiddenKey("tp-abc123", allowTokenPlan = true)) // autorisation de test explicite
    }
}
