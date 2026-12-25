package com.timot.coroscoach.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Transport du MCP COROS : une connexion réutilisée qui tombe après l'envoi d'une écriture. OkHttp, réglé par défaut,
 * renvoie seul la requête sur une nouvelle connexion (séance créée deux fois) ; le transport de l'app ne le fait pas.
 */
class TransportRetryTest {
    private val server = DroppingServer(drop = WRITE)

    @After
    fun tearDown() = server.close()

    /** Une lecture qui laisse la connexion dans le pool, puis l'écriture, sur cette même connexion. */
    private suspend fun readThenWrite(engine: HttpClientEngine): String = HttpClient(engine).use { client ->
        client.post(server.url) { contentType(ContentType.Application.Json); setBody(READ) }.bodyAsText()
        client.post(server.url) { contentType(ContentType.Application.Json); setBody(WRITE) }.bodyAsText()
    }

    @Test
    fun `okhttp par defaut renvoie seul l'ecriture`() = runBlocking {
        assertEquals(OK, readThenWrite(OkHttp.create()))
        assertEquals(2, server.received.count { it == WRITE })
    }

    @Test
    fun `transport de l'app, ecriture envoyee une seule fois`() = runBlocking {
        try {
            readThenWrite(CorosMcpClient.transportEngine())
            fail("connexion tombée attendue")
        } catch (e: IOException) {
            // Réponse jamais reçue : issue inconnue pour l'app, pas un refus.
            assertEquals(false, CorosMcpClient.notApplied(e))
        }
        assertEquals(1, server.received.count { it == WRITE })
    }

    /** Serveur HTTP/1.1 minimal (connexions gardées ouvertes) qui coupe sans répondre la première requête de corps [drop]. */
    private class DroppingServer(private val drop: String) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val dropped = AtomicBoolean(false)
        val received = CopyOnWriteArrayList<String>()
        val url = "http://127.0.0.1:${socket.localPort}/mcp"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { serve(client) }
                }
            }
        }

        private fun serve(client: Socket): Unit = client.use {
            val input = it.getInputStream().buffered()
            val output = it.getOutputStream()
            while (true) {
                val length = headers(input)?.get("content-length")?.toInt() ?: return
                val body = String(input.readNBytes(length))
                received += body
                if (body == drop && dropped.compareAndSet(false, true)) return
                output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${OK.length}\r\n\r\n$OK".toByteArray())
                output.flush()
            }
        }

        /** En-têtes d'une requête (noms en minuscules) ; null quand le client ferme la connexion. */
        private fun headers(input: InputStream): Map<String, String>? {
            val lines = generateSequence { line(input) }.takeWhile { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) return null
            return lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        }

        private fun line(input: InputStream): String? {
            val bytes = StringBuilder()
            while (true) {
                val b = input.read()
                if (b == -1) return if (bytes.isEmpty()) null else bytes.toString()
                if (b == '\n'.code) return bytes.toString().trimEnd('\r')
                bytes.append(b.toChar())
            }
        }

        override fun close() = socket.close()
    }

    private companion object {
        const val READ = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
        const val WRITE = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"createScheduledWorkout"}}"""
        const val OK = """{"jsonrpc":"2.0","id":2,"result":{}}"""
    }
}
