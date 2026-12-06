package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.Role
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryBuilderTest {

    private fun msg(role: String, content: String? = null, calls: String? = null, callId: String? = null) =
        MessageEntity(conversationId = 1, role = role, content = content, toolCallsJson = calls, toolCallId = callId)

    private val call = """[{"id":"c1","type":"function","function":{"name":"querySleepData","arguments":"{}"},"extra_content":{"google":{"thought_signature":"sig"}}}]"""

    private fun numbered(vararg items: Pair<String, String>) = items.mapIndexed { i, (role, text) ->
        MessageEntity(id = i + 1L, conversationId = 1, role = role, content = text)
    }

    @Test
    fun `resume a la place des anciens messages, contexte joint au dernier message`() {
        val stored = numbered(Role.USER to "u1", Role.ASSISTANT to "a1", Role.USER to "u2", Role.ASSISTANT to "a2", Role.USER to "u3")
        val history = HistoryBuilder.build(stored, summary = "- objectif sub 40", summaryUpTo = 2, context = "Date : jeudi")
        val texts = history.map { it["content"]!!.jsonPrimitive.content }
        assertEquals(3, history.size)
        assertEquals(ConversationSummary.prepend("- objectif sub 40", "u2"), texts[0])
        assertEquals("a2", texts[1])
        assertEquals(Prompts.withContext("Date : jeudi", "u3"), texts[2])
    }

    private fun toolCall(id: String) = """[{"id":"$id","type":"function","function":{"name":"querySportRecords","arguments":"{}"}}]"""

    @Test
    fun `tour de 10 iterations, resultats d'outils bornes et derniers resultats entiers`() {
        val big = "x".repeat(12_000)
        val stored = mutableListOf(msg(Role.USER, "Analyse mes 3 derniers mois"))
        (1..10).forEach { i ->
            stored += MessageEntity(conversationId = 1, role = Role.ASSISTANT, toolCallsJson = toolCall("c$i"), reasoning = "réflexion $i")
            stored += msg(Role.TOOL, big, callId = "c$i")
        }
        val history = HistoryBuilder.build(stored)
        val toolChars = history.filter { it["role"]!!.jsonPrimitive.content == "tool" }.sumOf { it["content"]!!.jsonPrimitive.content.length }
        // Sans budget : 120 000 caractères renvoyés à chaque itération.
        assertTrue("$toolChars", toolChars <= HistoryBuilder.TURN_TOOL_BUDGET + 200)
        val lastTool = history.last { it["role"]!!.jsonPrimitive.content == "tool" }
        assertEquals(big, lastTool["content"]!!.jsonPrimitive.content)
        // Raisonnement gardé pour le tour en cours.
        assertTrue(history.any { it["reasoning_content"]?.jsonPrimitive?.content == "réflexion 10" })
    }

    @Test
    fun `raisonnement du tour en cours borne, le dernier entier`() {
        val long = "r".repeat(8_000)
        val stored = mutableListOf(msg(Role.USER, "Prépare mon plan"))
        (1..5).forEach { i ->
            stored += MessageEntity(conversationId = 1, role = Role.ASSISTANT, toolCallsJson = toolCall("c$i"), reasoning = "$i$long")
            stored += msg(Role.TOOL, "ok", callId = "c$i")
        }
        val reasoning = HistoryBuilder.build(stored).mapNotNull { it["reasoning_content"]?.jsonPrimitive?.content }
        assertEquals(5, reasoning.size)
        assertTrue(reasoning.sumOf { it.length } <= HistoryBuilder.TURN_REASONING_BUDGET)
        assertEquals("5$long", reasoning.last())
        assertTrue(reasoning.first().endsWith("…[raisonnement raccourci]"))
    }

    @Test
    fun `raisonnement des tours passes jamais renvoye`() {
        val stored = listOf(
            MessageEntity(id = 1, conversationId = 1, role = Role.USER, content = "u1"),
            MessageEntity(id = 2, conversationId = 1, role = Role.ASSISTANT, content = "a1", reasoning = "long raisonnement"),
            MessageEntity(id = 3, conversationId = 1, role = Role.USER, content = "u2"),
        )
        assertTrue(HistoryBuilder.build(stored).none { it.containsKey("reasoning_content") })
    }

    @Test
    fun `tours passes identiques d'un appel a l'autre`() {
        val turn1 = numbered(Role.USER to "u1", Role.ASSISTANT to "a1", Role.USER to "u2")
        val turn2 = turn1 + listOf(
            MessageEntity(id = 4, conversationId = 1, role = Role.ASSISTANT, content = "a2"),
            MessageEntity(id = 5, conversationId = 1, role = Role.USER, content = "u3"),
        )
        val first = HistoryBuilder.build(turn1, context = "10 h 00")
        val second = HistoryBuilder.build(turn2, context = "10 h 05")
        // Seul le dernier message (contexte du moment) change ; le tour précédent est rendu sans contexte.
        assertEquals(first.dropLast(1), second.take(first.size - 1))
        assertEquals("u2", second[2]["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `discussion longue, seuls les anciens tours sont a resumer`() {
        val short = numbered(*(1..3).flatMap { listOf(Role.USER to "q$it", Role.ASSISTANT to "r$it") }.toTypedArray())
        assertEquals(null, ConversationSummary.candidates(short, 0))
        val long = numbered(*(1..16).flatMap { listOf(Role.USER to "q$it", Role.ASSISTANT to "r$it") }.toTypedArray())
        val older = ConversationSummary.candidates(long, 0)!!
        assertEquals("q1", older.first().content)
        assertEquals("r13", older.last().content) // les 3 derniers tours restent tels quels
        assertEquals(null, ConversationSummary.candidates(long, older.last().id)) // déjà résumé
        val transcript = ConversationSummary.transcript(older.take(2))
        assertEquals("Athlète : q1\nCoach : r1", transcript)
    }

    @Test
    fun `exclut les evenements et commence par un message utilisateur`() {
        val history = HistoryBuilder.build(
            listOf(
                msg(Role.ASSISTANT, "orphelin"),
                msg(Role.USER, "salut"),
                msg(Role.EVENT, "erreur"),
                msg(Role.ASSISTANT, "bonjour"),
            ),
        )
        assertEquals(listOf("user", "assistant"), history.map { it["role"]!!.jsonPrimitive.content })
    }

    @Test
    fun `conserve les champs proprietaires des tool calls`() {
        val history = HistoryBuilder.build(
            listOf(msg(Role.USER, "nuit ?"), msg(Role.ASSISTANT, calls = call), msg(Role.TOOL, "{}", callId = "c1")),
        )
        assertTrue(history[1].toString().contains("thought_signature"))
        assertEquals("tool", history[2]["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `ajoute un resultat synthetique pour un appel interrompu et ignore les resultats orphelins`() {
        val history = HistoryBuilder.build(
            listOf(
                msg(Role.USER, "nuit ?"),
                msg(Role.TOOL, "orphelin", callId = "zzz"),
                msg(Role.ASSISTANT, calls = call),
                msg(Role.USER, "tu es là ?"),
            ),
        )
        assertEquals(listOf("user", "assistant", "tool", "user"), history.map { it["role"]!!.jsonPrimitive.content })
        assertEquals("c1", history[2]["tool_call_id"]!!.jsonPrimitive.content)
    }
}
