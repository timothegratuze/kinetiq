package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.agent.LegSwitch
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

/** Commutation jambes de bout en bout : calendrier COROS, muscu saisie, correcteur, carte et dédoublonnage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LegSwitchFlowTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val db get() = container.db
    private val today = LocalDate.now()
    private val tomorrow = today.plusDays(1)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    private fun day(d: LocalDate) = d.format(DateTimeFormatter.BASIC_ISO_DATE)

    /** VMA demain (idInPlan 412), rien après-demain, footing dans 3 jours (413). */
    private val schedule = """
        Training Schedule
        ========================

        $tomorrow
        VMA 6 x 1000
        idInPlan: 412
        Estimated Time: 50:00

        ${tomorrow.plusDays(2)}
        Footing 40'
        idInPlan: 413
        Estimated Time: 40:00
    """.trimIndent()

    private suspend fun setUpCoros() {
        app.connectCoros()
        app.coros.onTool = { name, _ -> FakeCoros.Reply.Text(if (name == SnapshotSection.SCHEDULE.tool) schedule else "{}") }
    }

    /** Squat lourd (RPE 9) aujourd'hui : quadriceps chargés jusqu'à demain inclus. */
    private suspend fun heavySquat() {
        val saved = container.strengthEntry.save(StrengthEntry.Entry(today, "Squat", 5, 5, 100.0, 9.0), today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
    }

    /** VMA écrite par l'app : contenu connu, déplaçable. */
    private suspend fun writtenVma() {
        val conv = db.conversations().insert(ConversationEntity(title = "Semaine"))
        db.actions().insert(
            PendingActionEntity(
                conversationId = conv, toolCallId = "w1", toolName = "createScheduledWorkout", title = "VMA 6 x 1000",
                argumentsJson = """{"date":"${day(tomorrow)}","course":{"courseName":"VMA 6 x 1000","courseDescription":"d","sportType":1,"sections":[{"intervalGroup":true,"repeats":6,"sets":[{"sectionType":2,"targetType":1,"targetValue":1000},{"sectionType":3,"targetType":2,"targetValue":90}]}]}}""",
                status = ActionStatus.EXECUTED, resultText = "Created. idInPlan: 412",
            ),
        )
    }

    @Test
    fun `seance connue - deplacee au premier jour libre aux jambes fraiches, une seule fois`() = runBlocking {
        setUpCoros()
        heavySquat()
        writtenVma()
        val result = LegSwitchFlow.check(container, tomorrow, today = today)
        val proposed = result as LegSwitchFlow.Result.Proposed
        assertEquals(LegSwitch.Kind.MOVE, proposed.kind)
        val action = db.actions().get(proposed.actionId!!)!!
        assertEquals("412", action.replacesIdInPlan)
        val args = Json.parseToJsonElement(action.argumentsJson).jsonObject
        assertEquals(day(tomorrow.plusDays(1)), args["date"]!!.jsonPrimitive.content)
        assertTrue(!args.containsKey("idInPlan"))
        assertTrue(db.messages().list(proposed.conversationId).any { it.content?.startsWith("Proposé par l'app, sans IA") == true })
        // Deuxième passage (check-in du matin après la tâche du soir) : rien de plus.
        assertTrue(LegSwitchFlow.check(container, tomorrow, today = today) is LegSwitchFlow.Result.AlreadyProposed)
        // Bouton de test : sans dédoublonnage.
        assertTrue(LegSwitchFlow.check(container, tomorrow, today = today, force = true) is LegSwitchFlow.Result.Proposed)
    }

    @Test
    fun `seance creee dans COROS - footing de meme duree a la place`() = runBlocking {
        setUpCoros()
        heavySquat()
        val proposed = LegSwitchFlow.check(container, tomorrow, today = today) as LegSwitchFlow.Result.Proposed
        assertEquals(LegSwitch.Kind.EASY, proposed.kind)
        val action = db.actions().get(proposed.actionId!!)!!
        assertEquals("412", action.replacesIdInPlan)
        val course = Json.parseToJsonElement(action.argumentsJson).jsonObject["course"]!!.jsonObject
        assertEquals("Footing 50 min", course["courseName"]!!.jsonPrimitive.content)
        assertEquals(day(tomorrow), Json.parseToJsonElement(action.argumentsJson).jsonObject["date"]!!.jsonPrimitive.content)
    }

    @Test
    fun `jambes fraiches - rien`() = runBlocking {
        setUpCoros()
        assertEquals(LegSwitchFlow.Result.NoConflict, LegSwitchFlow.check(container, tomorrow, today = today))
        assertTrue(db.conversations().all().none { it.title.startsWith("Jambes chargées") })
    }

    @Test
    fun `jour de course - jamais de commutation, meme jambes chargees`() = runBlocking {
        setUpCoros()
        heavySquat()
        db.races().insert(RaceEntity(name = "10 km de Saint André", date = tomorrow.toString(), priority = RacePriority.C))
        assertEquals(LegSwitchFlow.Result.RaceDay, LegSwitchFlow.check(container, tomorrow, today = today, force = true))
        assertTrue(db.conversations().all().none { it.title.startsWith("Jambes chargées") })
    }

    @Test
    fun `douleur ou ressenti negatif declare - pas de commutation, le coach d'abord`() = runBlocking {
        setUpCoros()
        heavySquat()
        db.wellness().upsert(WellnessEntity(date = today.toString(), pain = true, painNote = "genou"))
        assertEquals(LegSwitchFlow.Result.Unwell, LegSwitchFlow.check(container, tomorrow, today = today, force = true))
        db.wellness().upsert(WellnessEntity(date = today.toString(), feeling = Feeling.BAD))
        assertEquals(LegSwitchFlow.Result.Unwell, LegSwitchFlow.check(container, tomorrow, today = today, force = true))
        assertTrue(db.conversations().all().none { it.title.startsWith("Jambes chargées") })
        // Courbatures seules : c'est le cas que la commutation traite, elle reste possible.
        db.wellness().upsert(WellnessEntity(date = today.toString(), soreness = 4))
        assertTrue(LegSwitchFlow.check(container, tomorrow, today = today, force = true) != LegSwitchFlow.Result.Unwell)
    }
}
