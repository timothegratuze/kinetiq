package com.timot.coroscoach.mcp

import com.timot.coroscoach.BuildConfig
import com.timot.coroscoach.auth.CorosAuth
import com.timot.coroscoach.data.SettingsRepository
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.isConnectivityFailure
import com.timot.coroscoach.data.retryWhileOffline
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpHeaders
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.McpException
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.RPCError
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

data class ToolOutcome(val text: String, val isError: Boolean)

/** COROS a répondu par une erreur (ou ses outils manquent) : une panne, à ne pas confondre avec « pas de données ». */
class CorosUnavailableException(cause: String) : Exception(cause)

/** Écriture partie vers COROS sans réponse (délai dépassé, coupure) : elle a pu être appliquée. */
class UncertainWriteException(cause: Throwable) : Exception(cause.message ?: cause.javaClass.simpleName, cause)

/** Accès aux outils COROS via le serveur MCP officiel (Streamable HTTP + bearer OAuth). */
class CorosMcpClient(
    private val auth: CorosAuth,
    private val settings: SettingsRepository,
    /** Erreurs et refus de COROS, d'où qu'ils viennent (écran, tâche, coach). */
    private val log: TechLog? = null,
    /** Tests : faux serveur COROS. */
    engine: HttpClientEngine? = null,
    /** Pause avant le nouvel essai d'une lecture en échec, selon l'erreur. */
    private val retryDelayMs: (Throwable) -> Long = { defaultRetryDelayMs(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val http = HttpClient(engine ?: transportEngine()) {
        // Une redirection emmènerait clé ou jeton vers un autre hôte : jamais suivie, elle remonte en erreur.
        followRedirects = false
        install(SSE)
        install(HttpTimeout) {
            requestTimeoutMillis = 120_000
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 120_000
        }
    }

    /** Jeton envoyé par le transport, relu à chaque requête : un renouvellement sert aussitôt à toutes les sessions. */
    @Volatile
    private var bearer: String? = null

    private val sessions = SharedSession(
        open = {
            bearer = auth.accessToken()
            val transport = StreamableHttpClientTransport(
                client = http,
                url = settings.current().corosMcpUrl,
                requestBuilder = { bearer?.let { headers.append(HttpHeaders.Authorization, "Bearer $it") } },
            )
            Client(Implementation(name = "coros-coach-android", version = BuildConfig.VERSION_NAME)).also { it.connect(transport) }
        },
        close = { it.close() },
    )
    private data class ToolList(val at: Long, val tools: List<Tool>)

    /** Lu et écrit par plusieurs coroutines : une liste périmée au pire, jamais une lecture incohérente. */
    @Volatile
    private var toolsCache: ToolList? = null

    /** Outils dont l'absence est déjà au journal (une fois par lancement de l'app). */
    private val missing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** COROS n'annonce plus un outil dont l'app se sert : au journal, sinon la donnée disparaît sans explication. */
    suspend fun noteMissing(name: String) {
        if (missing.add(name)) log?.note(LOG_TASK, "absent", "COROS n'a plus l'outil $name : donnée non lue")
    }

    /**
     * Outils annoncés par COROS, gardés [TOOLS_TTL_MS] : COROS peut en renommer pendant que l'app tourne (17/12/2026,
     * 7 outils retirés dans la nuit, 4 lectures du check-in refusées).
     */
    suspend fun listTools(refresh: Boolean = false): List<Tool> {
        if (!refresh) toolsCache?.takeIf { clock() - it.at < TOOLS_TTL_MS }?.let { return it.tools }
        val tools = withSession(retry = true) { c ->
            val all = mutableListOf<Tool>()
            var cursor: String? = null
            do {
                val page = c.listTools(ListToolsRequest(cursor?.let { PaginatedRequestParams(cursor = it) }))
                all += page.tools
                cursor = page.nextCursor
            } while (cursor != null)
            all
        }
        toolsCache = ToolList(clock(), tools)
        return tools
    }

    /**
     * Appelle un outil COROS. [idempotent] = false pour les écritures : pas de rejeu automatique
     * hors erreur d'authentification (où la requête n'a pas pu être traitée), et [UncertainWriteException]
     * quand la requête est partie sans réponse exploitable.
     */
    suspend fun callTool(name: String, arguments: JsonObject, idempotent: Boolean = true): ToolOutcome {
        val request = CallToolRequest(CallToolRequestParams(name = name, arguments = arguments))
        val result = if (idempotent) {
            try {
                withSession(retry = true) { c -> c.callTool(request) }
            } catch (e: McpException) {
                // Outil renommé depuis la dernière lecture de la liste : relue au prochain appel.
                if (e.message?.contains("Unknown tool", ignoreCase = true) == true) toolsCache = null
                throw e
            }
        } else {
            var sent = false
            try {
                withSession(retry = false) { c ->
                    sent = true
                    c.callTool(request, WRITE_OPTIONS)
                }
            } catch (e: Exception) {
                if (e is CancellationException || !sent || notApplied(e)) throw e
                throw UncertainWriteException(e)
            }
        }
        val text = buildString {
            result.content.forEach { block ->
                if (block is TextContent) appendLine(unwrapJsonString(block.text)) else appendLine("[contenu ${block.type}]")
            }
            if (isBlank()) result.structuredContent?.let { append(it.toString()) }
        }.trim()
        if (result.isError == true) log?.note(LOG_TASK, "refus", "$name : ${text.take(200)}")
        return ToolOutcome(text.ifEmpty { "(réponse vide)" }, result.isError == true)
    }

    /** Déconnexion ou changement de région : la prochaine requête ouvre une nouvelle session. */
    suspend fun reset() = sessions.resetAll()

    /** Appel COROS ; un échec final (après les nouveaux essais) est noté au journal technique avec sa cause. */
    private suspend fun <T> withSession(retry: Boolean, block: suspend (Client) -> T): T = try {
        attempt(retry, block)
    } catch (e: Exception) {
        if (e !is CancellationException) log?.note(LOG_TASK, "erreur", TechLog.describe(e))
        throw e
    }

    private suspend fun <T> attempt(retry: Boolean, block: suspend (Client) -> T): T {
        var used: Client? = null
        var usedBearer: String? = null
        try {
            // Requête non partie (réseau coupé en arrière-plan) : rejouable sans risque, même en écriture, car le
            // transport ne renvoie jamais seul une requête déjà écrite (transportEngine).
            return retryWhileOffline(OFFLINE_WAIT_MS) {
                val c = sessions.get()
                used = c
                usedBearer = bearer
                try {
                    block(c)
                } catch (e: Exception) {
                    if (e.isConnectivityFailure()) sessions.reset(c)
                    throw e
                }
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // Écriture : seul un vrai 401/403 HTTP prouve que la requête n'a pas été traitée.
            val authError = isAuthError(e, strict = !retry)
            if (!authError && !retry) throw e
            used?.let { sessions.reset(it) }
            if (authError) {
                // Un seul renouvellement pour un même jeton périmé, même si plusieurs appels reçoivent le 401.
                bearer = auth.accessToken(forceRefresh = true, staleToken = usedBearer)
            } else {
                // Panne ou surcharge : courte pause aléatoire avant l'unique nouvel essai, pour ne pas renvoyer aussitôt
                // (et toutes ensemble) les lectures parallèles d'une synchro à un serveur qui vient de refuser.
                delay(retryDelayMs(e))
            }
            return block(sessions.get())
        }
    }

    internal companion object {
        const val OFFLINE_WAIT_MS = 60_000L
        const val TOOLS_TTL_MS = 60 * 60_000L
        private const val LOG_TASK = "COROS (MCP)"

        /**
         * Pause avant le nouvel essai d'une lecture : 0,25 à 0,75 s, 1 à 2 s quand COROS a répondu 429 ou 5xx
         * (surcharge). Tirée au hasard pour que les lectures parallèles ne repartent pas au même instant ; courte, car
         * pendant une panne chaque lecture l'attend avant d'échouer pour de bon.
         */
        fun defaultRetryDelayMs(e: Throwable, random: Random = Random.Default): Long {
            var overloaded = false
            var current: Throwable? = e
            while (current != null && !overloaded) {
                val code = (current as? StreamableHttpError)?.code ?: 0
                overloaded = code == 429 || code >= 500
                current = current.cause
            }
            return if (overloaded) 1_000L + random.nextLong(1_000L) else 250L + random.nextLong(500L)
        }

        /**
         * OkHttp sans renvoi automatique : par défaut, quand une connexion réutilisée tombe après l'envoi d'une
         * requête, il la renvoie seul sur une nouvelle connexion, ce qui doublerait une écriture COROS. Une erreur de
         * connexion prouve alors que la requête n'est pas partie ; les lectures gardent leur nouvel essai ([attempt]).
         */
        fun transportEngine(): HttpClientEngine = OkHttp.create { config { retryOnConnectionFailure(false) } }

        /** Délai des écritures, aligné sur le délai HTTP (le SDK coupe sinon à 60 s). */
        private val WRITE_OPTIONS = RequestOptions(timeout = 120.seconds)

        /**
         * Vrai si COROS n'a certainement rien appliqué : requête jamais partie, ou refusée avant traitement
         * (HTTP 4xx, requête invalide). Délai dépassé, coupure ou erreur serveur : issue inconnue.
         */
        fun notApplied(e: Throwable): Boolean {
            if (e.isConnectivityFailure()) return true
            var current: Throwable? = e
            while (current != null) {
                if (current is StreamableHttpError && (current.code ?: 0) in 400..499) return true
                if (current is McpException && current.code in REJECTED_CODES) return true
                current = current.cause
            }
            return false
        }

        private val REJECTED_CODES = setOf(
            RPCError.ErrorCode.PARSE_ERROR,
            RPCError.ErrorCode.INVALID_REQUEST,
            RPCError.ErrorCode.METHOD_NOT_FOUND,
            RPCError.ErrorCode.INVALID_PARAMS,
        )

        /** COROS renvoie son texte encodé comme une chaîne JSON (`"Recovery Status\n…"`) : on le décode. */
        fun unwrapJsonString(text: String): String {
            val trimmed = text.trim()
            if (!trimmed.startsWith("\"")) return text
            return runCatching {
                (Json.parseToJsonElement(trimmed) as? JsonPrimitive)?.takeIf { it.isString }?.content
            }.getOrNull() ?: text
        }
    }

    private fun isAuthError(e: Throwable, strict: Boolean): Boolean {
        var current: Throwable? = e
        while (current != null) {
            if (current is StreamableHttpError && current.code in setOf(401, 403)) return true
            if (!strict && current.message?.contains("401") == true) return true
            current = current.cause
        }
        return false
    }
}
