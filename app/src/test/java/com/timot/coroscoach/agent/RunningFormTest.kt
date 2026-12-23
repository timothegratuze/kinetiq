package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RunningFormEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Onglet Foulée : mesures d'une sortie depuis ses tours, périodes, dérive, sommaire et outil du coach. */
class RunningFormTest {
    private val today = LocalDate.of(2026, 10, 15)

    /** Tours au km au format constaté le 16/10/2026 (`strideRatio` en dixièmes de %, `strideHeight` en mm). */
    private fun laps(rows: List<List<Int>>): String = rows.joinToString(",", prefix = """{"lapGroups":[{"type":10,"laps":[""", postfix = "]}]}") { r ->
        val (pace, adjusted, cadence, ground) = r
        """{"distance":100000,"time":$pace,"avgPace":$pace,"adjustedPace":$adjusted,"avgHr":140,"avgCadence":$cadence,"groundTime":$ground,""" +
            """"groundBalance":0.0,"strideRatio":${r[4]},"strideHeight":${r[5]},"avgStrideLength":${r[6]},"legStiffness":0}"""
    }

    @Test
    fun `fractionne sans tours au km, moyennes des etapes selon leur distance`() {
        fun step(m: Int, pace: Int, cadence: Int, ground: Int, stride: Int) =
            """{"distance":${m * 100},"time":${pace * m / 1000},"avgPace":$pace,"adjustedPace":$pace,"avgHr":150,"avgCadence":$cadence,""" +
                """"groundTime":$ground,"strideRatio":80,"strideHeight":90,"avgStrideLength":$stride}"""
        val steps = listOf(step(3000, 330, 160, 270, 112)) + List(3) { listOf(step(1500, 250, 170, 240, 140), step(500, 350, 158, 280, 108)) }.flatten() + step(1000, 340, 160, 270, 110)
        val text = """{"lapGroups":[{"type":2,"laps":[${steps.joinToString(",")}]},{"type":-1,"laps":[{"distance":1000000,"time":3000,"avgPace":300}]}]}"""
        val (km, structured) = LapAnalysis.split(text)
        assertEquals(0 to 8, km.size to structured.size)
        val f = RunningForm.from(ActivityLogEntity("a7", "2026-12-20", "Run", "Seuil 3 x 1500 m", 3000), km, steady = false, continuous = false, steps = structured)
        // 10 km à 4:58 /km en moyenne, et non 5:09 comme si une récupération de 500 m comptait autant que 3 km.
        assertEquals(listOf(298, 164, 258, 124), listOf(f.paceSec, f.cadence, f.groundMs, f.strideCm))
        assertTrue(RunningForm.hasDynamics(f))
        assertEquals(null to null, f.groundDriftMs to f.cadenceDrift)
    }

    @Test
    fun `mesures d'une sortie, 1er km exclu, et derive de fin de sortie`() {
        val text = laps(
            listOf(
                listOf(346, 345, 165, 280, 80, 82, 105), // échauffement, exclu
                listOf(336, 322, 164, 272, 77, 85, 108),
                listOf(329, 330, 162, 272, 78, 89, 112),
                listOf(330, 330, 162, 274, 78, 90, 112),
                listOf(325, 327, 162, 273, 78, 90, 113),
                listOf(333, 333, 160, 278, 79, 88, 110),
                listOf(335, 335, 159, 282, 80, 87, 109),
                listOf(338, 338, 158, 285, 81, 86, 108),
            ),
        )
        val km = LapAnalysis.groups(text)[10]!!
        assertEquals(78, km[2].verticalRatioTenths)
        assertTrue(LapAnalysis.isContinuous(km, emptyList()))
        val f = RunningForm.from(ActivityLogEntity("a1", "2026-10-12", "Run", "Footing 8 km", durationSeconds = 2700), km, steady = true)
        assertEquals(listOf(331, 161, 277, 88, 110), listOf(f.paceSec, f.cadence, f.groundMs, f.oscillationMm, f.strideCm))
        assertEquals(7.9, f.verticalRatio!!, 0.001)
        assertEquals(12 to -4, f.groundDriftMs to f.cadenceDrift) // tiers de fin face au tiers de début
        assertEquals(45, f.minutes)
        // Fractionné : récupérations et retour au calme fausseraient la dérive, elle n'est pas calculée.
        val intervals = RunningForm.from(ActivityLogEntity("a4", "2026-10-13", "Run", "3 x 2000 m", 4140), km, steady = false, continuous = false)
        assertEquals(null to null, intervals.groundDriftMs to intervals.cadenceDrift)
        assertEquals(161, intervals.cadence)
        // Fractionné repéré par les tours au km même quand les tours de la séance sont trop peu nombreux, ou par le titre.
        fun lap(pace: Int) = LapAnalysis.Lap(1000.0, pace.toDouble(), pace.toDouble(), null, 150, null, 165, 270, 110, 85)
        val kmIntervals = listOf(330, 260, 260, 260, 330, 335, 340, 345).map(::lap)
        val threeSteps = listOf(lap(330), lap(300), lap(340))
        assertFalse(LapAnalysis.isContinuous(kmIntervals, threeSteps))
        assertTrue(LapAnalysis.isContinuous(km, threeSteps))
        // Footing du 29/10/2026 fini en descente, tours au km (brute/corrigée/FC) et dernier tour partiel : pas un fractionné.
        val downhill = listOf(340 to 338, 354 to 339, 347 to 338, 339 to 317, 339 to 316, 329 to 337, 308 to 323, 304 to 320)
            .map { (raw, adj) -> LapAnalysis.Lap(1000.0, raw.toDouble(), raw.toDouble(), adj.toDouble(), 145, null, 165, 270, 110, 85) } +
            LapAnalysis.Lap(240.0, 70.0, 292.0, 300.0, 150, null, 165, 270, 110, 85)
        assertTrue(LapAnalysis.workLaps(downhill).size >= 3) // ancienne règle : allure brute, tour partiel compris
        assertTrue(LapAnalysis.isContinuous(downhill, emptyList()))
        assertNotNull(LapAnalysis.analyze(downhill)!!.efficiency)
        assertTrue(RunningForm.isIntervalTitle("3 x 2000 m @ 4:18-4:22 — dernière qualité"))
        assertTrue(RunningForm.isIntervalTitle("5x1000 m") && RunningForm.isIntervalTitle("VMA courte"))
        assertFalse(RunningForm.isIntervalTitle("EF 48' + 5 lignes droites") || RunningForm.isIntervalTitle("SL 18 km"))
        // Sortie courte : pas de dérive ; sortie sans dynamiques : gardée, mais hors analyse.
        assertEquals(null, RunningForm.from(ActivityLogEntity("a2", "2026-10-13", "Run", "EF", 1500), km.take(4), true).groundDriftMs)
        assertFalse(RunningForm.hasDynamics(RunningFormEntity("a3", "2026-10-13")))
    }

