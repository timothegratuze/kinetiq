package com.timot.coroscoach.llm

import com.timot.coroscoach.data.retryWhileOffline
import com.timot.coroscoach.data.runCatchingCancellable
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Fournisseur compatible OpenAI (Gemini `/v1beta/openai/`, MiMo `api.xiaomimimo.com/v1`…). */
data class LlmEndpoint(val name: String, val baseUrl: String, val apiKey: String) {
    val isGemini: Boolean get() = LlmUrl.isGemini(baseUrl)
    val isMimo: Boolean get() = LlmUrl.isMimo(baseUrl)

    /** Base des requêtes. URL invalide ([LlmUrl.problem]) : erreur avant tout envoi, la clé ne part pas. */
    val base: String get() {
        LlmUrl.problem(baseUrl)?.let { throw LlmException("$name : URL de base invalide ($it). À corriger dans Réglages → Modèles IA.") }
        return baseUrl.trim().let { if (it.endsWith("/")) it else "$it/" }
    }
}

/** Délai de requête ou de socket dépassé (Ktor, OkHttp), hors annulation de la coroutine. */
internal fun Throwable.isTimeout(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is HttpRequestTimeoutException || current is java.net.SocketTimeoutException ||
            current is io.ktor.client.network.sockets.SocketTimeoutException || current is io.ktor.client.network.sockets.ConnectTimeoutException
        ) {
            return true
        }
        current = current.cause
    }
    return false
}

