package com.timot.coroscoach.auth

import com.timot.coroscoach.BuildConfig
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder

/**
 * Mini-serveur HTTP éphémère sur 127.0.0.1 qui reçoit la redirection OAuth (RFC 8252 §7.3).
 * COROS refuse les schémas d'URI d'app (`com.timot…:/`) mais accepte les redirections loopback.
 */
class LoopbackReceiver private constructor(private val server: ServerSocket) : Closeable {

    val redirectUri: String get() = uriFor(server.localPort)

    /**
     * Attend `/callback?...` dont les paramètres satisfont [accept] (le `state` de la requête) et les renvoie. Les autres
     * requêtes (favicon…) reçoivent un 404, un retour qui ne répond pas à la requête (autre app, ancienne connexion) un
     * 400, et l'attente continue jusqu'au délai. Annulation (connexion relancée, écran quitté) : le socket est fermé
     * aussitôt, ce qui débloque accept() et libère le port.
     */
    suspend fun awaitCallback(
        timeoutMs: Long,
        readTimeoutMs: Long = READ_TIMEOUT_MS,
        accept: (Map<String, String>) -> Boolean = { true },
    ): Map<String, String> = coroutineScope {
        val closer = launch {
            try {
                awaitCancellation()
            } finally {
                close()
            }
        }
        try {
            accept(timeoutMs, readTimeoutMs, accept)
        } catch (e: SocketException) {
            // Socket fermé par l'annulation : c'est l'annulation qui remonte, pas l'erreur de socket.
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            closer.cancel()
        }
    }

    private suspend fun accept(timeoutMs: Long, readTimeoutMs: Long, matches: (Map<String, String>) -> Boolean): Map<String, String> = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var result: Map<String, String>? = null
        while (result == null) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw SocketTimeoutException("Délai de connexion COROS dépassé")
            server.soTimeout = remaining.toInt()
            server.accept().use { socket ->
                // Une connexion muette (autre app, scan de ports) ne bloque pas l'attente de la vraie redirection.
                socket.soTimeout = minOf(remaining, readTimeoutMs).toInt()
                val requestLine = runCatchingCancellable { requestLine(socket.getInputStream().buffered()) }.getOrNull()
                    ?: return@use
                val target = requestLine.split(' ').getOrNull(1).orEmpty()
                val out = socket.getOutputStream()
                val params = if (target.substringBefore('?') == PATH) parseQuery(target.substringAfter('?', "")) else null
                if (params != null && matches(params)) {
                    val ok = params.containsKey("code")
                    out.write(response(200, if (ok) SUCCESS_HTML else failureHtml(params["error"].orEmpty())))
                    result = params
                } else if (params != null) {
                    out.write(response(400, "Ignored"))
                } else {
                    out.write(response(404, "Not found"))
                }
                out.flush()
            }
        }
        result
    }

    override fun close() {
        runCatching { server.close() }
    }

    companion object {
        private const val PATH = "/callback"

        /** Taille maximale de la ligne de requête lue : une connexion qui envoie plus est ignorée. */
        internal const val MAX_REQUEST_LINE = 8 * 1024

        /** Première ligne de la requête HTTP, sans fin de ligne ; null si rien n'est reçu ou au-delà de [max] octets. */
        internal fun requestLine(input: java.io.InputStream, max: Int = MAX_REQUEST_LINE): String? {
            val bytes = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (bytes.size() > 0) bytes.toString(Charsets.UTF_8.name()) else null
                if (b == '\n'.code) return bytes.toString(Charsets.UTF_8.name()).removeSuffix("\r")
                if (bytes.size() >= max) return null
                bytes.write(b)
            }
        }
        private const val READ_TIMEOUT_MS = 5_000L
        val PORTS = listOf(8765, 8766, 8767)
        val REDIRECT_URIS = PORTS.map(::uriFor)

        private fun uriFor(port: Int) = "http://127.0.0.1:$port$PATH"

        fun open(): LoopbackReceiver {
            val loopback = InetAddress.getByName("127.0.0.1")
            val server = PORTS.firstNotNullOfOrNull { port -> runCatching { ServerSocket(port, 4, loopback) }.getOrNull() }
                ?: error("Aucun port local disponible (${PORTS.joinToString()}) pour la connexion COROS")
            return LoopbackReceiver(server)
        }

        /** Paramètres de la requête ; un encodage invalide (« %zz ») est ignoré, il n'interrompt pas l'attente. */
        internal fun parseQuery(query: String): Map<String, String> =
            query.split('&').filter { it.isNotEmpty() }.mapNotNull { pair ->
                runCatching {
                    URLDecoder.decode(pair.substringBefore('='), "UTF-8") to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                }.getOrNull()
            }.toMap()

        private fun response(status: Int, body: String): ByteArray {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val reason = when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                else -> "Not Found"
            }
            val head = "HTTP/1.1 $status $reason\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            return head.toByteArray(Charsets.US_ASCII) + bytes
        }

        private val RETURN_URI = "${BuildConfig.APPLICATION_ID}://done"

        private val SUCCESS_HTML = page(
            "COROS connecté ✓",
            "Tu peux revenir dans l'app KINÉTIQ.",
        )

        private fun failureHtml(error: String) =
            page("Connexion refusée", "COROS a répondu : ${escapeHtml(error.take(200)).ifBlank { "erreur inconnue" }}. Reviens dans l'app pour réessayer.")

        /** Le paramètre `error` vient de l'URL : jamais interprété comme du HTML ou du script. */
        internal fun escapeHtml(text: String): String = buildString {
            text.forEach { c ->
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(c)
                }
            }
        }

        private fun page(title: String, text: String) = """
            <!doctype html><html lang="fr"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title>
            <style>body{font-family:sans-serif;padding:32px;text-align:center}a{display:inline-block;margin-top:24px;padding:14px 24px;
            background:#E8541E;color:#fff;border-radius:24px;text-decoration:none;font-size:18px}</style></head>
            <body><h1>$title</h1><p>$text</p><a href="$RETURN_URI">Revenir à l'app</a>
            <script>setTimeout(function(){location.href='$RETURN_URI'},400)</script></body></html>
        """.trimIndent()
    }
}