    private fun form(id: String, daysAgo: Long, steady: Boolean = true, pace: Int = 330, cadence: Int? = 164, ground: Int? = 276, osc: Int? = 86, ratio: Double? = 7.8, stride: Int? = 110) =
        RunningFormEntity(id, today.minusDays(daysAgo).toString(), "Footing", 50, pace, steady, cadence, ground, osc, ratio, stride)

    private val forms = listOf(
        form("f1", 3).copy(title = "SL 14 km", minutes = 80, groundDriftMs = 12, cadenceDrift = -4),
        form("f2", 10, pace = 340, cadence = 162, ground = 280, osc = 88, ratio = 8.0, stride = 106),
        form("f3", 35, pace = 345, cadence = 160, ground = 284, osc = 90, ratio = 8.2, stride = 104),
        form("f4", 5, steady = false, cadence = 175), // fractionné : hors moyennes
        RunningFormEntity("f5", today.minusDays(20).toString()), // sans dynamiques
    )

    @Test
    fun `footings des 4 semaines face aux 4 precedentes`() {
        val recent = RunningForm.recent(forms, today)
        val previous = RunningForm.previous(forms, today)
        assertEquals(2 to 1, recent.runs to previous.runs)
        assertEquals("Footings des 4 dernières semaines : 2, à 5:35 /km (4 précédentes : 1, à 5:45 /km).", RunningForm.paceLine(recent, previous))
        val m = RunningForm.Metric.entries.associateWith { recent.values[it]!! - previous.values[it]!! }
        assertEquals("+3 pas/min", RunningForm.Metric.CADENCE.signed(m[RunningForm.Metric.CADENCE]!!))
        assertEquals("−6 ms", RunningForm.Metric.GROUND.signed(m[RunningForm.Metric.GROUND]!!))
        assertEquals("−0,3 cm", RunningForm.Metric.OSCILLATION.signed(m[RunningForm.Metric.OSCILLATION]!!))
        assertEquals("+0,04 m", RunningForm.Metric.STRIDE.signed(m[RunningForm.Metric.STRIDE]!!))
        assertEquals("±0 pas/min", RunningForm.Metric.CADENCE.signed(0.2))
        assertEquals("1,08 m", RunningForm.Metric.STRIDE.format(recent.values[RunningForm.Metric.STRIDE]!!))
    }

    @Test
    fun `derive, sommaire et reponse de l'outil`() {
        val drifts = RunningForm.drifts(forms)
        assertEquals(listOf("f1"), drifts.map { it.labelId })
        assertEquals("temps au sol +12 ms, cadence −4 pas/min (1 sortie)", RunningForm.driftSummary(drifts))
        assertEquals("12 oct. · SL 14 km (1 h 20) : temps au sol +12 ms, cadence −4 pas/min", RunningForm.driftLine(drifts[0]))
        assertEquals(
            "4 sorties analysées sur 8 semaines ; footings récents à 5:35 /km : 163 pas/min, temps au sol 278 ms ; fin de sortie : temps au sol +12 ms, cadence −4 pas/min (1 sortie)",
            RunningForm.headline(forms, today),
        )
        assertEquals(null, RunningForm.headline(listOf(forms.last()), today))
        val text = RunningForm.describe(forms, today)
        assertTrue(text, text.contains("- 2026-10-12 · SL 14 km · 1 h 20 · 5:30 /km · oui · 164 · 276 · 8,6 · 7,8 · 1,10 · sol +12 ms, cadence −4 pas/min"))
        // Détail sur 8 semaines par défaut, 4 sur demande ; la sortie sans dynamiques n'apparaît pas.
        assertTrue(text, text.contains("pas de capteur POD") && text.contains(today.minusDays(35).toString()) && !text.contains(today.minusDays(20).toString()))
        assertFalse(RunningForm.describe(forms, today, detailSince = today.minusWeeks(4)).contains(today.minusDays(35).toString()))
        // Outil réservé aux modes où il sert : ni check-in (modèle léger) ni briefing de course.
        assertTrue(ToolScope.allowsLocal(AgentMode.CHAT, LocalTools.GET_RUNNING_FORM))
        assertTrue(ToolScope.allowsLocal(AgentMode.MONTHLY, LocalTools.GET_RUNNING_FORM))
        assertFalse(ToolScope.allowsLocal(AgentMode.CHECKIN, LocalTools.GET_RUNNING_FORM))
        assertFalse(ToolScope.allowsLocal(AgentMode.RACE, LocalTools.GET_RUNNING_FORM))
    }
}
