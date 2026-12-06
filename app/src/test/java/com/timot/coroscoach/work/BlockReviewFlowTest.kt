package com.timot.coroscoach.work

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.AgentRunner
import com.timot.coroscoach.agent.CoachAgent
import com.timot.coroscoach.agent.CorosTools
import com.timot.coroscoach.agent.LocalTools
import com.timot.coroscoach.agent.ToolSpec
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.llm.LlmProvider
import com.timot.coroscoach.llm.LlmResponse
import com.timot.coroscoach.llm.ModelTier
import com.timot.coroscoach.mcp.ToolOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/** Bilan de fin de bloc de la tâche du soir : tour interrompu, discussion supprimée, discussion restée vide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlockReviewFlowTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    /** IA qui répond, ou qui ne répond jamais tant que [hang] (tâche arrêtée pendant le tour). */
    private class ScriptedLlm : LlmProvider {
        @Volatile
        var hang = false
        val calls = AtomicInteger()
        val called = CompletableDeferred<Unit>()

        override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
            calls.incrementAndGet()
            called.complete(Unit)
            if (hang) awaitCancellation()
            return LlmResponse("Bloc solide : volume en hausse, cap sur le semi.", emptyList(), null, "stop")
        }
    }

    private class NoCoros : CorosTools {
        override suspend fun tools() = emptyList<ToolSpec>()
        override suspend fun call(name: String, arguments: JsonObject) = ToolOutcome("{}", isError = false)
        override suspend fun snapshot() = "snap"
    }

    private val llm = ScriptedLlm()
    private val runner = AgentRunner(
        scope,
        db,
        CoachAgent(llm, NoCoros(), db, { Settings() }, LocalTools(db) { "snap" }),
        writeCoros = { _, _ -> ToolOutcome("ok", isError = false) },
        invalidateCache = {},
    )

    /** Course A qui clôt un bloc de 16 semaines, résultat lu : bilan dû du 16 au 22 novembre. */
    private val race = RaceEntity(name = "Cursa", date = "2026-11-15", distanceKm = 10.0, priority = "A", resultSeconds = 2595)
    private val day = LocalDate.of(2026, 11, 16)

    private suspend fun review(today: LocalDate, notified: MutableList<Long> = mutableListOf()) =
        RaceFlow.reviewBlocks(db, runner, today) { _, id, _ -> notified += id }

    @Test
    fun `bilan interrompu, relance dans la meme discussion au passage suivant`() = runBlocking {
        val id = db.races().insert(race)
        llm.hang = true
        val job = scope.launch { review(day) }
        llm.called.await()
        job.cancelAndJoin()
        val first = db.races().get(id)!!.blockReviewConversationId!!
        assertNotNull(db.conversations().get(first))

        llm.hang = false
        val notified = mutableListOf<Long>()
        assertEquals(1 to 0, review(day.plusDays(1), notified))
        assertEquals(listOf(first), notified)
        assertEquals(first, db.races().get(id)!!.blockReviewConversationId)

        // Bilan fait : plus aucun appel à l'IA les soirs suivants.
        val calls = llm.calls.get()
        assertEquals(0 to 0, review(day.plusDays(2)))
        assertEquals(calls, llm.calls.get())
    }

    @Test
    fun `discussion du bilan supprimee par l'athlete, bilan pas refait`() = runBlocking {
        db.races().insert(race.copy(blockReviewConversationId = 9_999))
        assertEquals(0 to 0, review(day))
        assertEquals(0, llm.calls.get())
    }

    @Test
    fun `bilan reste vide apres sa fenetre, discussion retiree`() = runBlocking {
        val conversation = runner.newConversation(AgentMode.MONTHLY, RaceFlow.blockTrigger(race), hiddenTrigger = true)
        val id = db.races().insert(race.copy(blockReviewConversationId = conversation))
        assertEquals(0 to 0, review(LocalDate.of(2026, 11, 23)))
        assertNull(db.conversations().get(conversation))
        assertNull(db.races().get(id)!!.blockReviewConversationId)
        assertEquals(0, llm.calls.get())
    }
}
