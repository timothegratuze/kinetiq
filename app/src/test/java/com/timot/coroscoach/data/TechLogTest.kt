package com.timot.coroscoach.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.auth.NotAuthenticatedException
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.mcp.CorosUnavailableException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Journal technique : causes distinguables, jamais de jeton ni de clé. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TechLogTest {
    @Test
    fun `delai depasse, reseau, authentification et refus COROS se distinguent`() {
        assertEquals("IOException: lecture interrompue ← SocketTimeoutException: timeout", TechLog.describe(IOException("lecture interrompue", SocketTimeoutException("timeout"))))
        assertTrue(TechLog.describe(UnknownHostException("mcpeu.coros.com")).startsWith("UnknownHostException"))
        assertTrue(TechLog.describe(NotAuthenticatedException("Session COROS révoquée")).startsWith("NotAuthenticatedException"))
        assertTrue(TechLog.describe(CorosUnavailableException("Editable via MCP: no")).startsWith("CorosUnavailableException"))
    }

    @Test
    fun `aucun jeton ni cle dans le journal`() = runBlocking {
        val secrets = listOf(
            "Authorization: Bearer abc.DEF-123_ghi",
            "jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.c2lnbmF0dXJl",
            "refresh_token=rt_9f8e7d6c5b4a&client_id=cap",
            "{\"access_token\": \"at-123456789\", \"expires_in\": 3600}",
            "clé sk-abcdef1234567890 ou tp-zyxwvu9876543210",
            "AIzaSyA1234567890abcdefghijklmnopqrstu",
        )
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
        val log = TechLog(db)
        secrets.forEach { log.note("Test", "erreur", it) }
        val stored = db.runLog().observeRecent(20).first().joinToString("\n") { it.detail.orEmpty() }
        listOf("abc.DEF-123_ghi", "eyJhbGciOiJIUzI1NiJ9", "rt_9f8e7d6c5b4a", "at-123456789", "abcdef1234567890", "zyxwvu9876543210", "AIzaSyA123").forEach {
            assertFalse("$it ne doit pas être journalisé :\n$stored", stored.contains(it))
        }
        // Le reste du message reste lisible.
        assertTrue(stored.contains("client_id=cap") && stored.contains("expires_in"))
        db.close()
    }

    @Test
    fun `cles en camelCase, en-tete api-key et parametres d'URL masques, codes d'erreur lisibles`() {
        val text = TechLog.redact("""api-key: abcd1234 {"refreshToken":"rt-secret"} password=motdepasse https://x/cb?code=c0de&state=et4t&key=k3y""")
        listOf("abcd1234", "rt-secret", "motdepasse", "c0de", "et4t", "k3y").forEach { org.junit.Assert.assertFalse(text, it in text) }
        org.junit.Assert.assertEquals("HTTP code: 429, state = open", TechLog.redact("HTTP code: 429, state = open"))
    }
}
