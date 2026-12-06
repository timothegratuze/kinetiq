package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ToolResultSize
import com.timot.coroscoach.llm.Msg
import com.timot.coroscoach.mcp.ToolCatalog
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mesure des requêtes au coach : sections du contexte, outils, résumé par mode. */
class ContextSizeTest {
    @Test
    fun `sections du contexte et outils par groupe`() {
        val context = "Date : 16/10\n\n## Charge (calcul local : durée × RPE)\nligne\n## Mémoire du coach (3 / 40 notes)\n- note\n"
        val sections = ContextSize.sections(context)
        assertEquals(listOf("En-tête", "Charge", "Mémoire du coach"), sections.map { it.label })
        assertEquals("Date : 16/10\n\n".length, sections[0].chars)

        val defs = listOf(
            Msg.functionTool("querySportRecords", "Activités", JsonObject(emptyMap())),
            Msg.functionTool("updateScheduledWorkout", "Écriture", JsonObject(emptyMap())),
            Msg.functionTool("remember", "Mémoire", JsonObject(emptyMap())),
        )
        val kinds = mapOf("querySportRecords" to ToolCatalog.Kind.READ, "updateScheduledWorkout" to ToolCatalog.Kind.WRITE)
        val tools = ContextSize.tools(defs, kinds)
        assertEquals(listOf(ContextSize.COROS_READ, ContextSize.COROS_WRITE, ContextSize.APP_TOOLS), tools.map { it.group })
        assertEquals(defs[0].toString().length, tools[0].chars)

        val r = ContextSize.report("x".repeat(400), context, defs, kinds)
        assertEquals(400 + sections.sumOf { it.chars } + tools.sumOf { it.chars }, r.total)
        val summary = ContextSize.summary("Discussion", r)
        assertTrue(summary, summary.startsWith("Discussion : ") && summary.contains("outils") && summary.endsWith("(3)"))
        val detail = ContextSize.detail("Détail", r)
        assertTrue(detail, detail.contains("  - Charge : ") && detail.contains("${ContextSize.APP_TOOLS} : "))
        assertEquals("≈ 100 jetons", ContextSize.tokens(400))
        assertEquals("≈ 2,5 k jetons", ContextSize.tokens(10_000))
        assertTrue(ContextSize.toolResults(listOf(ToolResultSize("queryActivityLapData", 3, 8400.4, 15000)), 14).contains("queryActivityLapData : 3 fois, moyenne 8 400 car., max 15 000 car."))
    }
}
