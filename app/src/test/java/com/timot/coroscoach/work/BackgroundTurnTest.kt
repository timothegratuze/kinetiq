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
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.Role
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tour du coach d'une tâche de fond : double déclenchement, processus tué. La tâche arrêtée pendant le tour est testée
 * sur les vrais flux du check-in et du débrief (BackgroundFlowsTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundTurnTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    /** IA qui ne répond jamais (modèle approfondi au-delà de la limite de 10 min), et compte ses appels. */
    private class HangingLlm : LlmProvider {
        val calls = AtomicInteger()
        val called = CompletableDeferred<Unit>()
        override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
            calls.incrementAndGet()
            called.complete(Unit)
            awaitCancellation()
        }
    }

    private class NoCoros : CorosTools {
        override suspend fun tools() = emptyList<ToolSpec>()
        override suspend fun call(name: String, arguments: JsonObject) = ToolOutcome("{}", isError = false)
        override suspend fun snapshot() = "snap"
    }

    private val llm = HangingLlm()
    private val runner = AgentRunner(
        scope,
        db,
        CoachAgent(llm, NoCoros(), db, { Settings() }, LocalTools(db) { "snap" }),
        writeCoros = { _, _ -> ToolOutcome("ok", isError = false) },
        invalidateCache = {},
    )

    private val check = DailyCheckEntity(date = "2026-10-16", summary = "VFC basse", alerts = "VFC basse", todayWorkouts = "Seuil")

    /** Même enchaînement que le check-in : statut posé, discussion créée, tour du coach. */
    private suspend fun checkInTurn(started: (Long) -> Unit) {
        db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.COACH))
        val conversationId = runner.newConversation(AgentMode.CHECKIN, "[check-in]", hiddenTrigger = true)
        started(conversationId)
        db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.COACH, conversationId = conversationId))
        runner.run(conversationId)
    }

    private fun turn(onStart: (Long) -> Unit = {}) = scope.launch {
        var conversationId: Long? = null
        BackgroundTurn.run(
            "checkin:${check.date}",
            release = {
                conversationId?.let { runner.discardIfEmpty(it) }
                db.dailyChecks().upsert(check)
            },
        ) {
            checkInTurn { conversationId = it; onStart(it) }
        }
    }

    @Test
    fun `un seul tour a la fois pour un meme check-in`() = runBlocking {
        val job = turn()
        llm.called.await()
        var ran = false
        val second = BackgroundTurn.run("checkin:${check.date}", release = {}) { ran = true }
        assertNull(second)
        assertFalse(ran)
        // Tour en cours dans ce processus : pas orphelin.
        val conversationId = db.dailyChecks().get(check.date)!!.conversationId
        assertFalse(BackgroundTurn.orphaned(runner, db, "checkin:${check.date}", conversationId))
        job.cancelAndJoin()
    }

    @Test
    fun `statut confie au coach sans tour ni reponse, orphelin`() = runBlocking {
        val key = "checkin:${check.date}"
        // Processus tué entre le statut et la création de la discussion.
        assertTrue(BackgroundTurn.orphaned(runner, db, key, null))
        // Processus tué pendant le tour : discussion sans réponse, aucun tour en cours.
        val silent = runner.newConversation(AgentMode.CHECKIN, "[check-in]", hiddenTrigger = true)
        assertTrue(BackgroundTurn.orphaned(runner, db, key, silent))
        // Réponse déjà là : rien à refaire.
        db.messages().insert(MessageEntity(conversationId = silent, role = Role.ASSISTANT, content = "Allège la séance."))
        assertFalse(BackgroundTurn.orphaned(runner, db, key, silent))
        // Discussion supprimée par l'athlète : pas de nouvel appel à l'IA.
        assertFalse(BackgroundTurn.orphaned(runner, db, key, 9_999L))
    }
}
