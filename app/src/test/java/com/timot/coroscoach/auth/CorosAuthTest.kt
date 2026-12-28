package com.timot.coroscoach.auth

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Session COROS : PKCE, state, renouvellement, révocation et déconnexion, contre un faux serveur OAuth. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CorosAuthTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val auth get() = app.container.corosAuth
    private val coros get() = app.coros

    @Test
    fun `PKCE S256 conforme a la RFC 7636 et state verifie`() {
        // Vecteur de l'annexe B de la RFC 7636.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", CorosAuth.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        assertEquals(43, CorosAuth.randomUrlSafe(32).length)
        assertEquals("code-1", CorosAuth.authorizationCode(mapOf("state" to "s1", "code" to "code-1"), "s1"))
        listOf(
            mapOf("state" to "autre", "code" to "code-1"), // réponse à une autre requête
            mapOf("state" to "s1"), // code absent
            mapOf("state" to "s1", "error" to "access_denied"), // refus de l'athlète
        ).forEach { params ->
            try {
                CorosAuth.authorizationCode(params, "s1")
                fail("retour refusé attendu : $params")
            } catch (e: IllegalStateException) {
                // attendu
            }
        }
    }

    @Test
    fun `jeton valide, aucun appel reseau`() = runBlocking {
        app.connectCoros()
        assertEquals("at-old", auth.accessToken())
        assertTrue(coros.log.isEmpty())
    }

    @Test
    fun `jeton expire, renouvele une fois et refresh token garde`() = runBlocking {
        app.connectCoros(validForMs = -1)
        coros.onToken = { form ->
            assertEquals("rt-1", form["refresh_token"])
            Reply.Text("""{"access_token":"at-2","expires_in":3600}""")
        }
        assertEquals("at-2", auth.accessToken())
        assertEquals("at-2", auth.accessToken())
        assertEquals(1, coros.count("token:refresh_token"))
        // COROS n'a pas renvoyé de nouveau refresh token : l'ancien reste utilisable.
        assertEquals("rt-1", app.storedTokens()!!.refreshToken)
    }

    @Test
    fun `refus invalid_grant, session effacee et marquee revoquee`() = runBlocking {
        app.connectCoros(validForMs = -1)
        coros.onToken = { Reply.Status(400, """{"error":"invalid_grant"}""") }
        try {
            auth.accessToken()
            fail("session révoquée attendue")
        } catch (e: NotAuthenticatedException) {
            // attendu
        }
        assertFalse(auth.hasSession())
        assertTrue(auth.wasRevoked())
        assertEquals(CorosAuthState.Disconnected, auth.state.value)
    }

    @Test
    fun `429 ou panne passagere, session gardee`() = runBlocking {
        app.connectCoros(validForMs = -1)
        coros.onToken = { Reply.Status(429, """{"error":"too_many_requests"}""") }
        try {
            auth.accessToken()
            fail("erreur passagère attendue")
        } catch (e: IOException) {
            // attendu : la tâche réessaiera
        }
        assertTrue(auth.hasSession())
        assertFalse(auth.wasRevoked())
    }

    @Test
    fun `sans refresh token, session expiree sans appel reseau`() = runBlocking {
        app.connectCoros(refreshToken = null, validForMs = -1)
        try {
            auth.accessToken()
            fail("session expirée attendue")
        } catch (e: NotAuthenticatedException) {
            // attendu
        }
        assertFalse(auth.hasSession())
        assertTrue(coros.log.isEmpty())
    }

    @Test
    fun `401 simultanes sur le meme jeton, un seul renouvellement`() = runBlocking(Dispatchers.IO) {
        app.connectCoros()
        val calls = AtomicInteger()
        val bothWaiting = CompletableDeferred<Unit>()
        coros.onToken = {
            Reply.Text("""{"access_token":"at-${calls.incrementAndGet() + 1}","expires_in":3600}""")
        }
        val tokens = (1..2).map {
            async {
                if (it == 2) bothWaiting.complete(Unit) else withTimeout(5_000) { bothWaiting.await() }
                auth.accessToken(forceRefresh = true, staleToken = "at-old")
            }
        }.awaitAll()
        assertEquals(listOf("at-2", "at-2"), tokens)
        assertEquals(1, coros.count("token:refresh_token"))
    }

    @Test
    fun `deconnexion, jetons effaces puis revoques chez COROS`() = runBlocking {
        app.connectCoros()
        auth.logout()
        assertNull(app.storedTokens())
        assertFalse(auth.wasRevoked())
        assertEquals(listOf("revoke:refresh_token", "revoke:access_token"), coros.log.toList())
    }

    /** Intent lancé par la connexion (page COROS dans un Custom Tab), attendu au plus 10 s. */
    private fun started(activity: android.app.Activity): android.content.Intent {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(activity).nextStartedActivity?.let { return it }
            Thread.sleep(20)
        }
        error("page de connexion COROS jamais ouverte")
    }

    @Test(timeout = 40_000)
    fun `deux connexions de suite, seule la seconde compte`() = runBlocking {
        app.connectCoros()
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        auth.startLogin(activity)
        val first = started(activity).data!!
        auth.startLogin(activity)
        val second = started(activity).data!!
        val state = second.getQueryParameter("state")!!
        assertFalse(state == first.getQueryParameter("state"))
        // Retour de COROS pour la seconde connexion, sur son port loopback.
        val redirect = java.net.URI(second.getQueryParameter("redirect_uri")!!)
        java.net.Socket(redirect.host, redirect.port).use { socket ->
            socket.getOutputStream().write("GET ${redirect.rawPath}?code=c2&state=$state HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readText()
        }
        withTimeout(10_000) { auth.state.first { it == CorosAuthState.Connected } }
        assertEquals(1, coros.count("token:authorization_code"))
    }

    @Test(timeout = 20_000)
    fun `deconnexion pendant un renouvellement - jetons jamais reenregistres`() = runBlocking {
        app.connectCoros(validForMs = -1)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coros.onToken = {
            started.complete(Unit)
            release.await()
            Reply.Text("""{"access_token":"at-new","refresh_token":"rt-new","expires_in":3600}""")
        }
        val renewal = async(Dispatchers.IO) { runCatching { auth.accessToken() } }
        withTimeout(5_000) { started.await() }
        auth.logout()
        release.complete(Unit)
        assertTrue(renewal.await().isFailure)
        assertNull(app.storedTokens())
        assertFalse(auth.hasSession())
    }

    @Test
    fun `adresses OAuth hors de COROS ou sans https refusees`() {
        fun meta(token: String) = CorosAuth.ServerMetadata("https://mcpeu.coros.com/oauth2/authorize", token)
        CorosAuth.checkEndpoints(meta("https://mcpeu.coros.com/oauth2/token"))
        listOf(
            "http://mcpeu.coros.com/oauth2/token",
            "https://evil.example/token",
            "https://mcpeu.coros.com.evil.example/token",
            "https://evilcoros.com/token",
            "https://mcpeu.coros.com@evil.example/token",
            "pas une url",
        ).forEach { assertTrue(it, runCatching { CorosAuth.checkEndpoints(meta(it)) }.isFailure) }
    }

    @Test(timeout = 20_000)
    fun `redirection des metadonnees jamais suivie`() = runBlocking {
        app.connectCoros(validForMs = -1)
        coros.metadataRedirect = "https://mcpus.coros.com/.well-known/oauth-authorization-server"
        assertTrue(runCatching { auth.accessToken() }.isFailure)
        assertEquals(0, coros.count("token:refresh_token"))
        assertEquals("rt-1", app.storedTokens()!!.refreshToken)
    }
}
