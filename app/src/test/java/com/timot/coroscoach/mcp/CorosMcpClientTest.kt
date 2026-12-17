package com.timot.coroscoach.mcp

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Client MCP contre un faux serveur COROS : jamais de rejeu d'une écriture qui a pu être appliquée. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CorosMcpClientTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val mcp get() = app.container.mcp
    private val coros get() = app.coros
    private val write = "createScheduledWorkout"
    private val args = JsonObject(emptyMap())

    @Test
    fun `ecriture sans reponse, issue inconnue et aucun rejeu`() = runBlocking {
        app.connectCoros()
        coros.onTool = { _, _ -> Reply.Fail(SocketTimeoutException("timeout")) }
        try {
            mcp.callTool(write, args, idempotent = false)
            fail("issue inconnue attendue")
        } catch (e: UncertainWriteException) {
            // attendu : la séance a pu être créée, l'athlète vérifie avant de réessayer
        }
        assertEquals(1, coros.count("tools/call:$write"))
    }

    @Test
    fun `ecriture refusee avant traitement, erreur simple sans rejeu`() = runBlocking {
        app.connectCoros()
        coros.onTool = { _, _ -> Reply.Status(400, """{"error":"bad request"}""") }
        try {
            mcp.callTool(write, args, idempotent = false)
            fail("refus attendu")
        } catch (e: UncertainWriteException) {
            fail("un refus HTTP 400 n'est pas une issue inconnue")
        } catch (e: Exception) {
            assertTrue(CorosMcpClient.notApplied(e))
        }
        assertEquals(1, coros.count("tools/call:$write"))
    }

    @Test
    fun `ecriture refusee en 401, jeton renouvele et un seul nouvel essai`() = runBlocking {
        app.connectCoros()
        coros.onTool = { _, bearer -> if (bearer == "at-old") Reply.Status(401) else Reply.Text("created") }
        val outcome = mcp.callTool(write, args, idempotent = false)
        assertEquals("created", outcome.text)
        assertFalse(outcome.isError)
        assertEquals(2, coros.count("tools/call:$write"))
        assertEquals(1, coros.count("token:refresh_token"))
    }

    @Test
    fun `requete jamais partie, rejouee meme en ecriture`() = runBlocking {
        app.connectCoros()
        val attempts = AtomicInteger()
        coros.onTool = { _, _ -> if (attempts.incrementAndGet() == 1) Reply.Fail(ConnectException("réseau coupé")) else Reply.Text("created") }
        assertEquals("created", mcp.callTool(write, args, idempotent = false).text)
        assertEquals(2, coros.count("tools/call:$write"))
    }

    @Test
    fun `lectures paralleles en 401, un seul renouvellement`() = runBlocking(Dispatchers.IO) {
        app.connectCoros()
        val stale = AtomicInteger()
        val bothRefused = CompletableDeferred<Unit>()
        coros.onTool = { _, bearer ->
            if (bearer == "at-old") {
                // Les deux appels reçoivent le 401 avant tout renouvellement.
                if (stale.incrementAndGet() >= 2) bothRefused.complete(Unit)
                withTimeout(5_000) { bothRefused.await() }
                Reply.Status(401)
            } else {
                Reply.Text("ok")
            }
        }
        val outcomes = listOf("querySleepData", "querySleepHrv").map { name -> async { mcp.callTool(name, args) } }.awaitAll()
        assertEquals(listOf("ok", "ok"), outcomes.map { it.text })
        assertEquals(1, coros.count("token:refresh_token"))
    }

    @Test
    fun `outil renomme pendant que l'app tourne - liste relue apres le refus`() = runBlocking {
        app.connectCoros()
        coros.tools = listOf("queryRecoveryStatus")
        assertEquals(listOf("queryRecoveryStatus"), mcp.listTools().map { it.name })
        coros.tools = listOf("queryEvoLab")
        // Liste gardée en mémoire : l'ancien nom est encore appelé, COROS le refuse.
        assertEquals(listOf("queryRecoveryStatus"), mcp.listTools().map { it.name })
        coros.onTool = { name, _ -> Reply.RpcError(-32602, "Unknown tool: $name") }
        try {
            mcp.callTool("queryRecoveryStatus", args)
            fail("outil inconnu attendu")
        } catch (e: Exception) {
            assertTrue(e.toString(), e.message!!.contains("Unknown tool"))
        }
        assertEquals(listOf("queryEvoLab"), mcp.listTools().map { it.name })
        assertEquals(2, coros.count("tools/list"))
    }

    @Test
    fun `refus de COROS rendu comme erreur d'outil`() = runBlocking {
        app.connectCoros()
        coros.onTool = { _, _ -> Reply.Text("Service temporarily unavailable", isError = true) }
        val outcome = mcp.callTool("querySleepData", args)
        assertTrue(outcome.isError)
        assertEquals("Service temporarily unavailable", outcome.text)
    }
}
