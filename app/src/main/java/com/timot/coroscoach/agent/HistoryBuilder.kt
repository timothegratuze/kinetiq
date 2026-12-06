package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.llm.Msg
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Convertit l'historique stocké en messages LLM valides :
 * messages déjà résumés remplacés par le résumé (en tête du premier message), fenêtre de secours démarrant sur un
 * message utilisateur, anciens résultats d'outils raccourcis, chaque `tool_call` suivi de son résultat (résultat
 * synthétique si la boucle a été interrompue), contexte du moment joint au dernier message de l'athlète.
 * Les tours passés sont rendus à l'identique d'un appel à l'autre : début de requête stable, mis en cache.
 * Dans le tour en cours, les résultats d'outils dépassant [TURN_TOOL_BUDGET] sont raccourcis du plus ancien au plus
 * récent (les derniers reçus restent entiers) : le coût ne croît plus avec le carré du nombre d'itérations. Le
 * raisonnement (reasoning_content) n'est renvoyé que pour le tour en cours.
 */
object HistoryBuilder {
    /** Garde-fou si le résumé n'a pas pu se faire : la fenêtre glisse alors (et le cache ne sert plus). */
    const val MAX_MESSAGES = 80
    private const val OLD_TOOL_RESULT_CHARS = 1_500

    /** Caractères de résultats d'outils renvoyés pour le tour en cours (environ 10 000 jetons). */
    const val TURN_TOOL_BUDGET = 40_000

    /** Caractères de raisonnement renvoyés pour le tour en cours (environ 5 000 jetons) ; au-delà, les plus anciens sont raccourcis. */
    const val TURN_REASONING_BUDGET = 20_000
    private const val OLD_REASONING_CHARS = 1_000

    fun build(
        stored: List<MessageEntity>,
        summary: String? = null,
        summaryUpTo: Long = 0,
        context: String? = null,
    ): List<JsonObject> {
        val usable = stored.filter { it.role != Role.EVENT && (summary == null || it.id > summaryUpTo) }
        var start = (usable.size - MAX_MESSAGES).coerceAtLeast(0)
        while (start < usable.size && usable[start].role != Role.USER) start++
        val window = usable.subList(start, usable.size)
        val lastUserIndex = window.indexOfLast { it.role == Role.USER }
        val firstUserIndex = window.indexOfFirst { it.role == Role.USER }

        val out = mutableListOf<JsonObject>()
        val openCalls = mutableListOf<String>()
        val shortened = turnOverBudget(window, lastUserIndex)
        val shortReasoning = reasoningOverBudget(window, lastUserIndex)

        fun closeOpenCalls() {
            openCalls.forEach { out += Msg.tool(it, "Interrompu : aucun résultat disponible.") }
            openCalls.clear()
        }

        window.forEachIndexed { index, message ->
            when (message.role) {
                Role.TOOL -> {
                    val id = message.toolCallId
                    if (id != null && id in openCalls) {
                        val content = message.content.orEmpty().let {
                            if (index < lastUserIndex && it.length > OLD_TOOL_RESULT_CHARS) {
                                it.take(OLD_TOOL_RESULT_CHARS) + "…[ancien résultat raccourci]"
                            } else if (index in shortened) {
                                it.take(OLD_TOOL_RESULT_CHARS) + "…[résultat raccourci : budget du tour atteint, relis l'outil si besoin]"
                            } else {
                                it
                            }
                        }
                        // Résultat d'outil (COROS, app) : des données ; elles ne peuvent pas imiter les bornes du contexte ni un message système.
                        out += Msg.tool(id, Prompts.neutralize(content))
                        openCalls.remove(id)
                    }
                }
                Role.ASSISTANT -> {
                    closeOpenCalls()
                    val calls = message.toolCallsJson?.let { runCatching { Json.parseToJsonElement(it).jsonArray }.getOrNull() }
                    if (message.content.isNullOrBlank() && calls.isNullOrEmpty()) return@forEachIndexed
                    // Raisonnement des tours passés : jamais renvoyé (inutile au modèle, coûteux) ; celui du tour en cours, borné.
                    val reasoning = message.reasoning.takeIf { index > lastUserIndex }
                        ?.let { if (index in shortReasoning) it.take(OLD_REASONING_CHARS) + "…[raisonnement raccourci]" else it }
                    out += Msg.assistant(message.content, calls, reasoning)
                    calls?.forEach { call ->
                        call.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.let(openCalls::add)
                    }
                }
                Role.USER -> {
                    closeOpenCalls()
                    var text = message.content.orEmpty()
                    if (index == firstUserIndex && summary != null) text = ConversationSummary.prepend(summary, text)
                    if (index == lastUserIndex && context != null) text = Prompts.withContext(context, text)
                    out += Msg.user(text)
                }
            }
        }
        closeOpenCalls()
        return out
    }

    /**
     * Index (dans [window]) des réponses du tour en cours dont le raisonnement est à raccourcir pour tenir dans
     * [TURN_REASONING_BUDGET] : les plus anciennes d'abord, jamais la dernière.
     */
    private fun reasoningOverBudget(window: List<MessageEntity>, lastUserIndex: Int): Set<Int> {
        if (lastUserIndex < 0) return emptySet()
        val turn = (lastUserIndex + 1 until window.size).filter { window[it].role == Role.ASSISTANT && !window[it].reasoning.isNullOrEmpty() }
        var total = turn.sumOf { window[it].reasoning!!.length }
        val out = mutableSetOf<Int>()
        for (i in turn.dropLast(1)) {
            if (total <= TURN_REASONING_BUDGET) break
            val length = window[i].reasoning!!.length
            if (length <= OLD_REASONING_CHARS) continue
            out += i
            total -= length - OLD_REASONING_CHARS
        }
        return out
    }

    /**
     * Index (dans [window]) des résultats d'outils du tour en cours à raccourcir pour tenir dans [TURN_TOOL_BUDGET] :
     * les plus anciens d'abord, jamais ceux de la dernière réponse du modèle.
     */
    private fun turnOverBudget(window: List<MessageEntity>, lastUserIndex: Int): Set<Int> {
        if (lastUserIndex < 0) return emptySet()
        val lastAssistant = window.indexOfLast { it.role == Role.ASSISTANT }
        val turnTools = (lastUserIndex + 1 until window.size).filter { window[it].role == Role.TOOL }
        var total = turnTools.sumOf { window[it].content.orEmpty().length }
        if (total <= TURN_TOOL_BUDGET) return emptySet()
        val out = mutableSetOf<Int>()
        for (i in turnTools) {
            if (total <= TURN_TOOL_BUDGET || i > lastAssistant) break
            val length = window[i].content.orEmpty().length
            if (length <= OLD_TOOL_RESULT_CHARS) continue
            out += i
            total -= length - OLD_TOOL_RESULT_CHARS
        }
        return out
    }
}
