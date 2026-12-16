package com.timot.coroscoach.llm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LlmUrlTest {
    @Test
    fun `urls des fournisseurs connus acceptees`() {
        assertNull(LlmUrl.problem("https://generativelanguage.googleapis.com/v1beta/openai/"))
        assertNull(LlmUrl.problem(" https://api.xiaomimimo.com/v1 "))
        assertNull(LlmUrl.problem("https://token-plan-ams.xiaomimimo.com/v1"))
    }

    @Test
    fun `urls refusees`() {
        listOf(
            "",
            "http://generativelanguage.googleapis.com/v1beta/openai/",
            "generativelanguage.googleapis.com/v1beta/openai/",
            "https:///v1",
            "https://user:pass@api.example.com/v1",
            "https://api.example.com/v1?key=x",
            "https://api.example.com/v1#x",
            "https://api example.com/v1",
        ).forEach { assertNotNull(it, LlmUrl.problem(it)) }
    }

    @Test
    fun `fournisseur reconnu a l'hote, pas a une sous-chaine`() {
        assertTrue(LlmUrl.isGemini("https://GenerativeLanguage.googleapis.com/v1beta/openai/"))
        assertFalse(LlmUrl.isGemini("https://autre.example/generativelanguage.googleapis.com/"))
        assertFalse(LlmUrl.isGemini("https://generativelanguage.googleapis.com@autre.example/"))
        assertFalse(LlmUrl.isGemini("https://generativelanguage.googleapis.com.autre.example/"))
        assertFalse(LlmUrl.isGemini("http://generativelanguage.googleapis.com/v1beta/openai/"))
        assertTrue(LlmUrl.isMimo("https://api.xiaomimimo.com/v1"))
        assertTrue(LlmUrl.isMimo("https://xiaomimimo.com/v1"))
        assertFalse(LlmUrl.isMimo("https://notxiaomimimo.com/v1"))
        assertFalse(LlmUrl.isMimo("https://xiaomimimo.com.autre.example/v1"))
    }

    @Test
    fun `url invalide - aucune requete ne part`() = runBlocking {
        var requests = 0
        val client = OpenAiCompatClient(HttpClient(MockEngine { requests++; respond("") }))
        try {
            client.listModels(LlmEndpoint("LLM", "http://api.example.com/v1", "secret"))
            fail("URL en clair acceptée")
        } catch (e: LlmException) {
            assertTrue(e.message!!.contains("https://"))
        }
        assertEquals(0, requests)
    }

    @Test
    fun `en-tete api-key reserve a MiMo`() = runBlocking {
        val apiKeys = mutableListOf<String?>()
        val client = OpenAiCompatClient(HttpClient(MockEngine { request -> apiKeys += request.headers["api-key"]; respond("""{"data":[]}""") }))
        client.listModels(LlmEndpoint("MiMo", "https://api.xiaomimimo.com/v1", "sk-mimo"))
        client.listModels(LlmEndpoint("LLM", "https://api.example.com/v1", "sk-autre"))
        assertEquals(listOf("sk-mimo", null), apiKeys)
    }
}
