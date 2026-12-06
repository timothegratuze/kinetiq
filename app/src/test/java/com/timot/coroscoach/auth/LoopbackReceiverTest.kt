package com.timot.coroscoach.auth

import com.timot.coroscoach.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket
import java.net.URI

class LoopbackReceiverTest {

    private fun get(url: String): String {
        val uri = URI(url)
        Socket(uri.host, uri.port).use { socket ->
            socket.getOutputStream().write("GET ${uri.rawPath}${uri.rawQuery?.let { "?$it" } ?: ""} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            return socket.getInputStream().bufferedReader().readText()
        }
    }

    @Test(timeout = 20_000)
    fun `recoit le code apres une requete parasite`() = runBlocking {
        LoopbackReceiver.open().use { receiver ->
            assertTrue(receiver.redirectUri in LoopbackReceiver.REDIRECT_URIS)
            val result = async(Dispatchers.IO) { receiver.awaitCallback(10_000) }
            val base = receiver.redirectUri.substringBeforeLast("/callback")
            val notFound = get("$base/favicon.ico")
            val ok = get("${receiver.redirectUri}?code=abc%2B1&state=xyz")
            assertTrue(notFound.startsWith("HTTP/1.1 404"))
            assertTrue(ok.startsWith("HTTP/1.1 200"))
            assertTrue(ok.contains("${BuildConfig.APPLICATION_ID}://done"))
            assertEquals(mapOf("code" to "abc+1", "state" to "xyz"), result.await())
        }
    }

    @Test(timeout = 20_000)
    fun `retour au mauvais state ignore, l'attente continue jusqu'au bon`() = runBlocking {
        LoopbackReceiver.open().use { receiver ->
            val result = async(Dispatchers.IO) { receiver.awaitCallback(10_000) { it["state"] == "s1" } }
            // Une autre app envoie un refus sans le bon state : ignoré.
            val forged = get("${receiver.redirectUri}?error=access_denied&state=x")
            val ok = get("${receiver.redirectUri}?code=c1&state=s1")
            assertTrue(forged.startsWith("HTTP/1.1 400"))
            assertTrue(ok.startsWith("HTTP/1.1 200"))
            assertEquals(mapOf("code" to "c1", "state" to "s1"), result.await())
        }
    }

    @Test(timeout = 20_000)
    fun `une connexion muette ne bloque pas la vraie redirection`() = runBlocking {
        LoopbackReceiver.open().use { receiver ->
            val result = async(Dispatchers.IO) { receiver.awaitCallback(10_000, readTimeoutMs = 300) }
            val uri = URI(receiver.redirectUri)
            Socket(uri.host, uri.port).use {
                // Rien n'est envoyé : la lecture abandonne après 300 ms et le serveur attend la suite.
                val ok = get("${receiver.redirectUri}?code=c1&state=s1")
                assertTrue(ok.startsWith("HTTP/1.1 200"))
            }
            assertEquals("c1", result.await()["code"])
        }
    }

    @Test(timeout = 20_000)
    fun `connexion relancee, l'attente annulee libere le port aussitot`() = runBlocking {
        val first = LoopbackReceiver.open()
        val port = URI(first.redirectUri).port
        val waiting = launch(Dispatchers.IO) { first.use { it.awaitCallback(600_000) } }
        delay(200)
        // Sans fermeture du socket, accept() resterait bloqué jusqu'au délai de 10 min.
        withTimeout(5_000) { waiting.cancelAndJoin() }
        LoopbackReceiver.open().use { second -> assertEquals(port, URI(second.redirectUri).port) }
    }

    @Test
    fun `ligne de requete bornee - fin de ligne retiree, au-dela de 8 Ko ignoree`() {
        fun line(text: String) = LoopbackReceiver.requestLine(text.byteInputStream())
        assertEquals("GET /callback?code=c1 HTTP/1.1", line("GET /callback?code=c1 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"))
        assertEquals("GET /x", line("GET /x"))
        assertEquals(null, line(""))
        assertEquals(null, line("a".repeat(LoopbackReceiver.MAX_REQUEST_LINE + 1) + "\r\n"))
        assertEquals(LoopbackReceiver.MAX_REQUEST_LINE, line("a".repeat(LoopbackReceiver.MAX_REQUEST_LINE) + "\n")!!.length)
    }

    @Test
    fun `le motif d'erreur de COROS est echappe`() {
        assertEquals("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;", LoopbackReceiver.escapeHtml("<script>alert('x')</script> & \""))
    }

    @Test
    fun `parse les parametres encodes`() {
        assertEquals(
            mapOf("error" to "access_denied", "error_description" to "refus utilisateur"),
            LoopbackReceiver.parseQuery("error=access_denied&error_description=refus%20utilisateur"),
        )
    }

    @Test
    fun `parametres mal encodes ignores, sans interrompre l'attente`() {
        assertEquals(mapOf("code" to "c1", "state" to "s 1"), LoopbackReceiver.parseQuery("bad=%zz&code=c1&state=s%201"))
    }
}
