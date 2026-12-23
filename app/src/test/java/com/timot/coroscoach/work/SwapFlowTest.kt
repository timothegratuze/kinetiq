package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.PlanRow
import com.timot.coroscoach.agent.SwapPlanner
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SwapFlowTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val db get() = container.db
    private val wednesday = LocalDate.now().plusDays(7)
    private val friday = wednesday.plusDays(2)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    private fun day(d: LocalDate) = d.format(DateTimeFormatter.BASIC_ISO_DATE)

    private suspend fun written(): Map<PlanRow, SwapPlanner.Session> {
        val conv = db.conversations().insert(ConversationEntity(title = "Semaine"))
        fun action(date: LocalDate, name: String, sections: String, id: Int) = PendingActionEntity(
            conversationId = conv, toolCallId = "w$id", toolName = "createScheduledWorkout", title = name,
            argumentsJson = """{"date":"${day(date)}","course":{"courseName":"$name","courseDescription":"d","sportType":1,"sections":[$sections]}}""",
            status = ActionStatus.EXECUTED, resultText = "Created. idInPlan: $id",
        )
        db.actions().insert(action(wednesday, "VMA 6 x 1000", """{"intervalGroup":true,"repeats":6,"sets":[{"sectionType":2,"targetType":1,"targetValue":1000},{"sectionType":3,"targetType":2,"targetValue":90}]}""", 412))
        db.actions().insert(action(friday, "Footing 40'", """{"sectionType":2,"targetType":2,"targetValue":2400}""", 413))
        val rows = listOf(PlanRow("VMA 6 x 1000", null, "", isoDate = wednesday.toString(), idInPlan = 412), PlanRow("Footing 40'", null, "", isoDate = friday.toString(), idInPlan = 413))
        return SwapPlanner.known(rows, db.actions().executedWrites())
    }

    @Test
    fun `echange - deux nouvelles seances aux dates echangees, une carte, anciennes a supprimer`() = runBlocking {
        app.connectCoros()
        val known = written()
        assertEquals(2, known.size)
        val (vma, footing) = known.values.sortedBy { it.row.isoDate }
        val result = SwapFlow.propose(container, container.corosTools, vma, footing)
        val id = (result as SwapFlow.Result.Proposed).conversationId
        val actions = db.actions().pending(id)
        assertEquals(2, actions.size)
        assertEquals(1, actions.map { it.batchId }.distinct().size)
        val moved = actions.associate { it.replacesIdInPlan to kotlinx.serialization.json.Json.parseToJsonElement(it.argumentsJson).jsonObject }
        assertEquals(day(friday), moved["412"]!!["date"]!!.jsonPrimitive.content)
        assertEquals(day(wednesday), moved["413"]!!["date"]!!.jsonPrimitive.content)
        assertTrue(actions.all { !it.argumentsJson.contains("idInPlan") })
    }

    @Test
    fun `onglet quitte pendant l'echange - la carte a quand meme les deux seances`() = runBlocking {
        app.connectCoros()
        val (vma, footing) = written().values.sortedBy { it.row.isoDate }
        // L'athlète quitte Plan pendant la lecture du calendrier : la portée de l'écran est annulée.
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job() + kotlinx.coroutines.Dispatchers.Default)
        app.coros.onTool = { _, _ ->
            screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            com.timot.coroscoach.testutil.FakeCoros.Reply.Text("")
        }
        val job = screen.launch { SwapFlow.propose(container, container.corosTools, vma, footing) }
        job.join()
        assertTrue(job.isCancelled)
        val id = db.conversations().all().single { it.title.startsWith("Échange du") }.id
        assertEquals(2, db.actions().pending(id).size)
        assertTrue(db.messages().list(id).any { it.content.orEmpty().startsWith("Échange proposé par l'app") })
    }

    @Test
    fun `meme echange redemande - sa carte, jamais une seconde`() = runBlocking {
        app.connectCoros()
        val (vma, footing) = written().values.sortedBy { it.row.isoDate }
        // Deux appuis presque en même temps, puis un troisième dans l'autre sens.
        val asked = List(2) { async(kotlinx.coroutines.Dispatchers.Default) { SwapFlow.propose(container, container.corosTools, vma, footing) } }.awaitAll() +
            SwapFlow.propose(container, container.corosTools, footing, vma)
        val id = asked.map { (it as SwapFlow.Result.Proposed).conversationId }.distinct().single()
        assertEquals(2, db.actions().pending(id).size)
        assertEquals(1, db.conversations().all().count { it.title.startsWith("Échange du") })
        // Une séance envoyée, l'autre en échec : la carte se relance, une nouvelle recréerait la première.
        val (first, second) = db.actions().pending(id)
        db.actions().update(first.copy(status = ActionStatus.EXECUTED))
        db.actions().update(second.copy(status = ActionStatus.FAILED))
        assertEquals(id, (SwapFlow.propose(container, container.corosTools, vma, footing) as SwapFlow.Result.Proposed).conversationId)
        // Une envoyée, l'autre refusée : même chose, la première existe déjà dans COROS.
        db.actions().update(second.copy(status = ActionStatus.REJECTED))
        assertEquals(id, (SwapFlow.propose(container, container.corosTools, vma, footing) as SwapFlow.Result.Proposed).conversationId)
        // Tout refusé : l'échange peut être proposé de nouveau.
        db.actions().update(first)
        db.actions().update(second)
        db.actions().pending(id).forEach { db.actions().claimReject(it.id) }
        assertTrue((SwapFlow.propose(container, container.corosTools, vma, footing) as SwapFlow.Result.Proposed).conversationId != id)
    }

    @Test
    fun `echange refuse - seance cle la veille d'une course, rien n'est propose`() = runBlocking {
        app.connectCoros()
        db.races().insert(RaceEntity(name = "Cursa", date = friday.plusDays(1).toString(), distanceKm = 10.0, priority = RacePriority.B))
        val (vma, footing) = written().values.sortedBy { it.row.isoDate }
        val result = SwapFlow.propose(container, container.corosTools, vma, footing)
        assertTrue((result as SwapFlow.Result.Refused).reasons.any { it.startsWith("Séance clé la veille de Cursa") })
        assertTrue(db.conversations().all().none { it.title.startsWith("Échange du") })
    }
}
