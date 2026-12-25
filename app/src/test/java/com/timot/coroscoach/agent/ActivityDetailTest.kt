package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.WellnessEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Formats COROS constatés le 16/10/2026 par la sonde (valeurs d'exemple). */
class ActivityDetailTest {
    private val run = ActivityLogEntity("1", "2026-10-15", "Outdoor Run", "EF 30'", durationSeconds = 1784, sportType = "100")

    private val detail = """
        🏃 Outdoor Run Activity Details
        ========================================

        Workout Time: 29:44
        Distance: 5.31 km
        Average Pace: 5:36 /km
        Adjusted Pace: 5:34 /km
        Average Heart Rate: 139 bpm
        Average Cadence: 162 spm
        Average Stride Length: 1.10 m
        Average Power: 284 W
        Training Load: 42
        Aerobic TE: 2.1
        Anaerobic TE: 0.0
        Training Focus: Base
        Performance: Good
        Perceived Effort: Very Easy
    """.trimIndent()

    @Test
    fun `fiche de seance COROS`() {
        val d = ActivityDetailParser.parse(detail, run)
        assertEquals(42, d.corosLoad)
        assertEquals(2.1, d.aerobicTe!!, 0.001)
        assertEquals(0.0, d.anaerobicTe!!, 0.001)
        assertEquals("Base", d.focus)
        assertEquals("Very Easy", d.perceivedEffort)
        assertEquals(162, d.avgCadence)
        assertEquals(1.10, d.avgStrideM!!, 0.001)
        assertEquals(284, d.avgPower)
        assertEquals(334, d.adjustedPaceSec)
        assertEquals("charge COROS 42, effet aérobie 2,1 / anaérobie 0,0, type Base, forme Good, ressenti COROS Very Easy", ActivityDetailParser.describe(d))
    }

    @Test
    fun `ressenti COROS vers RPE`() {
        assertEquals(2, ActivityDetailParser.rpe("Very Easy"))
        assertEquals(3, ActivityDetailParser.rpe("Easy"))
        assertEquals(5, ActivityDetailParser.rpe("Moderate"))
        assertEquals(7, ActivityDetailParser.rpe("Hard"))
        assertEquals(9, ActivityDetailParser.rpe("Very Hard"))
        assertEquals(6, ActivityDetailParser.rpe("6/10"))
        assertNull(ActivityDetailParser.rpe(null))
        assertNull(ActivityDetailParser.rpe("—"))
    }

    private fun lap(pace: Int, hr: Int, km: Double = 1.0, ground: Int = 270, cadence: Int = 164) =
        """{"distance":${(km * 100000).toInt()},"time":${pace * km},"avgPace":$pace,"adjustedPace":$pace,"avgHr":$hr,"avgPower":280,"avgCadence":$cadence,"groundTime":$ground,"avgStrideLength":110,"strideHeight":88}"""

    private fun laps(type: Int, list: List<String>) = """{"type":$type,"laps":[${list.joinToString(",")}]}"""

    @Test
    fun `sortie longue, decouplage et foulee en fin de sortie`() {
        // 12 km à 5:30 : FC qui monte de 140 à 152, temps au sol qui monte, cadence qui baisse.
        val km = (0 until 12).map { i -> lap(330, 140 + i, ground = 265 + i * 2, cadence = 168 - i / 2) }
        val text = """{"source":"activityDetail","lapGroups":[${laps(10, km)},${laps(2, listOf(lap(330, 146, km = 12.0)))}]}"""
        val groups = LapAnalysis.groups(text)
        assertEquals(12, groups.getValue(10).size)
        val r = LapAnalysis.analyze(groups.getValue(10))!!
        assertTrue(r.text, r.decouplingPct!! in 3.0..6.0)
        assertTrue(r.text, r.text.contains("Découplage"))
        assertTrue(r.text, r.text.contains("temps au sol 26") && r.text.contains("cadence"))
        assertNotNull(r.efficiency)
    }

    @Test
    fun `fractionne, regularite et perte d'allure`() {
        val structured = listOf(
            lap(450, 120), lap(255, 160, km = 0.4), lap(420, 130, km = 0.2), lap(258, 164, km = 0.4), lap(420, 132, km = 0.2),
            lap(262, 167, km = 0.4), lap(420, 134, km = 0.2), lap(268, 169, km = 0.4), lap(450, 125),
        )
        val km = (0 until 5).map { lap(330, 145) }
        val r = LapAnalysis.analyze(LapAnalysis.groups("""{"lapGroups":[${laps(10, km)},${laps(1, structured)}]}""").let { it.getValue(10) }, LapAnalysis.groups("""{"lapGroups":[${laps(1, structured)}]}""").getValue(1), isKey = true)!!
        assertTrue(r.text, r.text.contains("Fractionné : 4 répétitions"))
        assertTrue(r.text, r.text.contains("dérive 9 bpm"))
        assertNull(r.efficiency) // pas d'indice d'efficacité sur une séance clé
        assertTrue(r.text, r.text.contains("Temps de travail : 7 min cumulées sur 4 répétitions."))
    }

    @Test
    fun `seance structuree, etapes dans les tours de la montre`() {
        // Format constaté le 20/10/2026 (3 x 2000 m) : étapes dans le type 2 ; tranches de 5 et 10 km (11, 12) qui
        // reprennent les étapes sans distance ni allure ; séance entière (-1).
        val steps = listOf(lap(328, 142, km = 4.58), lap(260, 172, km = 2.0), lap(344, 166, km = 0.35), lap(260, 175, km = 2.0), lap(417, 162, km = 0.29), lap(259, 179, km = 2.0), lap(331, 162, km = 1.81))
        val blank = steps.map { it.replace(Regex(""""distance":\d+"""), "\"distance\":0").replace(Regex(""""avgPace":\d+"""), "\"avgPace\":0") }
        val km = (0 until 13).map { lap(300, 160) }
        val text = """{"lapGroups":[${laps(11, blank)},${laps(12, blank)},${laps(10, km)},${laps(2, steps)},${laps(-1, listOf(lap(314, 158, km = 13.2)))}]}"""
        val (kmLaps, structured) = LapAnalysis.split(text)
        assertEquals(13, kmLaps.size)
        assertEquals(7, structured.size)
        assertEquals(listOf(2000.0, 2000.0, 2000.0), LapAnalysis.workLaps(structured).map { it.distanceM })
        assertTrue(LapAnalysis.isBlank(LapAnalysis.groups(text).getValue(12)))
        // Sortie sans répétitions : les tours de la montre (un seul ici) ne remplacent pas les tours au km.
        assertTrue(LapAnalysis.split("""{"lapGroups":[${laps(10, km)},${laps(2, listOf(lap(300, 160, km = 13.0)))}]}""").second.isEmpty())
    }

    @Test
    fun `sortie libre, tours au km dans les tours de la montre`() {
        // Format constaté le 21/10/2026 (« Lyon Course ») : pas de type 10, un tour de montre par km (type 2).
        val auto = (0 until 8).map { lap(338, 134 + it) } + lap(342, 145, km = 0.87)
        val text = """{"lapGroups":[${laps(2, auto)},${laps(11, listOf(lap(338, 140, km = 5.0), lap(342, 145, km = 3.87)))},${laps(-1, listOf(lap(339, 140, km = 8.87)))}]}"""
        val (km, structured) = LapAnalysis.split(text)
        assertEquals(9, km.size)
        assertTrue(structured.isEmpty())
        assertNotNull(LapAnalysis.analyze(km)!!.decouplingPct)
        // Tours manuels qui ne font pas 1 km : pas pris pour des tours au km.
        assertTrue(LapAnalysis.split("""{"lapGroups":[${laps(2, listOf(lap(338, 140, km = 3.0), lap(338, 140, km = 5.87)))}]}""").first.isEmpty())
        assertEquals("", LapAnalysis.store(emptyList()))
        assertTrue(LapAnalysis.needsReread(null) && LapAnalysis.needsReread("[]"))
        assertFalse(LapAnalysis.needsReread("") || LapAnalysis.needsReread(LapAnalysis.store(LapAnalysis.split(text).first)))
        assertTrue(LapAnalysis.needsReread("", recent = true))
    }

    /** Tour au format du 17/12/2026 : [mode] 0 automatique, 1 manuel, sinon étape (2 travail, 3 repos, 4 échauffement, 5 retour au calme). */
    private fun step(mode: Int, pace: Int, hr: Int, km: Double, cadence: Int = 164) = lap(pace, hr, km, cadence = cadence).dropLast(1) + ""","mode":$mode}"""

    private fun watch(steps: List<String>) = LapAnalysis.split("""{"lapGroups":[${laps(2, steps)},${laps(-1, listOf(lap(300, 155, km = 10.0)))}]}""")

    @Test
    fun `fractionne en 1000 m au format du 17 decembre, etapes pas prises pour des tours au km`() {
        val reps = (0 until 6).flatMap { listOf(step(2, 245, 168 + it, 1.0, cadence = 176), step(3, 400, 150, 0.2)) }
        val (km, structured) = watch(listOf(step(4, 340, 138, 2.0)) + reps + step(5, 350, 148, 1.0))
        assertEquals(0 to 14, km.size to structured.size)
        val r = LapAnalysis.analyze(km, structured, isKey = true, title = "6 x 1000 m", run = true)!!
        assertTrue(r.text, r.text.contains("Fractionné : 6 répétitions à 4:05/km"))
        // Le retour au calme n'est pas une fin de sortie fatiguée.
        assertFalse(r.text, r.text.contains("Foulée, début → fin"))
        assertTrue(r.text, r.text.contains("Étapes : 2,0 km 5:40 138 · 1,0 km 4:05 168 · 200 m 6:40 150 · 1,0 km 4:05 169 · "))
    }

    @Test
    fun `tempo en trois etapes au format du 17 decembre, tours gardes`() {
        val (km, structured) = watch(listOf(step(4, 330, 140, 2.0), step(2, 262, 168, 6.0), step(5, 345, 150, 2.0)))
        assertEquals(0 to 3, km.size to structured.size)
        assertTrue(LapAnalysis.isContinuous(km, structured))
        val r = LapAnalysis.analyze(km, structured, isKey = true, title = "Tempo 6 km", run = true)!!
        assertEquals("Étapes : 2,0 km 5:30 140 · 6,0 km 4:22 168 · 2,0 km 5:45 150 (distance, allure/km, FC)", r.text)
        // Le recalage des allures y retrouve le bloc de travail.
        assertEquals(listOf(6000.0), PaceDrift.work(LapAnalysis.decode(LapAnalysis.store(structured))).map { it.distanceM })
        // Sortie libre avec un tour manuel : toujours lue au km.
        val (free, none) = watch(List(5) { step(0, 340, 140, 1.0) } + step(1, 340, 141, 0.9) + step(0, 345, 142, 0.32))
        assertEquals(7 to 0, free.size to none.size)
    }

    @Test
    fun `reponse de tours illisible, seance laissee a relire`() {
        assertTrue(LapAnalysis.readable("""{"lapGroups":[]}"""))
        assertTrue(LapAnalysis.readable("""Résultat : {"lapGroups":[${laps(10, listOf(lap(330, 145)))}]}"""))
        assertFalse(LapAnalysis.readable("Too many requests, retry later"))
        assertFalse(LapAnalysis.readable("""{"message":"activity not processed"}"""))
        assertFalse(LapAnalysis.readable("""{"lapGroups":[{"type":10,"laps":["""))
    }

    private fun analyzeStructured(structured: List<String>, title: String, run: Boolean = true): LapAnalysis.Result {
        val km = (0 until 5).map { lap(330, 145) }
        val groups = LapAnalysis.groups("""{"lapGroups":[${laps(10, km)},${laps(1, structured)}]}""")
        return LapAnalysis.analyze(groups.getValue(10), groups.getValue(1), isKey = true, title = title, run = run)!!
    }

    @Test
    fun `VMA, temps de travail cumule face au repere`() {
        // 6 x 3 min à 3:30/km, récupération trottinée de 200 s.
        val reps = (0 until 6).flatMap { i -> listOfNotNull(lap(210, 172, km = 180 / 210.0), lap(400, 140, km = 0.5).takeIf { i < 5 }) }
        val structured = listOf(lap(360, 130, km = 2.0)) + reps + lap(360, 130)
        val r = analyzeStructured(structured, "VMA 6 x 3'")
        assertTrue(r.text, r.text.contains("Temps de travail : 18 min cumulées sur 6 répétitions, dans le repère pour une séance de VMA (10 à 18 min)."))
        assertTrue(r.text, !r.text.contains("Récupérations"))
        // Vélo : pas de repère VMA, seulement le temps de travail.
        assertTrue(analyzeStructured(structured, "VMA 6 x 3'", run = false).text.contains("Temps de travail : 18 min cumulées sur 6 répétitions.\n"))
    }

    @Test
    fun `seuil, pas de repere VMA`() {
        val reps = (0 until 3).flatMap { i -> listOfNotNull(lap(250, 165, km = 2.4), lap(400, 140, km = 0.5).takeIf { i < 2 }) }
        val r = analyzeStructured(listOf(lap(360, 130, km = 2.0)) + reps + lap(360, 130), "3 x 10' seuil")
        assertTrue(r.text, r.text.contains("Temps de travail : 30 min cumulées sur 3 répétitions.\n"))
        assertTrue(r.text, !r.text.contains("VMA"))
    }

    @Test
    fun `30-30, recuperation en marchant signalee`() {
        // 10 x 30 s à 3:20/km ; récupérations de 30 s à 12:00/km (marche).
        fun session(recoveryPace: Int) = listOf(lap(360, 130, km = 2.0)) +
            (0 until 10).flatMap { i -> listOfNotNull(lap(200, 170, km = 0.15), lap(recoveryPace, 140, km = 30.0 / recoveryPace).takeIf { i < 9 }) } +
            lap(360, 130)
        val walked = analyzeStructured(session(720), "30/30")
        assertTrue(walked.text, walked.text.contains("Temps de travail : 5 min cumulées sur 10 répétitions, en dessous du repère pour une séance de VMA (10 à 18 min)."))
        assertTrue(walked.text, walked.text.contains("Récupérations : 9 sur 9 à l'arrêt ou en marchant"))
        // Trottinées à 7:00/km : rien à signaler.
        assertTrue(!analyzeStructured(session(420), "30/30").text.contains("Récupérations"))
    }

    @Test
    fun `sante du jour et heure de coucher`() {
        val sections = mapOf(
            SnapshotSection.DAILY_HEALTH to """
                Daily Health Data — Last 7 days | Resting HR: 44 bpm
                --- 20261015 ---
                Steps: 7,399 | Calories: 771 kcal | Exercise: 29 min | Floors: 17
                Stress: Avg 29
                Sleep Summary:
                  Total: 9h 2min | Deep: 1h 27min
                  Sleep HR: Avg 48 bpm | Min 38 bpm | Max 78 bpm
            """.trimIndent(),
            SnapshotSection.SLEEP to "2026-10-15\nSleep Score: 87\nMain Sleep (asleep): 9h 2min\nMain Sleep Window: 2026-10-15 00:24 - 2026-10-15 09:40",
        )
        val m = MetricsParser.parse(sections).getValue("2026-10-15")
        assertEquals(7399, m.steps)
        assertEquals(29, m.stressAvg)
        assertEquals(48, m.sleepHrAvg)
        assertEquals(38, m.sleepHrMin)
        assertEquals("00:24", m.sleepStart)
    }

    /** Format de COROS depuis le 17/12/2026 : stress et FC de repos dans la santé du jour. */
    @Test
    fun `sante du jour - stress et FC de repos, format du 17-12-2026`() {
        val text = """
            Daily Health Data — Last 7 days | Resting HR (current): 47 bpm | HRV Baseline: 60 ms
            Note: sleep entries are dated by their wake-up day.

            --- 20261217 ---
            Steps: 120 | Calories: 20 kcal | Exercise: 0 min
            Average Stress: 18
            Relaxed: No data
            Heart Rate: Avg 48 bpm | Min 37 bpm | Max 64 bpm
            Test RHR: 46 bpm
            Sleep Summary:
              Total: 7h 40min | Deep: 1h 10min
              Sleep HR: Avg 45 bpm | Min 37 bpm | Max 66 bpm

            --- 20261216 ---
            Steps: 9,300 | Calories: 800 kcal | Exercise: 40 min | Floors: 3
            Average Stress: 31
            Heart Rate: Avg 60 bpm | Min 37 bpm | Max 150 bpm
        """.trimIndent()
        val health = MetricsParser.parse(mapOf(SnapshotSection.DAILY_HEALTH to text))
        val today = health.getValue("2026-12-17")
        assertEquals(listOf(120, 18, 46, 45, 37), listOf(today.steps, today.stressAvg, today.restingHr, today.sleepHrAvg, today.sleepHrMin))
        assertEquals(31, health.getValue("2026-12-16").stressAvg)
        // Jour sans mesure : rien, ni la valeur « current » de l'en-tête, ni la FC moyenne.
        assertEquals(null, health.getValue("2026-12-16").restingHr)
        assertEquals(mapOf("2026-12-17" to 46), MetricsParser.parse(mapOf(SnapshotSection.RESTING_HR to text)).mapValues { it.value.restingHr })
    }

    @Test
    fun `cafeine comparee a l'heure de coucher`() {
        val tea16 = WellnessEntity(date = "2026-10-15", habitsLogged = true, caffeineSources = "the", caffeineLastHour = 16)
        // Couché à 00:30 : 8 h 30 avant → tardive ; couché à 22:00 : 6 h avant → tardive ; café à 14 h et coucher 00:30 : 10 h 30 → non.
        assertEquals(true, HabitInsights.has(tea16, HabitInsights.Habit.LATE_CAFFEINE, "00:30"))
        assertEquals(true, HabitInsights.has(tea16, HabitInsights.Habit.LATE_CAFFEINE, "22:00"))
        assertEquals(false, HabitInsights.has(tea16.copy(caffeineLastHour = 14), HabitInsights.Habit.LATE_CAFFEINE, "00:30"))
        // Sans heure de coucher : 23 h par défaut, 14 h → 9 h avant → non tardive.
        assertEquals(false, HabitInsights.has(tea16.copy(caffeineLastHour = 14), HabitInsights.Habit.LATE_CAFFEINE))
        assertEquals(24 * 60 + 30, HabitInsights.bedtimeMinutes("00:30"))
    }

    @Test
    fun `FC nocturne en hausse, alerte du check-in`() {
        val r = Readiness(sleepHr = 54, sleepHrAvg = 48.5)
        assertTrue(r.alerts().any { it.startsWith("FC pendant le sommeil élevée (54 bpm") })
        assertTrue(Readiness(sleepHr = 50, sleepHrAvg = 48.5).alerts().none { it.startsWith("FC pendant le sommeil") })
    }

    @Test
    fun `charge COROS des seances, signal en plus de Foster`() {
        val today = LocalDate.of(2026, 10, 16)
        // 4 semaines à ~200 par semaine, puis 7 derniers jours à 400.
        val details = (1..35).map { i ->
            val date = today.minusDays(i.toLong() - 1)
            ActivityDetailEntity("a$i", date.toString(), corosLoad = if (i <= 7) 57 else 29)
        }
        val report = LoadMonitor.compute(emptyList<DailyMetricEntity>(), emptyList(), emptyList(), today, details)
        assertEquals(399, report.corosWeekLoad)
        assertTrue(report.signals.toString(), report.signals.any { it.text.startsWith("Charge COROS des séances") && it.level == LoadMonitor.Level.ALERT })
        assertTrue(LoadMonitor.describe(report).contains("Charge COROS des séances sur 7 j : 399"))
    }

    @Test
    fun `agenda, un evenement deja signale ne revient pas meme si la seance change`() {
        val c = AgendaConflict(LocalDate.of(2026, 10, 20), listOf("Mariage (journée entière)"), listOf("SL 1h30"))
        assertTrue(c.copy(workouts = listOf("Footing 40'")).seenIn(setOf(c.eventKey)))
        // Clé enregistrée par l'ancienne version (avec les séances) : reconnue aussi.
        assertTrue(c.seenIn(setOf(c.key)))
        org.junit.Assert.assertFalse(c.copy(reasons = listOf("Voyage")).seenIn(setOf(c.eventKey)))
    }
}
