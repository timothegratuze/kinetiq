package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Tours relus à la synchro : changement de format du serveur COROS (17/12/2026), FC max des tours gardés sans elle. */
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

    private fun lap(m: Int, pace: Int, hr: Int) = """{"distance":${m * 100},"time":${pace * m / 1000.0},"avgPace":$pace,"avgHr":$hr,"maxHr":${hr + 9}}"""

    /** 5 x 1000 m avec échauffement, récupérations et retour au calme. */
    private val intervals = listOf(lap(2000, 330, 138)) + List(5) { listOf(lap(1000, 240, 172 + it), lap(200, 400, 150)) }.flatten() + lap(1000, 345, 146)

    /** Course du [date] dont les tours ([laps]) ont été gardés sans leur FC max, avec l'analyse et la foulée d'alors. */
    private suspend fun runBefore(labelId: String, date: LocalDate, title: String, laps: List<String>): ActivityDetailEntity {
        val run = ActivityLogEntity(labelId, date.toString(), "Outdoor Run", title, 3000, 10.0, 150, "100")
        val kept = LapAnalysis.groups("""{"lapGroups":[{"type":2,"laps":[${laps.joinToString(",")}]}]}""").getValue(2)
        db.metrics().upsertActivities(listOf(run))
        db.runningForm().upsert(RunningForm.from(run, kept, steady = false))
        return ActivityDetailEntity(
            labelId, run.date, corosLoad = 90, lapSummary = "Analyse d'alors", efficiency = 1.5, decouplingPct = 4.0,
            laps = LapAnalysis.store(kept).replace(Regex(""","m":\d+"""), ""),
        ).also { db.details().upsert(it) }
    }

    /** Ce que les autres calculs lisent dans les tours gardés. */
    private suspend fun readings(): List<Any?> {
        val details = db.details().all()
        val runs = db.metrics().activitiesSince("2026-01-01")
        val threshold = listOf(RacePredictionEntity("2026-12-01", thresholdPace = "4:25 /km"))
        return listOf(
            IntensityMix.period(runs, details, threshold, "2026-01-01", today.toString()),
            PaceDrift.checks(db, today),
            details.map { Limiter.repeats(LapAnalysis.decode(it.laps)) },
            // Même séance, et séance étiquetée par le coach.
            details.map { d -> LapAnalysis.workLaps(LapAnalysis.decode(d.laps)).takeIf { it.isNotEmpty() }?.let(SameSession::structure) },
        )
    }

    private fun lapCalls() = app.coros.count("tools/call:${StrengthSync.LAP_TOOL}")

    @Test
    fun `FC max ajoutee une fois aux tours gardes sans elle, sans rien changer d'autre`() = runBlocking {
        laps("""{"lapGroups":[{"type":2,"laps":[${intervals.joinToString(",")}]},{"type":-1,"laps":[${lap(9000, 300, 160)}]}]}""")
        val steps = runBefore("5010", today.minusDays(40), "5 x 1000 m @ 4:00", intervals)
        // Tempo gardé au km : COROS n'en redonne plus que les étapes, qui le classeraient autrement.
        val tempo = List(2) { lap(1000, 330, 140) } + List(6) { lap(1000, 262, 168) } + List(2) { lap(1000, 345, 150) }
        val km = runBefore("5011", today.minusDays(30), "Tempo 6 km @ 4:20", tempo)
        val forms = db.runningForm().since("2026-01-01")
        val before = readings()

        assertEquals(2, container.details.enrichMaxHr(today = today))
        val read = db.details().get("5010")!!
        assertEquals(steps, read.copy(laps = steps.laps))
        assertEquals(LapAnalysis.decode(steps.laps).map { it.copy(maxHr = it.hr!! + 9) }, LapAnalysis.decode(read.laps))
        // Tours au km gardés tels quels ; les étapes s'ajoutent, réduites à leurs FC, sans la séance entière.
        val resplit = db.details().get("5011")!!
        assertEquals(km, resplit.copy(laps = km.laps))
        val (kept, added) = LapAnalysis.decode(resplit.laps).partition { it.distanceM > 0 }
        assertEquals(LapAnalysis.decode(km.laps), kept)
        assertTrue(added.all { it.seconds == 0.0 && it.paceSec == null })
        assertEquals(LapAnalysis.decode(read.laps).map { it.hr to it.maxHr }, added.map { it.hr to it.maxHr })
        assertEquals(HrMax.Observed(185, today.minusDays(30)), HrMax.observed(db.details().all(), today))
        assertEquals(forms, db.runningForm().since("2026-01-01"))
        assertEquals(before, readings())

        assertEquals(0, container.details.enrichMaxHr(today = today))
        assertEquals(2, lapCalls())
    }

    @Test
    fun `FC max absente de la reponse COROS, seance plus redemandee, sauf si la reponse etait illisible`() = runBlocking {
        runBefore("5012", today.minusDays(40), "5 x 1000 m", intervals)
        // Hors de la période de la FC max observée : jamais relue.
        runBefore("5013", today.minusDays(HrMax.WINDOW_DAYS + 1), "5 x 1000 m", intervals)
        laps("Too many requests, retry later")
        assertEquals(0, container.details.enrichMaxHr(today = today))
        laps("""{"lapGroups":[{"type":2,"laps":[${intervals.joinToString(",").replace(Regex(""","maxHr":\d+"""), "")}]}]}""")
        assertEquals(1, container.details.enrichMaxHr(today = today))
        assertEquals(List(12) { null }, LapAnalysis.decode(db.details().get("5012")!!.laps).map { it.maxHr })
        assertEquals(0, container.details.enrichMaxHr(today = today))
        assertEquals(2, lapCalls())
    }

    @Test
    fun `FC max relue par petits lots, seances les plus intenses d'abord`() = runBlocking {
        laps("""{"lapGroups":[]}""")
        app.coros.dates = mapOf(StrengthSync.LAP_TOOL to listOf("labelId"))
        listOf(150, 176, 162, 181).forEachIndexed { i, hr -> runBefore("602$i", today.minusDays(20L + i), "Footing", List(3) { lap(1000, 300, hr) }) }
        fun asked() = app.coros.calls.filter { it.first == StrengthSync.LAP_TOOL }.map { it.second["labelId"].toString().trim('"') }
        assertEquals(3, container.details.enrichMaxHr(max = 3, today = today))
        assertEquals(setOf("6023", "6021", "6022"), asked().toSet())
        assertEquals(1, container.details.enrichMaxHr(max = 3, today = today))
        assertEquals("6020", asked().last())
    }
}
