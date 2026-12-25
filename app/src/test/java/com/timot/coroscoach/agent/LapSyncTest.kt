package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Tours relus à la synchro après le changement de format du serveur COROS (17/12/2026). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LapSyncTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val db get() = container.db
    private val today = LocalDate.of(2026, 12, 23)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    /** Réponse du serveur à toute demande de tours. */
    private suspend fun laps(text: String) {
        app.connectCoros()
        app.coros.tools = app.coros.tools + StrengthSync.LAP_TOOL
        app.coros.onTool = { name, _ -> FakeCoros.Reply.Text(if (name == StrengthSync.LAP_TOOL) text else "{}") }
    }

    /** Séance de muscu du [date] gardée par la version précédente du calcul : par défaut, une série de 12 répétitions à [kg]. */
    private suspend fun storedBefore(
        labelId: String,
        date: LocalDate,
        kg: Double,
        sets: List<StrengthSet> = listOf(StrengthSet("", 12, kg, 30.0)),
        label: StrengthLabel? = StrengthLabel("Presse à cuisses", 1),
    ) {
        val activity = ActivityLogEntity(labelId, date.toString(), "Strength", "Musculation", 3121, sportType = "402")
        db.metrics().upsertActivities(listOf(activity))
        val session = StrengthParser.summarize(activity, sets, listOfNotNull(label))
        db.strength().upsert(listOf(session.copy(parser = StrengthParser.VERSION - 1)))
    }

    private suspend fun sets(labelId: String) = StrengthParser.exercises(db.strength().get(labelId)!!).single().series

    @Test
    fun `charge en kilos lue en grammes, seance relue une fois quelle que soit sa date`() = runBlocking {
        laps(StrengthTest().numbered("Legs/Hips" to listOf(12 to 60.0)))
        storedBefore("5001", today.minusDays(90), kg = 0.06)
        // Bien lue à l'époque, et hors de la période demandée : pas relue.
        storedBefore("5002", today.minusDays(80), kg = 55.0)
        // Séance libre dont rien n'a été déclaré : aucun exercice où voir la charge.
        storedBefore("5006", today.minusDays(85), kg = 0.06, label = null)
        // Relecture d'une séance précise (mesures changées) : son résultat ne compte pas les autres.
        assertEquals(0, container.strengthSync.enrich(today.toString(), reread = setOf("5009")))
        assertEquals(2, container.strengthSync.enrich(today.toString()))
        assertEquals(listOf(SetDone(12, 60.0)), sets("5001"))
        assertEquals(listOf(SetDone(12, 55.0)), sets("5002"))
        assertEquals(720.0, db.strength().get("5006")!!.tonnageKg, 0.001)
        assertEquals(0, container.strengthSync.enrich(today.toString()))
    }

    @Test
    fun `reponse sans aucune serie, la seance deja connue est gardee`() = runBlocking {
        laps("""{"lapGroups":[]}""")
        storedBefore("5003", today, kg = 55.0)
        // Répétitions déclarées, charge de la montre : elle ne se perd pas non plus.
        storedBefore("5007", today, kg = 55.0, label = StrengthLabel("Presse à cuisses", 1, reps = 12))
        assertEquals(0, container.strengthSync.enrich(today.toString()))
        assertEquals(listOf(SetDone(12, 55.0)), sets("5003"))
        assertEquals(listOf(SetDone(12, 55.0)), sets("5007"))
    }

    @Test
    fun `seance declaree a la main sans serie COROS, recalculee une fois puis plus redemandee`() = runBlocking {
        laps("""{"lapGroups":[]}""")
        storedBefore("5005", today, kg = 55.0, sets = emptyList(), label = StrengthLabel("Presse à cuisses", 2, reps = 12, weightKg = 55.0))
        assertEquals(1, container.strengthSync.enrich(today.toString()))
        assertEquals(List(2) { SetDone(12, 55.0) }, sets("5005"))
        assertEquals(0, container.strengthSync.enrich(today.toString()))
    }

    @Test
    fun `foulee d'un fractionne recent gardee vide, completee par les etapes de la seance`() = runBlocking {
        val run = ActivityLogEntity("5004", today.minusDays(3).toString(), "Outdoor Run", "Seuil 3 x 2000 m", 3000, 10.0, 150, "100")
        db.metrics().upsertActivities(listOf(run))
        db.runningForm().upsert(RunningForm.from(run, emptyList(), steady = false))
        fun step(m: Int, pace: Int, cadence: Int) =
            """{"distance":${m * 100},"time":${pace * m / 1000},"avgPace":$pace,"avgHr":150,"avgCadence":$cadence,"groundTime":250,"avgStrideLength":130}"""
        val steps = listOf(step(2000, 360, 150)) + List(3) { listOf(step(2000, 270, 180), step(400, 400, 150)) }.flatten() + step(800, 360, 150)
        laps("""{"lapGroups":[{"type":2,"laps":[${steps.joinToString(",")}]},{"type":-1,"laps":[{"distance":1000000,"time":3000,"avgPace":300}]}]}""")
        assertEquals(1, container.details.enrichForm(since = today.minusWeeks(8).toString(), today = today))
        val form = db.runningForm().since(run.date).single()
        assertEquals(listOf(168, 250, 130), listOf(form.cadence, form.groundMs, form.strideCm))
        assertEquals(false, form.steady)
        // Complète : plus relue.
        assertEquals(0, container.details.enrichForm(since = today.minusWeeks(8).toString(), today = today))
    }
}
