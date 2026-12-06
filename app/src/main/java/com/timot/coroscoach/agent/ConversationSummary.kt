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
 * Résumé des longues discussions : au-delà de [TRIGGER_MESSAGES] messages ou [TRIGGER_CHARS] caractères avant les
 * [KEEP_TURNS] derniers tours, ces anciens échanges sont résumés une fois par le modèle léger, et le résumé les
 * remplace dans l'historique envoyé au LLM (la discussion reste entière dans l'app). Le résumé ne change qu'au
 * résumé suivant : le début de la requête reste stable et profite du cache du fournisseur.
 */
object ConversationSummary {
    /** Tours récents (message de l'athlète + réponses) toujours envoyés tels quels, tour en cours compris. */
    const val KEEP_TURNS = 3
    const val TRIGGER_MESSAGES = 24
    const val TRIGGER_CHARS = 16_000
    const val MAX_SUMMARY_CHARS = 3_000

    private const val TOOL_ARGS_CHARS = 200
    private const val TOOL_RESULT_CHARS = 400

    const val HEADER = "[Résumé des échanges précédents, rédigé par l'app]"
    const val RESUME = "[Suite de la discussion]"

    val INSTRUCTIONS = """
        Tu résumes une discussion entre un athlète hybride (course et autres sports d'endurance, musculation) et son coach (une IA), pour que le coach puisse la poursuivre sans relire les messages.
        Garde : faits et chiffres utiles (séances, allures, FC, charge, ressenti, douleurs ; en musculation : exercices, charges, séries, répétitions, RPE, records), priorité de l'athlète entre force et course, décisions prises, propositions de modification du programme et leur sort (validée, refusée, en attente), questions restées sans réponse, préférences et contraintes exprimées, désaccords (conseil du coach, risque signalé, choix final de l'athlète).
        Ignore les formules de politesse et le détail brut des outils. N'invente rien. Français, puces courtes, 20 lignes au plus.
        Si un résumé précédent est fourni, fusionne-le avec les nouveaux échanges en un seul résumé à jour.
    """.trimIndent()

    private fun usable(stored: List<MessageEntity>, upTo: Long) = stored.filter { it.role != Role.EVENT && it.id > upTo }

    /** Messages à résumer (après le résumé actuel, avant les [KEEP_TURNS] derniers tours) ; null s'il n'y a pas lieu. */
    fun candidates(stored: List<MessageEntity>, upTo: Long): List<MessageEntity>? {
        val messages = usable(stored, upTo)
        val turns = messages.indices.filter { messages[it].role == Role.USER }
        if (turns.size <= KEEP_TURNS) return null
        val older = messages.subList(0, turns[turns.size - KEEP_TURNS])
        val size = older.sumOf { (it.content?.length ?: 0) + (it.toolCallsJson?.length ?: 0) }
        return older.takeIf { it.size >= TRIGGER_MESSAGES || size >= TRIGGER_CHARS }
    }

    private fun clip(text: String, max: Int) = if (text.length <= max) text else text.take(max) + "…"

    /** Échanges en texte : messages de l'athlète et du coach, outils appelés et début de leur résultat. */
    fun transcript(messages: List<MessageEntity>): String = buildString {
        messages.forEach { m ->
            when (m.role) {
                Role.USER -> appendLine("Athlète${if (m.hidden) " (message automatique de l'app)" else ""} : ${m.content.orEmpty().trim()}")
                Role.ASSISTANT -> {
                    m.content?.takeIf { it.isNotBlank() }?.let { appendLine("Coach : ${it.trim()}") }
                    m.toolCallsJson?.let { raw ->
                        runCatching { Json.parseToJsonElement(raw).jsonArray }.getOrNull()?.forEach { call ->
                            val fn = call.jsonObject["function"]?.jsonObject ?: return@forEach
                            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                            appendLine("Coach → outil $name(${clip(fn["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty(), TOOL_ARGS_CHARS)})")
                        }
                    }
                }
                Role.TOOL -> appendLine("Résultat ${m.toolName.orEmpty()} : ${clip(m.content.orEmpty().replace('\n', ' '), TOOL_RESULT_CHARS)}")
            }
        }
    }.trim()

    fun request(previous: String?, transcript: String): List<JsonObject> = listOf(
        Msg.system(INSTRUCTIONS),
        Msg.user(
            buildString {
                previous?.takeIf { it.isNotBlank() }?.let { appendLine("Résumé précédent :\n$it\n") }
                append("Échanges à résumer :\n$transcript")
            },
        ),
    )

    /** Premier message de l'historique précédé du résumé. */
    fun prepend(summary: String, message: String): String = "$HEADER\n$summary\n$RESUME\n$message"
}