/** Client chat/completions pour un [LlmEndpoint] donné. */
class OpenAiCompatClient(private val http: HttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val modelsWithoutEffort: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun chat(
        endpoint: LlmEndpoint,
        model: String,
        messages: List<JsonObject>,
        tools: List<JsonObject>,
        toolChoice: String,
        reasoningEffort: String?,
        /** Délai propre à cet appel (modèle lent comme Argon), sinon celui du client HTTP. */
        timeoutMs: Long? = null,
        /** Rejouer sur 429 transitoire ou 5xx ; non pour un test, qui doit montrer la première erreur. */
        retry: Boolean = true,
    ): LlmResponse {
        val adapted = adapt(messages, endpoint)
        fun body(withEffort: Boolean) = buildJsonObject {
            put("model", model)
            put("messages", JsonArray(adapted))
            if (tools.isNotEmpty()) {
                put("tools", JsonArray(tools))
                put("tool_choice", toolChoice)
            }
            if (withEffort && !reasoningEffort.isNullOrBlank()) put("reasoning_effort", reasoningEffort)
        }
        val useEffort = !reasoningEffort.isNullOrBlank() && model !in modelsWithoutEffort
        val text = try {
            post(endpoint, "chat/completions", body(useEffort).toString(), timeoutMs, retry)
        } catch (e: LlmException) {
            // Modèle qui refuse ce niveau de réflexion : on retente sans, et on s'en souvient.
            if (e is LlmQuotaException || !useEffort || e.message?.contains("reasoning", ignoreCase = true) != true) throw e
            modelsWithoutEffort += model
            post(endpoint, "chat/completions", body(false).toString(), timeoutMs, retry)
        }
        return parse(text)
    }

    suspend fun listModels(endpoint: LlmEndpoint): List<String> {
        val response = http.get(endpoint.base + "models") { auth(endpoint) }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) throw LlmException("HTTP ${response.status.value} : ${text.take(400)}")
        val root = json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        return (root["data"] as? JsonArray).orEmpty().mapNotNull {
            ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
        }
    }

    /**
     * Champs propriétaires de l'historique : Gemini refuse `reasoning_content` (MiMo) ;
     * les autres fournisseurs ne connaissent pas `extra_content` (signatures de pensée Gemini).
     */
    internal fun adapt(messages: List<JsonObject>, endpoint: LlmEndpoint): List<JsonObject> = messages.map { message ->
        if (message["role"]?.jsonPrimitive?.contentOrNull != "assistant") return@map message
        var out: Map<String, JsonElement> = message
        if (endpoint.isGemini) {
            out = out - "reasoning_content"
        } else {
            (message["tool_calls"] as? JsonArray)?.let { calls ->
                out = out + ("tool_calls" to JsonArray(calls.map { call -> (call as? JsonObject)?.let { JsonObject(it - "extra_content") } ?: call }))
            }
        }
        JsonObject(out)
    }

    private fun HttpRequestBuilder.auth(endpoint: LlmEndpoint) {
        bearerAuth(endpoint.apiKey)
        // MiMo documente l'en-tête « api-key » (le Bearer est aussi accepté par son SDK) ; les autres hôtes
        // ne reçoivent la clé qu'une fois, en Bearer.
        if (endpoint.isMimo) header("api-key", endpoint.apiKey)
    }

    private suspend fun post(endpoint: LlmEndpoint, path: String, body: String, timeoutMs: Long? = null, retry: Boolean = true): String {
        var attempt = 0
        while (true) {
            val response = try {
                retryWhileOffline(OFFLINE_WAIT_MS) {
                    http.post(endpoint.base + path) {
                        auth(endpoint)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                        if (timeoutMs != null) {
                            timeout {
                                requestTimeoutMillis = timeoutMs
                                socketTimeoutMillis = timeoutMs
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e.isTimeout()) throw LlmTimeoutException("${endpoint.name} : pas de réponse dans le délai (${e.message.orEmpty().take(160)})")
                throw e
            }
            val text = response.bodyAsText()
            if (response.status.isSuccess()) return text
            val status = response.status.value
            quotaExhausted(status, text, endpoint.name)?.let { throw it }
            val retryable = retry && (status == 429 || status >= 500)
            if (!retryable || attempt >= 2) {
                val message = "${endpoint.name} HTTP $status : ${text.take(600)}"
                // Erreur serveur ou surcharge persistante : panne du fournisseur, le routage peut basculer sur le secours.
                throw if (status == 429 || status >= 500) LlmServerException(message, status) else LlmException(message)
            }
            attempt++
            delay(2_000L * attempt * attempt)
        }
    }

    /**
     * Modèle réel derrière un alias Gemini (« gemini-flash-latest ») : `modelVersion` de l'API native,
     * que l'API compatible OpenAI ne renvoie pas. Null si inconnu ou fournisseur non Gemini.
     */
    suspend fun geminiModelVersion(endpoint: LlmEndpoint, model: String): String? {
        if (!endpoint.isGemini) return null
        val native = endpoint.base.removeSuffix("openai/")
        val response = http.post("${native}models/$model:generateContent") {
            header("x-goog-api-key", endpoint.apiKey)
            contentType(ContentType.Application.Json)
            setBody("""{"contents":[{"role":"user","parts":[{"text":"Réponds uniquement : OK"}]}]}""")
        }
        if (!response.status.isSuccess()) return null
        return runCatchingCancellable { json.parseToJsonElement(response.bodyAsText()).jsonObject["modelVersion"]?.jsonPrimitive?.contentOrNull }
            .getOrNull()?.removePrefix("models/")?.takeIf { it.isNotBlank() }
    }

    /**
     * Quota journalier épuisé (ex. palier gratuit Gemini : 20 requêtes/jour) ou solde prépayé nul :
     * inutile de réessayer. Renvoie l'exception à lever (message lisible + délai), ou null.
     */
    internal fun quotaExhausted(status: Int, body: String, provider: String = "Gemini"): LlmQuotaException? {
        if (status == 402 || body.contains("prepayment credits are depleted", ignoreCase = true)) {
            val message = if (provider == "Gemini") {
                "Solde prépayé Gemini à 0 $ : achète au moins 5 $ sur aistudio.google.com/billing (« Buy credits »). " +
                    "Tes crédits Google AI Pro s'appliquent ensuite en priorité, une fois rattachés au compte de facturation."
            } else {
                "Solde $provider épuisé : recharge le compte du fournisseur."
            }
            return LlmQuotaException(message, retryAfterMs = null)
        }
        if (status != 429 || !body.contains("Quota exceeded", ignoreCase = true)) return null
        val limit = Regex("""limit: (\d+), model: ([\w.\-]+)""").find(body)?.let { "${it.groupValues[1]} requêtes/jour sur ${it.groupValues[2]}" }
        // « m » suivi de « s » : des millisecondes (« 500ms »), pas des minutes.
        val retry = Regex("""retry in ((?:\d+h)?(?:\d+m(?!s))?)""").find(body)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
        val freeTier = body.contains("free_tier", ignoreCase = true)
        val message = buildString {
            append("Quota $provider épuisé")
            limit?.let { append(" ($it)") }
            retry?.let { append(", réessaie dans $it") }
            append(".")
            if (freeTier) {
                append(" Ta clé est sur le palier gratuit : active la facturation du projet dans AI Studio (crédits Google AI Pro) pour lever la limite.")
            }
        }
        return LlmQuotaException(message, retryAfterMs(body))
    }

    /**
     * « Please retry in 14h18m46.59s » → millisecondes. La durée suit le format Go : sous la seconde elle s'écrit
     * « 513.2ms » (voire « 250µs »), à ne pas lire comme des minutes ni laisser sans délai (blocage d'une heure).
     */
    internal fun retryAfterMs(body: String): Long? {
        val m = Regex("""retry in (?:(\d+)h)?(?:(\d+)m(?!s))?(?:([\d.]+)(ms|µs|us|ns|s))?""").find(body) ?: return null
        val hours = m.groupValues[1].toLongOrNull() ?: 0
        val minutes = m.groupValues[2].toLongOrNull() ?: 0
        val value = m.groupValues[3].toDoubleOrNull() ?: 0.0
        val rest = when (m.groupValues[4]) {
            "s" -> (value * 1000).toLong()
            "ms" -> value.toLong().coerceAtLeast(if (value > 0) 1 else 0)
            "" -> 0L
            // Microsecondes, nanosecondes : une milliseconde suffit.
            else -> if (value > 0) 1L else 0L
        }
        val total = (hours * 3600 + minutes * 60) * 1000 + rest
        return total.takeIf { it > 0 }
    }

    /**
     * Lecture tolérante : selon le fournisseur, un champ absent peut valoir `null` (MiMo Token Plan renvoie
     * `"tool_calls": null`) ; tout accès passe par des conversions sûres plutôt que `.jsonArray`/`.jsonObject`.
     */
    internal fun parse(text: String): LlmResponse {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw LlmException("Réponse LLM illisible : ${text.take(400)}")
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw LlmException("Réponse LLM sans choix : ${text.take(400)}")
        val message = choice["message"] as? JsonObject ?: JsonObject(emptyMap())
        val content = when (val c = message["content"]) {
            is JsonPrimitive -> c.contentOrNull
            is JsonArray -> c.joinToString("") { part ->
                ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull.orEmpty()
            }
            else -> null
        }
        val rawCalls = message["tool_calls"] as? JsonArray
        // Normalise : id garanti, arguments en chaîne JSON ; les champs inconnus sont conservés.
        val normalized = rawCalls?.let { calls ->
            buildJsonArray {
                calls.forEach { element ->
                    val call = element as? JsonObject ?: return@forEach
                    val fn = call["function"] as? JsonObject ?: JsonObject(emptyMap())
                    val args = when (val a = fn["arguments"]) {
                        is JsonPrimitive -> a.contentOrNull ?: "{}"
                        null -> "{}"
                        else -> a.toString()
                    }
                    add(
                        JsonObject(
                            call + mapOf(
                                "id" to JsonPrimitive(
                                    (call["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                                        ?: "call_${UUID.randomUUID().toString().take(8)}",
                                ),
                                "type" to JsonPrimitive("function"),
                                "function" to JsonObject(fn + mapOf("arguments" to JsonPrimitive(args))),
                            ),
                        ),
                    )
                }
            }
        }
        val toolCalls = normalized?.map { element ->
            val call = element.jsonObject
            val fn = call["function"]!!.jsonObject
            LlmToolCall(
                id = call["id"]!!.jsonPrimitive.content,
                name = (fn["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                argumentsJson = fn["arguments"]!!.jsonPrimitive.content,
            )
        }.orEmpty()
        // Usage : format OpenAI (`prompt_tokens_details.cached_tokens`), variantes tolérées (cache DeepSeek/MiMo, Gemini).
        val usage = root["usage"] as? JsonObject
        fun int(obj: JsonObject?, key: String) = (obj?.get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val cached = int(usage?.get("prompt_tokens_details") as? JsonObject, "cached_tokens")
            ?: int(usage, "prompt_cache_hit_tokens")
            ?: int(usage, "cached_content_token_count")
        return LlmResponse(
            content = content,
            toolCalls = toolCalls,
            rawToolCalls = normalized?.takeIf { it.isNotEmpty() },
            promptTokens = int(usage, "prompt_tokens"),
            cachedTokens = cached,
            // Réflexion parfois comptée dans le seul total : elle est facturée comme de la sortie.
            outputTokens = listOfNotNull(
                int(usage, "completion_tokens"),
                int(usage, "total_tokens")?.let { total -> int(usage, "prompt_tokens")?.let { total - it } },
            ).maxOrNull(),
            finishReason = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull,
            reasoning = (message["reasoning_content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            model = (root["model"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")?.takeIf { it.isNotBlank() },
        )
    }

    private companion object {
        const val OFFLINE_WAIT_MS = 60_000L
    }
}
