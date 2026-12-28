package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.mcp.ToolCatalog
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Outils COROS regroupés le 17/12/2026 : chaque section demande sa partie. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnapshotSectionTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val today = LocalDate.of(2026, 12, 17)

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun tool(name: String) = Tool(
        name = name,
        inputSchema = ToolSchema(
            properties = json(
                """{"section":{"type":"string"},"metrics":{"type":"string"},"days":{"type":"integer"},
                "startDate":{"type":"string","description":"Start date in yyyyMMdd format"},"endDate":{"type":"string","description":"End date in yyyyMMdd format"}}""",
            ),
        ),
    )

    private fun args(section: SnapshotSection, name: String = section.tool, window: DateWindow = section.window) = section.arguments(tool(name), window, today)

    @Test
    fun `arguments - recup et forme du moment sans dates, charge par jours, FC de repos par dates`() {
        assertEquals(json("""{"section":"recovery"}"""), args(SnapshotSection.RECOVERY))
        assertEquals(json("""{"section":"overview"}"""), args(SnapshotSection.FITNESS))
        assertEquals(json("""{"section":"trainingLoad","days":14}"""), args(SnapshotSection.LOAD))
        // Semaine ancienne du Suivi : plafonné.
        assertEquals(json("""{"section":"trainingLoad","days":14}"""), args(SnapshotSection.LOAD, window = DateWindow(-83, -77)))
        assertEquals(json("""{"startDate":"20261211","endDate":"20261217","metrics":"heartRate"}"""), args(SnapshotSection.RESTING_HR))
        assertEquals(json("""{"startDate":"20261211","endDate":"20261217"}"""), args(SnapshotSection.DAILY_HEALTH))
        // Ancien nom encore annoncé : arguments déduits du schéma, comme avant.
        assertEquals(json("""{"startDate":"20261217","endDate":"20261217"}"""), args(SnapshotSection.RECOVERY, name = "queryRecoveryStatus"))
    }

    @Test
    fun `instantane - un appel par section, outil disparu dit clairement`() = runBlocking {
        app.connectCoros()
        app.coros.tools = listOf("queryEvoLab", "queryDailyHealthData", "querySleepOverview", "querySleepHrv", "querySportRecords")
        app.coros.onTool = { name, _ -> Reply.Text("réponse $name") }
        val sections = app.container.snapshot.refresh()
        assertEquals(SnapshotSection.entries.toSet(), sections.keys)
        assertEquals("indisponible (COROS n'a plus l'outil queryTrainingSchedule)", sections[SnapshotSection.SCHEDULE])
        assertEquals("réponse queryEvoLab", sections[SnapshotSection.RECOVERY])
        assertEquals(
            setOf("recovery", "trainingLoad", "overview"),
            app.coros.calls.filter { it.first == "queryEvoLab" }.map { it.second["section"].toString().trim('"') }.toSet(),
        )
        val log = app.container.db.runLog().observeRecent(20).first().filter { it.task == "COROS (MCP)" }
        assertEquals(1, log.count { "queryTrainingSchedule" in it.detail.orEmpty() })
    }

    @Test
    fun `avis a COROS et import de fichiers jamais proposes au coach`() {
        listOf("submitFeedback", "uploadActivityFile").forEach { assertEquals(it, ToolCatalog.Kind.HIDDEN, ToolCatalog.classify(it)) }
        // Poids : écriture, donc soumise à validation.
        assertEquals(ToolCatalog.Kind.WRITE, ToolCatalog.classify("saveWeight"))
        assertEquals(ToolCatalog.Kind.READ, ToolCatalog.classify("queryEvoLab"))
        assertTrue(ToolScope.allows(AgentMode.CHECKIN, "queryEvoLab"))
    }

    @Test
    fun `outil COROS inconnu - carte a valider sauf lecture seule annoncee`() {
        listOf("getAndResetPlan", "analyzeAndDelete", "queryNouveau").forEach {
            assertEquals(it, ToolCatalog.Kind.WRITE, ToolCatalog.classify(it))
            assertEquals(it, ToolCatalog.Kind.WRITE, ToolCatalog.classify(it, readOnlyHint = false))
            assertEquals(it, ToolCatalog.Kind.READ, ToolCatalog.classify(it, readOnlyHint = true))
        }
        assertEquals(ToolCatalog.Kind.WRITE, ToolCatalog.classify("deletePlan", readOnlyHint = true))
        // Toutes les lectures de l'instantané restent directes.
        SnapshotSection.entries.forEach { assertEquals(it.tool, ToolCatalog.Kind.READ, ToolCatalog.classify(it.tool)) }
    }
}
