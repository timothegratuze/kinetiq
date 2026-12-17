package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.testutil.FakeCoros.Reply
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Historique de forme COROS sur un an : lecture, stockage sans écraser, courbe hebdomadaire. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FitnessHistoryTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val today = LocalDate.of(2026, 12, 17)
    private val text = """
        EvoLab — 2025-12-17 to 2026-12-16
        2026-12-16: VO2max 53, running level 81.6, threshold pace 4:28 /km, threshold HR 170 bpm, load 6-week 62, load 7-day 50, ratio 0.81
        2026-11-19: load 6-week 60, load 7-day 48, ratio 0.80
        2026-11-18: VO2max 52
    """.trimIndent()

    private fun prediction(date: String, vo2max: Int? = null, pace: String? = null) = RacePredictionEntity(date, vo2max = vo2max, thresholdPace = pace)

    @Test
    fun `lecture - jour complet, jour sans forme, jour sans charge`() {
        val days = FitnessHistory.parse(text).associateBy { it.date.toString() }
        assertEquals(setOf("2026-12-16", "2026-11-19", "2026-11-18"), days.keys)
        val full = days.getValue("2026-12-16")
        assertEquals(listOf(53, 82), listOf(full.fitness?.vo2max, full.fitness?.runningLevel))
        assertEquals("4:28", full.fitness?.thresholdPace)
        assertEquals(listOf(50, 62), listOf(full.load?.shortLoad, full.load?.longLoad))
        assertEquals(0.81, full.load?.loadRatio!!, 0.0)
        assertNull(days.getValue("2026-11-19").fitness)
        assertNull(days.getValue("2026-11-18").load)
        assertEquals(emptyList<FitnessHistory.Day>(), FitnessHistory.parse("No data available"))
    }

    @Test
    fun `synchro - trous remplis, valeurs en base gardees, une lecture par semaine`() = runBlocking {
        app.connectCoros()
        val db = app.container.db
        db.predictions().upsert(listOf(RacePredictionEntity("2026-12-16", tenKSec = 2700, vo2max = 54)))
        db.metrics().upsert(DailyMetricEntity("2026-11-19", hrv = 70, shortLoad = 47))
        app.coros.onTool = { _, _ -> Reply.Text("$text\n2026-12-17: VO2max 60") }
        val saved = mutableMapOf<String, Long>()
        val sync = DashboardSync(app.container.snapshot, db, memo = SyncMemo({ saved[it] ?: 0L }, { k, v -> saved[k] = v }))
        sync.syncHistory(today)
        sync.syncHistory(today)

        val calls = app.coros.calls.filter { it.first == "queryEvoLab" }
        assertEquals(1, calls.size)
        assertEquals("""{"section":"overview","startDate":"20251217","endDate":"20261216"}""", calls.single().second.toString())
        val predictions = db.predictions().all().associateBy { it.date }
        // La prédiction lue ce jour-là et sa VO2max restent, le seuil manquant est ajouté ; rien pour aujourd'hui.
        assertEquals(listOf(2700, 54), predictions.getValue("2026-12-16").let { listOf(it.tenKSec, it.vo2max) })
        assertEquals("4:28", predictions.getValue("2026-12-16").thresholdPace)
        assertEquals(setOf("2026-11-18", "2026-12-16"), predictions.keys)
        val metric = db.metrics().get("2026-11-19")!!
        assertEquals(listOf(70, 47, 60), listOf(metric.hrv, metric.shortLoad, metric.longLoad))
        assertEquals(62, db.metrics().get("2026-12-16")!!.longLoad)
    }

    @Test
    fun `ancien serveur sans l'outil - rien n'est lu ni marque`() = runBlocking {
        app.connectCoros()
        app.coros.tools = listOf("queryFitnessAssessmentOverview")
        val saved = mutableMapOf<String, Long>()
        DashboardSync(app.container.snapshot, app.container.db, memo = SyncMemo({ saved[it] ?: 0L }, { k, v -> saved[k] = v })).syncHistory(today)
        assertEquals(0, app.coros.count("tools/call:queryFitnessAssessmentOverview"))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `reponse illisible - relue a la prochaine synchro`() = runBlocking {
        app.connectCoros()
        app.coros.onTool = { _, _ -> Reply.Text("EvoLab is being upgraded") }
        val saved = mutableMapOf<String, Long>()
        DashboardSync(app.container.snapshot, app.container.db, memo = SyncMemo({ saved[it] ?: 0L }, { k, v -> saved[k] = v })).syncHistory(today)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `jours incomplets - zones non reproposees, nuits sans mesure tues au coach`() {
        val known = prediction("2026-12-15", 52, "4:30")
        val dismissed = ZoneUpdate.signature(ZoneUpdate.current(known))
        val latest = ZoneUpdate.latest(listOf(prediction("2026-12-16", 52), known, RacePredictionEntity("2026-12-17", tenKSec = 2700)))!!
        assertEquals(listOf("2026-12-16", "4:30", 52), listOf(latest.date, latest.thresholdPace, latest.vo2max))
        assertNull(ZoneUpdate.detect(latest, "", dismissed, "16/12/2026"))

        val context = ScreenContext.recovery(4, listOf(DailyMetricEntity("2026-12-14", longLoad = 60), DailyMetricEntity("2026-12-15", hrv = 70)), today)
        assertTrue(context, "2026-12-15 : VFC 70 ms" in context && "2026-12-14" !in context)
    }

    @Test
    fun `une valeur par semaine, semaine vide laissee en trou`() {
        val values = FitnessHistory.values(
            FitnessHistory.Measure.VO2MAX,
            // Lundi 23/11, vendredi 27/11, rien la semaine du 30/11, mercredi 9/12 ; trop ancien et futur écartés.
            listOf(prediction("2025-01-01", 40), prediction("2026-11-23", 50), prediction("2026-11-27", 51), prediction("2026-12-09", 52), prediction("2026-12-20", 60)),
            emptyList(),
        )
        assertEquals(
            listOf("2026-11-23" to 51f, "2026-11-30" to null, "2026-12-07" to 52f, "2026-12-14" to null),
            FitnessHistory.weekly(values, today).map { it.start.toString() to it.value },
        )
    }

    @Test
    fun `verdicts - hausse, allure, egalite`() {
        fun weeks(vararg values: Float?) = values.mapIndexed { i, v -> FitnessHistory.Week(LocalDate.of(2026, 1, 5).plusMonths(i.toLong()), v) }
        assertEquals("53, contre 50 en janv. 2026. Plus haut : 55 en mars 2026.", FitnessHistory.verdict(FitnessHistory.Measure.VO2MAX, weeks(50f, null, 55f, 53f)))
        assertEquals("53, contre 50 en janv. 2026. C'est le plus haut de la période.", FitnessHistory.verdict(FitnessHistory.Measure.VO2MAX, weeks(50f, 53f)))
        assertEquals(
            "4:20 /km, contre 4:35 en janv. 2026 (15 s plus rapide). Plus rapide : 4:18 en févr. 2026.",
            FitnessHistory.verdict(FitnessHistory.Measure.THRESHOLD, weeks(275f, 258f, 260f)),
        )
        // Première semaine du 29/12 au 04/01 : janvier.
        val newYear = listOf(FitnessHistory.Week(LocalDate.of(2025, 12, 29), 50f), FitnessHistory.Week(LocalDate.of(2026, 1, 5), 51f))
        assertEquals("51, contre 50 en janv. 2026. C'est le plus haut de la période.", FitnessHistory.verdict(FitnessHistory.Measure.VO2MAX, newYear))
        assertEquals("60, comme en janv. 2026. Plus haut : 72 en févr. 2026.", FitnessHistory.verdict(FitnessHistory.Measure.LOAD, weeks(60f, 72f, 60f)))
    }

    @Test
    fun `contexte du coach - une ligne par mois, rien sous dix semaines`() {
        val predictions = (0L until 12).map { prediction(LocalDate.of(2026, 9, 28).plusWeeks(it).toString(), 50 + (it / 4).toInt(), "4:30") }
        val metrics = listOf(DailyMetricEntity("2026-12-14", longLoad = 61))
        val lines = FitnessHistory.describe(predictions, metrics, today)!!.lines()
        // La semaine du 28/09 au 04/10 compte pour octobre.
        assertEquals("- oct. 2026 : VO2max 51, Allure seuil 4:30 /km", lines[1])
        assertEquals("- déc. 2026 : VO2max 52, Allure seuil 4:30 /km, Condition 61", lines.last())
        assertNull(FitnessHistory.describe(predictions.take(9), metrics, today))
    }
}
