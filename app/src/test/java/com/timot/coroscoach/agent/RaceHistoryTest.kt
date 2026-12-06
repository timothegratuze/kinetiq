package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RaceHistoryTest {
    private val today = LocalDate.of(2026, 10, 23)
    private val semi = RaceEntity(id = 1, name = "Semi de Barcelone", date = "2025-02-16", distanceKm = 21.0975, officialSeconds = 5760, resultSeconds = 5771)

    @Test
    fun `temps saisis, h mm ou mm ss selon la distance`() {
        assertEquals(5760, RaceHistory.parseTime("1:36", 21.0975))
        assertEquals(2472, RaceHistory.parseTime("41:12", 10.0))
        assertEquals(5772, RaceHistory.parseTime("1:36:12"))
        assertEquals(5760, RaceHistory.parseTime("1h36"))
        assertEquals(5772, RaceHistory.parseTime("1h36'12"))
        assertEquals(5772, RaceHistory.parseTime("1 h 36:12"))
        assertEquals(7200, RaceHistory.parseTime("2h"))
        assertEquals(2472, RaceHistory.parseTime("41'12''"))
        assertEquals(2700, RaceHistory.parseTime("45 min"))
        assertEquals(96, RaceHistory.parseTime("1:36"))
        assertNull(RaceHistory.parseTime("vite"))
        assertNull(RaceHistory.parseTime(""))
    }

    @Test
    fun `temps de triathlon, total et intermediaires`() {
        val m = RaceHistory.TriFormat.M
        assertEquals(9660, RaceHistory.parseTime("2:41", m.totalKm, RaceHistory.Leg.TRIATHLON))
        assertEquals(1690, RaceHistory.parseTime("28:10", m.swimKm, RaceHistory.Leg.SWIM))
        assertEquals(4500, RaceHistory.parseTime("1:15", m.bikeKm, RaceHistory.Leg.BIKE))
        assertEquals(125, RaceHistory.parseTime("2:05", null, RaceHistory.Leg.TRANSITION))
        assertEquals(2675, RaceHistory.parseTime("44:35", m.runKm, RaceHistory.Leg.RUN))
    }

    @Test
    fun `equivalences de Riegel depuis le temps officiel`() {
        assertEquals(5760, RaceHistory.time(semi))
        assertEquals("Équivaut à : 5 km 20:50 · 10 km 43:30 · Marathon 3:20:00", RaceHistory.equivalenceText(semi))
        assertEquals("1:36:00 officiel (montre 1:36:11)", RaceHistory.timeLabel(semi))
        assertEquals("4:33 /km", RaceHistory.pace(semi))
        assertEquals("Semi", RaceHistory.distanceLabel(semi))
        val tenK = RaceEntity(name = "Cursa", date = "2025-11-16", distanceKm = 10.0, resultSeconds = 2472, resultPace = "4:07 /km")
        assertEquals("Équivaut à : 5 km 19:45 · Semi 1:31:00 · Marathon 3:09:30", RaceHistory.equivalenceText(tenK))
        assertEquals("41:12 montre", RaceHistory.timeLabel(tenK))
        assertEquals("4:07 /km", RaceHistory.pace(tenK))
        // Exposant personnel plus élevé : marathon plus lent.
        assertTrue(RaceHistory.equivalents(tenK, 1.10).last().seconds > RaceHistory.equivalents(tenK).last().seconds)
    }

    @Test
    fun `pas d'equivalence pour un trail ni sans temps`() {
        assertNull(RaceHistory.equivalenceText(RaceEntity(name = "Trail de Collserola", date = "2025-05-01", distanceKm = 21.0, officialSeconds = 8000)))
        assertNull(RaceHistory.equivalenceText(RaceEntity(name = "Cros", date = "2025-05-01", sport = "trail", distanceKm = 8.0, officialSeconds = 2000)))
        assertNull(RaceHistory.equivalenceText(RaceEntity(name = "10 km", date = "2025-05-01", distanceKm = 10.0)))
        assertEquals("Trail 21 km", RaceHistory.distanceLabel(RaceEntity(name = "Trail de Collserola", date = "2025-05-01", distanceKm = 21.0)))
    }

    @Test
    fun `trail au km-effort, categorie ITRA et equivalences`() {
        val trail = RaceEntity(
            id = 7, name = "Trail de Collserola", date = "2025-05-01", sport = RaceHistory.SPORT_TRAIL,
            distanceKm = 30.0, elevationGainM = 1500, officialSeconds = 13800,
        )
        assertEquals(RaceHistory.Kind.TRAIL, RaceHistory.kind(trail))
        assertEquals(45.0, RaceHistory.effortKm(trail)!!, 0.001)
        assertEquals("Trail 30 km · 1 500 m D+ (45 km-effort)", RaceHistory.distanceLabel(trail))
        assertEquals("5:07 /km-effort", RaceHistory.pace(trail))
        // 40 km-effort, trop proche des 45 de la course, n'est pas proposé.
        assertEquals("Ordre de grandeur : 20 km-effort 1 h 35 · 60 km-effort 5 h 10 · 100 km-effort 8 h 55", RaceHistory.equivalenceText(trail))
        val records = RaceHistory.trailRecords(listOf(trail, trail.copy(id = 8, officialSeconds = 15000), trail.copy(id = 9, elevationGainM = null)))
        assertEquals(setOf(RaceHistory.TrailSize.S), records.keys)
        assertEquals(7L, records.getValue(RaceHistory.TrailSize.S).id)
        assertEquals(
            "S (45 à 74 km-effort) : 5:07 /km-effort · Trail de Collserola (30 km, 1 500 m D+), 3:50:00",
            RaceHistory.trailLine(RaceHistory.TrailSize.S, trail),
        )
        // Temps saisi « 3:50 » lu en heures grâce au km-effort ; objectif en allure au km-effort.
        assertEquals(13800, RaceHistory.parseTime("3:50", RaceHistory.parsingKm(trail)))
        assertEquals("6:00 /km-effort", RaceHistory.goalPace(trail.copy(goal = "4:30:00")))
        // Nom de trail dans le calendrier COROS : type et D+ repris.
        val detected = RaceDetector.detect(listOf(PlanRow("Ultra Trail Montseny 30 km 1500 D+", "2026-11-01", "", isoDate = "2026-11-01"))).single()
        assertEquals(RaceHistory.SPORT_TRAIL to 1500, detected.sport to detected.elevationGainM)
        assertEquals(1200, RaceDetector.elevationGain("Trail des Calanques, D+ 1 200 m"))
        assertEquals(1500, RaceHistory.parseGain("1 500"))
        assertNull(RaceHistory.parseGain("30046:50"))
        assertNull(RaceHistory.parseGain("45000"))
        assertNull(RaceDetector.elevationGain("10 km de Sants"))
    }

    @Test
    fun `triathlon, ordre de grandeur entre formats et temps intermediaires`() {
        val tri = RaceEntity(
            name = "Triathlon de Barcelone", date = "2025-10-05", sport = RaceHistory.SPORT_TRIATHLON, triFormat = "m",
            officialSeconds = 9690, swimSeconds = 1690, t1Seconds = 125, bikeSeconds = 4500, t2Seconds = 70, runSeconds = 2675,
        )
        assertTrue(RaceHistory.isTriathlon(tri))
        assertFalse(GoalSuggestion.isRoadRun(tri))
        assertEquals("Ordre de grandeur : XS 40 min · S (sprint) 1 h 20 · L / 70.3 5 h 25 · XL / Ironman 11 h 20", RaceHistory.equivalenceText(tri))
        assertEquals("Nage 28:10 · T1 2:05 · Vélo 1:15:00 · T2 1:10 · Course 44:35", RaceHistory.splits(tri))
        assertEquals("Triathlon M (olympique)", RaceHistory.distanceLabel(tri))
        assertNull(RaceHistory.pace(tri))
        // Un triathlon n'est ni un record sur route ni une course de l'écart aux prédictions.
        assertEquals(emptyMap<RaceResults.Standard, RaceEntity>(), RaceResults.records(listOf(tri.copy(distanceKm = 10.0))))
        assertFalse(PredictionCheck.eligible(tri.copy(distanceKm = 10.0)))
        assertEquals("Triathlon de Barcelone", RaceHistory.triRecords(listOf(tri)).getValue(RaceHistory.TriFormat.M).name)
        // Triathlon repéré au nom dans le calendrier COROS.
        assertEquals(RaceHistory.SPORT_TRIATHLON, RaceDetector.detect(listOf(PlanRow("Triathlon de Sitges", "2026-11-01", "", isoDate = "2026-11-01"))).single().sport)
    }

    @Test
    fun `records au temps officiel, meilleure performance et section du coach`() {
        val tenK = RaceEntity(id = 2, name = "Cursa", date = "2025-11-16", distanceKm = 10.0, resultSeconds = 2472)
        val slow = RaceEntity(id = 3, name = "Bombers", date = "2026-04-12", distanceKm = 10.0, resultSeconds = 2400, officialSeconds = 2520)
        val upcoming = RaceEntity(id = 4, name = "Cursa 2026", date = "2026-11-15", distanceKm = 10.0, goal = "41:30")
        val races = listOf(semi, tenK, slow, upcoming)
        assertEquals("Cursa", RaceResults.records(races).getValue(RaceResults.Standard.TEN).name)
        assertEquals(listOf(3L, 2L, 1L), RaceHistory.entries(races, today).map { it.id })
        val best = RaceHistory.best(races)!!
        assertEquals("Cursa", best.race.name)
        assertEquals(
            """
            3 course(s) avec un temps, du 2025-02-16 au 2026-04-12 ; 1 sans temps officiel (temps montre retenu).
            Records sur route : 10 km 41:12 (Cursa, 2025-11-16) · Semi 1:36:00 (Semi de Barcelone, 2025-02-16)
            Meilleure performance sur route (Riegel, exposant 1,06) : Cursa (16 nov. 2025), 41:12 sur 10 km.
            """.trimIndent(),
            RaceHistory.describe(races, null, today),
        )
        assertNull(RaceHistory.describe(listOf(upcoming), null, today))
    }

    @Test
    fun `series du graphique d'evolution`() {
        val tenK = RaceEntity(id = 2, name = "Cursa", date = "2025-11-16", distanceKm = 10.0, resultSeconds = 2472)
        val slow = RaceEntity(id = 3, name = "Bombers", date = "2026-04-12", distanceKm = 10.0, officialSeconds = 2520)
        val trail = RaceEntity(id = 4, name = "Trail de Collserola", date = "2025-05-01", sport = "trail", distanceKm = 30.0, elevationGainM = 1500, officialSeconds = 13800)
        val tri = RaceEntity(id = 5, name = "Triathlon de Barcelone", date = "2025-10-05", triFormat = "m", officialSeconds = 9690)
        val ignored = RaceEntity(id = 6, name = "Ignorée", date = "2025-06-01", distanceKm = 10.0, resultSeconds = 2300, dismissed = true)
        // Course C et accompagnement : pas courues pour le temps, hors de l'évolution.
        val walk = RaceEntity(id = 7, name = "Cursa i Caminada", date = "2026-10-24", distanceKm = 10.0, resultSeconds = 4039, priority = com.timot.coroscoach.data.db.RacePriority.C)
        val paced = RaceEntity(id = 8, name = "Cros de Sants", date = "2026-10-18", distanceKm = 10.0, resultSeconds = 2650, goal = "accompagnement")
        val series = RaceHistory.progress(listOf(semi, tenK, slow, trail, tri, ignored, walk, paced))
        assertEquals(listOf(RaceHistory.TEN_K_KEY, "TEN", "HALF", "trail", "tri_m"), series.map { it.key })
        assertEquals(listOf(2611, 2472, 2520), series[0].points.map { it.second })
        assertEquals("2 courses ; meilleure : 41:12 (16 nov. 2025) ; dernière : 42:00, +0:48.", RaceHistory.progressVerdict(series[1]))
        assertEquals("1 course : 5:07 /km-effort (1 mai 2025).", RaceHistory.progressVerdict(series[3]))
        // Graduations en minutes rondes : 40:00, 42:00, 44:00, 46:00.
        assertEquals(listOf(2400f, 2520f, 2640f, 2760f), com.timot.coroscoach.ui.charts.durationTicks(2400f, 2700f))
    }

    @Test
    fun `selecteur, chiffres de tete et objectif de la prochaine course`() {
        val tenK = RaceEntity(id = 2, name = "Cursa", date = "2025-11-16", distanceKm = 10.0, resultSeconds = 2472)
        val slow = RaceEntity(id = 3, name = "Bombers", date = "2026-04-12", distanceKm = 10.0, officialSeconds = 2520)
        val trail = RaceEntity(id = 4, name = "Trail de Collserola", date = "2025-05-01", sport = "trail", distanceKm = 30.0)
        val tri = RaceEntity(id = 5, name = "Triathlon de Barcelone", date = "2025-10-05", triFormat = "m", officialSeconds = 9690)
        val next = RaceEntity(id = 6, name = "Cursa 2026", date = "2026-11-15", distanceKm = 10.0, goal = "41:30")
        val races = listOf(semi, tenK, slow, trail, tri, next)
        val choices = RaceHistory.choices(races, today)
        assertEquals(listOf("all", "TEN", "HALF", "trail", "tri_m"), choices.map { it.key })
        assertEquals(listOf("Toutes", "10 km", "Semi", "Trail", "Triathlon M"), choices.map { it.label })
        assertTrue(RaceHistory.matches(tenK, "TEN"))
        assertFalse(RaceHistory.matches(semi, "TEN"))
        assertTrue(RaceHistory.matches(trail, "trail"))
        assertTrue(RaceHistory.matches(tri, "tri_m"))
        assertFalse(RaceHistory.matches(next.copy(sport = "trail"), "TEN"))

        val progress = RaceHistory.progress(races)
        val ten = RaceHistory.summary(progress.first { it.key == "TEN" }, 2, today)
        assertEquals(2472 to 2520, ten.record!!.second to ten.last!!.second)
        assertNull(ten.yearDelta)
        // Équivalent 10 km : 41:12 sur les 12 derniers mois, 43:31 (le semi) sur les 12 d'avant.
        assertEquals(-139, RaceHistory.summary(progress.first { it.key == RaceHistory.TEN_K_KEY }, 3, today).yearDelta)

        assertEquals(2490 to "objectif Cursa 2026", RaceHistory.goalLine(races, "TEN", today))
        assertEquals(2490, RaceHistory.goalLine(races, RaceHistory.ALL_KEY, today)!!.first)
        assertNull(RaceHistory.goalLine(races, "HALF", today))
        assertEquals("1h05", com.timot.coroscoach.ui.charts.minuteTick(3900f))
        assertEquals("45'", com.timot.coroscoach.ui.charts.minuteTick(2700f))
        assertEquals("5:30", com.timot.coroscoach.ui.charts.minuteTick(330f))
    }

    @Test
    fun `candidats retrouves dans l'historique COROS`() {
        fun run(id: String, date: String, title: String, km: Double, seconds: Int) = ActivityLogEntity(id, date, "Outdoor Run", title, seconds, km)
        val activities = listOf(
            run("1", "2025-11-16", "Cursa dels Nassos", 10.02, 2472),
            run("2", "2025-11-20", "Barcelone Course", 10.0, 3150),
            run("3", "2025-02-16", "Barcelone Course", 21.1, 5760),
            run("4", "2025-03-01", "Footing", 8.0, 2640),
            run("5", "2025-03-03", "Footing", 8.0, 2640),
            run("6", "2025-03-05", "Footing", 8.0, 2640),
            run("7", "2025-03-07", "Footing", 8.0, 2640),
            ActivityLogEntity("8", "2025-10-05", "Triathlon", "Triathlon", 9700, 51.5),
            ActivityLogEntity("9", "2025-10-12", "Road Bike", "Sortie vélo", 7200, 60.0),
            run("10", "2026-04-12", "Cursa Bombers", 10.0, 2400),
        )
        val known = listOf(RaceEntity(name = "Bombers", date = "2026-04-12", dismissed = true))
        val found = RaceFinder.candidates(activities, known)
        assertEquals(listOf("1", "8", "3"), found.map { it.activity.labelId })
        assertEquals("nom de course", found[0].reason)
        assertEquals("multisport", found[1].reason)
        assertEquals("distance Semi, allure 17 % plus rapide que d'habitude", found[2].reason)
        assertEquals(
            "Semi de Barcelone (16 févr. 2025), 1:36:00 : vaut 43:30 sur 10 km",
            RaceHistory.bestLine(RaceHistory.best(listOf(semi))!!),
        )
        assertEquals("2025-11-16 · Cursa dels Nassos · Outdoor Run · 10,02 km · 41:12 (4:07 /km) · nom de course", RaceFinder.line(found[0]))
    }
}
