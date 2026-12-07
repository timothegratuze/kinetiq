package com.timot.coroscoach.llm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

open class LlmException(message: String) : Exception(message)

/** Pas de réponse dans le délai (modèle surchargé ou bloqué) : le repli sur le modèle principal s'applique. */
class LlmTimeoutException(message: String) : LlmException(message)

/** Panne du fournisseur (5xx, ou 429 hors quota) qui persiste après les nouvelles tentatives : le secours peut prendre le relais. */
class LlmServerException(message: String, val status: Int) : LlmException(message)

/** Quota épuisé (429 « Quota exceeded », 402 solde prépayé nul) : inutile de réessayer avant [retryAfterMs]. */
class LlmQuotaException(message: String, val retryAfterMs: Long?) : LlmException(message)

/** Niveau de modèle demandé ; chaque fournisseur le traduit en un identifiant de modèle. */
enum class ModelTier {
    /** Check-in : court, fréquent → modèle léger. */
    LIGHT,

    /** Chat, débrief, bilan. */
    MAIN,

    /** Plan d'entraînement, briefing de course. */
    DEEP,
}

data class LlmToolCall(val id: String, val name: String, val argumentsJson: String)

data class LlmResponse(
    val content: String?,
    val toolCalls: List<LlmToolCall>,
    /** `tool_calls` brut, à renvoyer tel quel dans l'historique (champs propriétaires inclus). */
    val rawToolCalls: JsonArray?,
    val finishReason: String?,
    /** `reasoning_content` (MiMo en mode réflexion) : à renvoyer dans les tours suivants. */
    val reasoning: String? = null,
    /** Fournisseur et modèle ayant répondu, ex. « Gemini · gemini-flash-latest ». */
    val servedBy: String? = null,
    /** Réponse produite par le fournisseur de secours. */
    val fallback: Boolean = false,
    /** Modèle déclaré par la réponse : la cible réelle d'un alias comme « gemini-flash-latest ». */
    val model: String? = null,
    /** Jetons d'entrée, dont ceux servis par le cache du fournisseur, et jetons de sortie (`usage`), si fournis. */
    val promptTokens: Int? = null,
    val cachedTokens: Int? = null,
    val outputTokens: Int? = null,
) {
    /** Réponse coupée par la limite de longueur du modèle (`finish_reason: length`) : texte ou arguments d'outil incomplets. */
    val truncated: Boolean get() = finishReason == "length"

    /** Réponse retenue par le filtre de contenu du fournisseur (`finish_reason: content_filter`). */
    val filtered: Boolean get() = finishReason == "content_filter"

    /** Légende sous la réponse : modèle, puis jetons d'entrée et part en cache. */
    fun caption(): String? {
        val tokens = promptTokens?.let { p ->
            "${kilo(p)} jetons en entrée" + (cachedTokens?.takeIf { it > 0 }?.let { " dont ${kilo(it)} en cache" } ?: "")
        }
        return listOfNotNull(servedBy, tokens).joinToString(" · ").ifBlank { null }
    }

    private fun kilo(n: Int): String = if (n < 1_000) "$n" else String.format(java.util.Locale.FRENCH, "%.1f k", n / 1000.0)
}

interface LlmProvider {
    suspend fun chat(
        tier: ModelTier,
        messages: List<JsonObject>,
        tools: List<JsonObject>,
        toolChoice: String = "auto",
        /** `reasoning_effort` (low / medium / high) ; null = défaut du modèle. */
        reasoningEffort: String? = null,
    ): LlmResponse
}

/** Construction des messages au format OpenAI chat/completions. */
object Msg {
    fun system(text: String) = buildJsonObject {
        put("role", "system")
        put("content", text)
    }

    fun user(text: String) = buildJsonObject {
        put("role", "user")
        put("content", text)
    }

    fun assistant(content: String?, toolCalls: JsonArray?, reasoning: String? = null) = buildJsonObject {
        put("role", "assistant")
        put("content", content ?: "")
        if (toolCalls != null && toolCalls.isNotEmpty()) put("tool_calls", toolCalls)
        if (!reasoning.isNullOrBlank()) put("reasoning_content", reasoning)
    }

    fun tool(toolCallId: String, content: String) = buildJsonObject {
        put("role", "tool")
        put("tool_call_id", toolCallId)
        put("content", content)
    }

    fun functionTool(name: String, description: String, parameters: JsonObject) = buildJsonObject {
        put("type", "function")
        put(
            "function",
            buildJsonObject {
                put("name", name)
                put("description", description)
                put("parameters", parameters)
            },
        )
    }
}
