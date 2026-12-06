package com.timot.coroscoach.llm

import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

/** Modèles d'un fournisseur par niveau. */
data class ModelSet(val light: String, val main: String, val deep: String) {
    fun forTier(tier: ModelTier): String = when (tier) {
        ModelTier.LIGHT -> light
        ModelTier.MAIN -> main
        ModelTier.DEEP -> deep
    }
}

/** Configuration courante : fournisseur principal (Gemini) et secours facultatif (MiMo pay-as-you-go). */
data class RoutingConfig(
    val primary: LlmEndpoint?,
    val primaryModels: ModelSet,
    val fallback: LlmEndpoint?,
    val fallbackModels: ModelSet,
)

/** Fournisseur principal mis de côté après un quota épuisé, jusqu'à [until]. */
data class PrimaryBlock(val until: Long, val reason: String)

/**
 * Choisit le modèle selon le niveau (léger / principal / approfondi) et bascule sur le secours
 * quand le principal a épuisé son quota — sans le réinterroger avant l'heure de reprise annoncée.
 */
class RoutingLlmProvider(
    private val client: OpenAiCompatClient,
    private val config: suspend () -> RoutingConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deepTimeoutMs: Long = DEEP_TIMEOUT_MS,
) : LlmProvider {

    private val _block = MutableStateFlow<PrimaryBlock?>(null)
    val primaryBlock: StateFlow<PrimaryBlock?> = _block.asStateFlow()

    override suspend fun chat(
        tier: ModelTier,
        messages: List<JsonObject>,
        tools: List<JsonObject>,
        toolChoice: String,
        reasoningEffort: String?,
    ): LlmResponse {
        val c = config()
        val blocked = _block.value?.takeIf { clock() < it.until }
        val primary = c.primary
        if (primary != null && blocked == null) {
            val model = c.primaryModels.forTier(tier)
            val main = c.primaryModels.main
            try {
                return client.chat(primary, model, messages, tools, toolChoice, reasoningEffort, timeoutMs = timeoutFor(tier))
                    .copy(servedBy = "${primary.name} · $model")
            } catch (e: LlmException) {
                if (model == main) {
                    when (e) {
                        is LlmQuotaException -> block(e)
                        // Panne (délai dépassé, erreur serveur persistante) : secours tout de suite, fournisseur mis de côté
                        // quelques minutes seulement. Sans secours configuré, l'erreur remonte comme avant.
                        is LlmTimeoutException, is LlmServerException -> if (c.fallback != null) blockFor(OUTAGE_BLOCK_MS, e.message ?: "Fournisseur indisponible")
                        else -> throw e
                    }
                    if (c.fallback == null) throw e
                } else {
                    // Modèle léger ou approfondi refusé (palier, quota propre au modèle, nom inconnu) :
                    // le modèle principal du même fournisseur prend le relais, sans bloquer le fournisseur.
                    try {
                        return client.chat(primary, main, messages, tools, toolChoice, reasoningEffort)
                            .copy(servedBy = "${primary.name} · $main (repli : $model a échoué)")
                    } catch (q: LlmQuotaException) {
                        block(q)
                        if (c.fallback == null) throw q
                    }
                }
            }
        }
        val fallback = c.fallback ?: throw when {
            primary == null -> LlmException("Clé API LLM manquante (Réglages)")
            else -> LlmQuotaException(_block.value?.reason ?: "Quota épuisé", null)
        }
        val model = c.fallbackModels.forTier(tier)
        return client.chat(fallback, model, messages, tools, toolChoice, reasoningEffort, timeoutMs = timeoutFor(tier))
            .copy(servedBy = "${fallback.name} · $model (secours)", fallback = true)
    }

    /** Modèle approfondi (Argon) : réflexion longue, Google recommande des délais de plusieurs minutes. */
    private fun timeoutFor(tier: ModelTier): Long? = if (tier == ModelTier.DEEP) deepTimeoutMs else null

    private fun block(e: LlmQuotaException) {
        blockFor(e.retryAfterMs ?: DEFAULT_BLOCK_MS, e.message ?: "Quota épuisé")
    }

    private fun blockFor(ms: Long, reason: String) {
        _block.value = PrimaryBlock(clock() + ms, reason)
    }

    /** Réessayer le fournisseur principal dès le prochain appel. */
    fun resetPrimary() {
        _block.value = null
    }

    suspend fun listModels(useFallback: Boolean): List<String> {
        val c = config()
        val endpoint = (if (useFallback) c.fallback else c.primary) ?: throw LlmException("Clé API manquante")
        return client.listModels(endpoint)
    }

    /** Résultat d'un appel d'essai : durée et modèle réellement servi (cible d'un alias). */
    data class Probe(val ms: Long, val servedModel: String?)

    /**
     * Appel minimal à [model], sans bascule ni blocage : la liste des modèles ne dit pas si le palier
     * de la clé y donne accès. Abandonné après [timeoutMs] (un modèle bloqué ne doit pas figer le test).
     */
    suspend fun probe(model: String, useFallback: Boolean = false, timeoutMs: Long = PROBE_TIMEOUT_MS): Result<Probe> = try {
        withTimeout(timeoutMs) {
            val c = config()
            val endpoint = (if (useFallback) c.fallback else c.primary) ?: throw LlmException("Clé API manquante")
            val start = clock()
            // Un seul essai : un 429 ou un 503 (modèle surchargé) doit apparaître tel quel, pas après 3 tentatives.
            val response = client.chat(endpoint, model, listOf(Msg.user("Réponds uniquement : OK")), emptyList(), "auto", "low", timeoutMs = timeoutMs, retry = false)
            val elapsed = clock() - start
            // Alias : l'API compatible OpenAI ne dit pas quel modèle a répondu, l'API native Gemini oui.
            val served = response.model?.takeIf { it != model }
                ?: if (model.endsWith("-latest")) runCatchingCancellable { client.geminiModelVersion(endpoint, model) }.getOrNull() else null
            Result.success(Probe(elapsed, served))
        }
    } catch (e: TimeoutCancellationException) {
        Result.failure(LlmTimeoutException("pas de réponse en ${timeoutMs / 1000} s"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    companion object {
        const val DEFAULT_BLOCK_MS = 60 * 60_000L

        /** Panne passagère du fournisseur principal : réessayé après ce délai (choix de l'app). */
        const val OUTAGE_BLOCK_MS = 5 * 60_000L
        const val PROBE_TIMEOUT_MS = 30_000L

        /** Test du modèle approfondi : Argon peut réfléchir longtemps, même pour « OK ». */
        const val DEEP_PROBE_TIMEOUT_MS = 120_000L
        /** Usage normal du modèle approfondi : Google recommande au moins 15 à 20 min pour Argon. */
        const val DEEP_TIMEOUT_MS = 30 * 60_000L

        /** Une clé « Token Plan » MiMo (tp-…) est réservée aux outils de code : refusée, sauf autorisation de test explicite. */
        fun isForbiddenKey(key: String, allowTokenPlan: Boolean = false): Boolean = !allowTokenPlan && isTokenPlanKey(key)

        fun isTokenPlanKey(key: String): Boolean = key.trim().startsWith("tp-")
    }
}
