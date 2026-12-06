package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.ui.FuelingTargets
import com.timot.coroscoach.weather.Daily
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.Hourly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Alertes de surcharge, météo des séances clés, zones COROS, ravitaillement, bilan mensuel. */
class TrainingSignalsTest {
    private val today = LocalDate.of(2026, 10, 15) // jeudi

    private fun act(id: String, daysAgo: Long, minutes: Int, title: String = "EF", sport: String = "Outdoor Run") =
        ActivityLogEntity(id, today.minusDays(daysAgo).toString(), sport, title, minutes * 60)

    /** Semaine type : EF 60' (RPE estimé 4), 6x1000 60' (séance clé, 7), EF 45' (4), SL 100' (7) = 1540. */
    private fun usualWeeks(fromDaysAgo: Long, toDaysAgo: Long) = (fromDaysAgo..toDaysAgo).mapNotNull { d ->
        when (d % 7) {
            0L -> act("ef$d", d, 60)
            2L -> act("q$d", d, 60, "6x1000 @ 3:45")
            4L -> act("e$d", d, 45)
            6L -> act("sl$d", d, 100, "SL 18 km")
            else -> null
        }
    }

    private fun debrief(id: String, daysAgo: Long, rpe: Int) = ActivityDebriefEntity(
        labelId = id, date = today.minusDays(daysAgo).toString(), sport = "Outdoor Run", title = "EF", stats = "", details = "",
        keySession = false, status = "local", rpe = rpe,
    )

    @Test
    fun `charge de seance avec RPE connu ou estime`() {
        val acts = listOf(act("a", 0, 60), act("b", 0, 50, "Musculation", "Strength"), act("c", 1, 100, "Footing"))
        val days = LoadMonitor.daily(acts, mapOf("a" to 6), today.minusDays(1), today)
        assertEquals(700.0, days[0].load, 0.1) // 100 min ≥ 90 : séance clé, RPE estimé 7
        assertEquals(60 * 6 + 50 * 5.0, days[1].load, 0.1)
        assertEquals(250.0, days[1].estimated, 0.1)
    }

    @Test
    fun `semaines regulieres, aucun signal`() {
        val metrics = (0L..27L).map { DailyMetricEntity(today.minusDays(it).toString(), hrv = 55, loadRatio = 1.1) }
        val r = LoadMonitor.compute(metrics, usualWeeks(0, 27), emptyList(), today)
        assertEquals(1540, r.weekLoad)
        assertEquals(1540, r.chronicWeekLoad)
        assertTrue(r.monotony!! < 1.0)
        assertEquals(emptyList<LoadMonitor.Signal>(), r.signals)
    }

    @Test
    fun `pic de charge, monotonie, contrainte, VFC en baisse et ratio COROS`() {
        // 7 derniers jours : une séance par jour, 80 ou 70 min à RPE 6 (débriefées).
        val spike = (0L..6L).map { act("s$it", it, if (it % 2 == 0L) 80 else 70) }
        val debriefs = (0L..6L).map { debrief("s$it", it, 6) }
        val metrics = (0L..27L).map {
            DailyMetricEntity(today.minusDays(it).toString(), hrv = if (it < 7) 50 else 60, loadRatio = if (it == 0L) 1.6 else 1.2)
        }
        val r = LoadMonitor.compute(metrics, usualWeeks(7, 27) + spike, debriefs, today)
        assertEquals(3180, r.weekLoad)
        val texts = r.signals.map { it.level to it.text }
        assertEquals(LoadMonitor.Level.ALERT to "Ratio de charge COROS 1,60 : charge aiguë très au-dessus de la charge chronique", texts[0])
        assertEquals(LoadMonitor.Level.ALERT to "Charge des 7 derniers jours à 163 % de ta moyenne sur 4 semaines", texts[1])
        assertTrue(texts.toString(), texts[2].first == LoadMonitor.Level.CAUTION && texts[2].second.startsWith("Monotonie"))
        assertTrue(texts.toString(), texts[3].second.startsWith("Contrainte (Foster) à "))
        assertEquals("VFC en baisse : 50 ms sur 7 nuits contre 58 sur 28 (−13 %)", texts[4].second)
        assertTrue(LoadMonitor.describe(r).contains("ALERTE : Ratio de charge COROS"))
        assertEquals("Alerte : Ratio de charge COROS 1,60 : charge aiguë très au-dessus de la charge chronique", LoadMonitor.notificationLines(r).first())
    }

    @Test
    fun `pic de seance face a la plus longue sortie des 30 jours precedents`() {
        fun run(id: String, daysAgo: Long, km: Double, sport: String = "Outdoor Run") =
            ActivityLogEntity(id, today.minusDays(daysAgo).toString(), sport, "Course", (km * 330).toInt(), km)
        // Sorties de 8 à 14 km sur 6 semaines, dont un vélo de 60 km (ignoré).
        val base = (8L..41L step 3).map { run("b$it", it, if (it % 2 == 0L) 8.0 else 14.0) } + run("v", 5, 60.0, "Road Bike")
        val calm = LoadMonitor.compute(emptyList(), base + run("r", 2, 15.0), emptyList(), today)
        assertTrue(calm.signals.none { it.kind == LoadMonitor.Kind.SPIKE }) // +7 % : sous le seuil
        assertEquals(15.0, calm.longestRun30Km!!, 0.01)
        assertTrue(LoadMonitor.describe(calm).contains("Plus longue sortie de course sur 30 jours : 15,0 km (au-delà de 16,5 km"))

        val spiked = LoadMonitor.compute(emptyList(), base + run("r", 2, 18.0), emptyList(), today)
        val signal = spiked.signals.single { it.kind == LoadMonitor.Kind.SPIKE }
        assertEquals(LoadMonitor.Level.CAUTION, signal.level)
        assertEquals("Sortie de 18,0 km le 13/10 : +29 % au-dessus de ta plus longue des 30 jours précédents (14,0 km)", signal.text)
        // Le double : alerte ; et le signal reste affiché en reprise, quand les ratios sont en sourdine.
        val doubled = LoadMonitor.compute(emptyList(), base + run("r", 0, 30.0), emptyList(), today)
        assertEquals(LoadMonitor.Level.ALERT, doubled.signals.single { it.kind == LoadMonitor.Kind.SPIKE }.level)
        val comeback = AthleteStatus.Guidance(
            AthleteStatus.Kind.RETURN, day = 3, title = "Reprise", advice = emptyList(),
            noIntensity = false, muteLoadSignals = true, mutePhysioAlerts = false, normalFrom = null,
        )
        val muted = LoadMonitor.forStatus(doubled, comeback)
        assertTrue(muted.signals.any { it.kind == LoadMonitor.Kind.SPIKE })
        // Historique de moins de 30 jours avant la sortie : pas de référence, pas de signal.
        val short = LoadMonitor.compute(emptyList(), listOf(run("a", 10, 8.0), run("r", 1, 16.0)), emptyList(), today)
        assertTrue(short.signals.none { it.kind == LoadMonitor.Kind.SPIKE })
        assertNull(short.longestRun30Km)
    }

    @Test
    fun `historique trop court, pas de charge chronique`() {
        val r = LoadMonitor.compute(emptyList(), usualWeeks(0, 13), emptyList(), today)
        assertNull(r.chronicWeekLoad)
        assertTrue(r.signals.none { it.text.startsWith("Charge des 7") })
    }

    private fun forecast(days: List<String>, feels: (String, Int) -> Double, gusts: (String, Int) -> Double = { _, _ -> 15.0 }): Forecast {
        val times = days.flatMap { d -> (0..23).map { "${d}T%02d:00".format(it) } }
        fun hourOf(t: String) = t.substringAfter('T').substringBefore(':').toInt()
        return Forecast(
            Daily(days, days.map { 25.0 }, days.map { 15.0 }, days.map { 25.0 }, days.map { 0.0 }, days.map { 10 }, days.map { 10.0 }, days.map { 20.0 }, days.map { 200 }, days.map { 4.0 }, days.map { 60 }),
            Hourly(
                time = times,
                temp = times.map { feels(it.substringBefore('T'), hourOf(it)) - 1 },
                feels = times.map { feels(it.substringBefore('T'), hourOf(it)) },
                humidity = times.map { 60 },
                rainProb = times.map { 10 },
                wind = times.map { 10.0 },
                gusts = times.map { gusts(it.substringBefore('T'), hourOf(it)) },
                windDir = times.map { 200 },
            ),
        )
    }

    @Test
    fun `meteo de la veille d'une seance cle`() {
        val plan = listOf(
            PlanRow("6x1000 @ 3:45", "ven. 16 oct.", "Distance: 10.00 km · Estimated Time: 55:00 · Load: 80 TL", isoDate = "2026-10-16"),
            PlanRow("Muscu haut du corps", "ven. 16 oct.", "", isoDate = "2026-10-16"),
            PlanRow("EF 40'", "ven. 16 oct.", "Estimated Time: 40:00", isoDate = "2026-10-16"),
        )
        val hot = forecast(listOf("2026-10-16", "2026-10-17"), { d, h -> if (d == "2026-10-16" && h in 12..20) 29.0 else 20.0 })
        val warnings = KeyWeather.warnings(hot, plan, LocalDate.of(2026, 10, 16), weekdayHour = 18, weekendHour = 9)
        val w = warnings.single()
        assertEquals("6x1000 @ 3:45", w.planned.row.title)
        assertEquals(listOf("chaleur (ressenti jusqu'à 29 °C)"), w.usual.issues)
        assertEquals(21, w.best!!.start) // au plus près de 18 h, sans chaleur
        assertEquals(
            "« 6x1000 @ 3:45 » vers 18 h : chaleur (ressenti jusqu'à 29 °C). À cette heure, allures à ralentir d'environ 4,5 % pour le même effort " +
                "(28 °C, point de rosée 20 °C ; table de Hadley) : 3:45 → 3:55/km. Meilleur créneau : demain 21–22 h (19 °C, vent 10 km/h, pluie 10 %).",
            KeyWeather.describe(w, today),
        )
        assertTrue(KeyWeather.draft(warnings, today).endsWith("en préservant l'essentiel."))
        // Pas de gêne : pas d'alerte.
        assertEquals(emptyList<KeyWeather.Warning>(), KeyWeather.warnings(forecast(listOf("2026-10-16"), { _, _ -> 18.0 }), plan, LocalDate.of(2026, 10, 16), 18, 9))
    }

    @Test
    fun `chaleur humide en course, allure au seuil corrigee`() {
        val plan = listOf(
            PlanRow("SL 18 km", null, "Estimated Time: 1:35:00", isoDate = "2026-10-17"),
            PlanRow("Vélo 3h Z2", null, "Estimated Time: 3:00:00", isoDate = "2026-10-17"),
        )
        // Ressenti 26 °C (sous 27) mais humide : point de rosée 17 °C, 3 % à ralentir ; rien à vélo.
        val humid = forecast(listOf("2026-10-17", "2026-10-18"), { d, _ -> if (d == "2026-10-17") 26.0 else 15.0 })
        val w = KeyWeather.warnings(humid, plan, LocalDate.of(2026, 10, 17), 18, 9, threshold = 260).single()
        assertEquals("SL 18 km", w.planned.row.title)
        assertEquals(listOf("chaleur humide (point de rosée 17 °C)"), w.usual.issues)
        assertEquals("allures à ralentir d'environ 3 % pour le même effort (25 °C, point de rosée 17 °C ; table de Hadley) : au seuil 4:20 → 4:28/km", KeyWeather.heatAdvice(w))
        assertEquals(LocalDate.of(2026, 10, 18) to 9, w.best!!.date to w.best!!.start)
    }

    @Test
    fun `vent fort genant au velo, pas en course`() {
        assertEquals(KeyWeather.Sport.BIKE, KeyWeather.sport("Vélo 3h Z2"))
        assertEquals(KeyWeather.Sport.RUN, KeyWeather.sport("SL 18 km"))
        assertNull(KeyWeather.sport("Muscu jambes"))
        assertEquals(9, KeyWeather.usualStart(LocalDate.of(2026, 10, 17), 18, 9)) // samedi
        val plan = listOf(
            PlanRow("Vélo 3h Z2", null, "Estimated Time: 3:00:00", isoDate = "2026-10-17"),
            PlanRow("SL 18 km", null, "Estimated Time: 1:35:00", isoDate = "2026-10-17"),
        )
        val windy = forecast(listOf("2026-10-17", "2026-10-18"), { _, _ -> 18.0 }, { d, _ -> if (d == "2026-10-17") 45.0 else 15.0 })
        val w = KeyWeather.warnings(windy, plan, LocalDate.of(2026, 10, 17), 18, 9).single()
        assertEquals("Vélo 3h Z2", w.planned.row.title)
        assertEquals(3, w.planned.hours)
        assertTrue(w.usual.issues.single().startsWith("vent fort (10 km/h, rafales 45)"))
        assertEquals(LocalDate.of(2026, 10, 18), w.best!!.date) // le lendemain, à 9 h
        assertEquals(9, w.best!!.start)
    }

    @Test
    fun `zones mises a jour depuis COROS`() {
        val latest = RacePredictionEntity("2026-10-15", thresholdPace = "4:05", vo2max = 56)
        val zones = "FC max 192\n" + ZoneUpdate.block(ZoneUpdate.Values(250, 55), "01/10/2026")
        val p = ZoneUpdate.detect(latest, zones, dismissed = "", date = "15/10/2026")!!
        assertEquals(listOf("Seuil : 4:10 → 4:05 /km", "VO2max : 55 → 56, VMA ≈ 16,0 km/h"), p.changes)
        assertEquals(
            "Seuil COROS : 4:05/km · VO2max 56, VMA ≈ 16,0 km/h (3:45/km), relevé le 15/10/2026\n" +
                "Allures COROS : récup > 5:16 · endurance 4:39–5:16 · tempo 4:20–4:37 · seuil 4:03–4:17 · VMA < 3:58 /km",
            p.block,
        )
        val updated = ZoneUpdate.apply(zones, p)
        assertTrue(updated, updated.startsWith("Seuil COROS : 4:05/km") && updated.endsWith("FC max 192"))
        assertEquals(1, Regex("Allures COROS").findAll(updated).count())
        // Profil à jour, ou valeurs déjà écartées : plus de carte.
        assertNull(ZoneUpdate.detect(latest, updated, "", "15/10/2026"))
        assertNull(ZoneUpdate.detect(latest, zones, p.signature, "15/10/2026"))
        // Repères en texte libre : lus, puis remplacés à la mise à jour (le reste est gardé).
        assertEquals(ZoneUpdate.Values(252, 54), ZoneUpdate.known("Allure seuil : 4:12 /km, VO2max: 54"))
        val manual = ZoneUpdate.detect(latest, "FC max 190 · seuil 4:15/km\nFC seuil 172, allure seuil 4:12, VO2max: 54, FTP 250", "", "x")!!
        assertEquals(
            p.block.replace("15/10/2026", "x") + "\nFC max 190\nFC seuil 172, FTP 250",
            ZoneUpdate.apply("FC max 190 · seuil 4:15/km\nFC seuil 172, allure seuil 4:12, VO2max: 54, FTP 250", manual),
        )
        assertEquals(listOf("Seuil : 4:05 /km (absent du profil)", "VO2max 56, VMA ≈ 16,0 km/h (absente du profil)"), ZoneUpdate.detect(latest, "", "", "x")!!.changes)
    }

    @Test
    fun `ravitaillement course, gels maison`() {
        val h = Hydration.estimate(2.0, 20.0)
        val p = Fueling.plan(Fueling.Sport.RUN, 2.0, h)
        assertEquals(75, p.carbsPerHour)
        assertEquals(5, p.gels)
        assertEquals(20, p.gelEveryMin)
        assertEquals("0:20 gel 1", p.schedule.first())
        assertEquals(125, p.totalCarbs)
        assertEquals(125, p.maltoGrams + p.fructoseGrams)
        assertEquals(42, p.fructoseGrams) // malto:fructose 2:1 au-delà de 60 g/h
        assertTrue(p.notes.toString(), p.notes.first().startsWith("Gel maison : 17 g de malto + 8 g de fructose"))
        val short = Fueling.plan(Fueling.Sport.RUN, 1.0, Hydration.estimate(1.0, 20.0), Hydration.Intensity.EASY)
        assertEquals(0, short.carbsPerHour)
        assertTrue(Fueling.describe(short, Fueling.Sport.RUN, 1.0).contains("Moins de 75 min"))
    }

    @Test
    fun `ravitaillement, duree et seances concernees`() {
        assertEquals(92, FuelingTargets.minutes("1:32"))
        assertEquals(93, FuelingTargets.minutes("1:32:40"))
        assertEquals(95, FuelingTargets.minutes(" 95 "))
        assertNull(FuelingTargets.minutes("1h30"))
        val sl = FuelingTargets.of(PlanRow("SL 18 km", null, "Estimated Time: 1:35:00", isoDate = "2026-10-18"))!!
        assertEquals(95 to Fueling.Sport.RUN, sl.minutes to sl.sport)
        assertNull(FuelingTargets.of(PlanRow("EF 40'", null, "Estimated Time: 40:00")))
        val semi = FuelingTargets.of(RaceEntity(name = "Semi", date = "2026-10-24", distanceKm = 21.1, goal = "1:32:00"), null)!!
        assertEquals(92, semi.minutes)
    }

    @Test
    fun `ravitaillement de l'onglet Plan, chaleur prevue sur le creneau habituel`() {
        // Samedi 17 : départ habituel à 9 h, 1 h 35 de sortie → 9 h et 10 h ; 26 °C ressentis, 25 °C à l'ombre.
        val f = forecast(listOf("2026-10-17"), { _, h -> if (h in 9..10) 26.0 else 18.0 })
        val sl = FuelingTargets.of(PlanRow("SL 18 km", null, "Estimated Time: 1:35:00", isoDate = "2026-10-17"))!!
        val c = FuelingTargets.conditions(f, sl.date!!, sl.minutes, weekdayHour = 18, weekendHour = 9)!!
        assertEquals(FuelingTargets.Conditions(25, 60, 9), c)
        assertNull(FuelingTargets.conditions(f, LocalDate.of(2026, 10, 30), sl.minutes, 18, 9))
        // Plus chaud que les 20 °C par défaut : plus à boire, autant de glucides.
        val hot = FuelingTargets.brief(sl, c)
        val mild = FuelingTargets.brief(sl, null)
        assertTrue(hot.summary, hot.summary.endsWith("0,7 L/h") && mild.summary.endsWith("0,6 L/h"))
        assertEquals(hot.summary.substringBefore(" · "), mild.summary.substringBefore(" · "))
    }

    @Test
    fun `ravitaillement velo, bidons, gels et bonbons`() {
        val h = Hydration.estimate(4.0, 20.0)
        assertEquals(3, h.bottles)
        val p = Fueling.plan(Fueling.Sport.BIKE, 4.0, h)
        assertEquals(281, p.totalCarbs)
        assertEquals(3, p.energyBottles)
        assertEquals(60, p.bottleCarbs) // 80 g/L dans 750 ml
        assertEquals(2, p.gels)
        assertEquals(66, p.candyGrams) // 51 g de glucides en bonbons
        assertEquals(230, p.maltoGrams + p.fructoseGrams)
        val text = Fueling.describe(p, Fueling.Sport.BIKE, 4.0)
        assertTrue(text, text.contains("- Bidons énergie : 3 de 60 g") && text.contains("66 g de bonbons"))
    }

    @Test
    fun `bilan mensuel, periode et chiffres`() {
        val october = MonthlyReview.periodFor(LocalDate.of(2026, 11, 1))
        assertEquals(LocalDate.of(2026, 10, 1) to LocalDate.of(2026, 10, 31), october.from to october.to)
        assertEquals("octobre 2026", october.label)
        val cycle = MonthlyReview.periodFor(today)
        assertEquals(LocalDate.of(2026, 9, 18) to today, cycle.from to cycle.to)
        assertEquals(LocalDate.of(2026, 8, 21) to LocalDate.of(2026, 9, 17), cycle.previous().from to cycle.previous().to)

        val acts = listOf(
            ActivityLogEntity("1", "2026-10-02", "Outdoor Run", "EF", 3600, 10.0),
            ActivityLogEntity("2", "2026-10-12", "Outdoor Run", "SL", 7200, 21.1),
            ActivityLogEntity("3", "2026-10-10", "Cycling", "Vélo", 10800, 80.0),
            ActivityLogEntity("4", "2026-09-10", "Outdoor Run", "EF", 2700, 8.0),
        )
        val metrics = listOf(DailyMetricEntity("2026-10-05", hrv = 56, restingHr = 47, sleepMinutes = 450), DailyMetricEntity("2026-09-20", hrv = 60))
        val now = MonthlyReview.totals(cycle, acts, metrics, emptyList(), emptyList())
        val before = MonthlyReview.totals(cycle.previous(), acts, metrics, emptyList(), emptyList())
        assertEquals(3, now.sessions)
        val facts = MonthlyReview.facts(cycle, now, before)
        assertTrue(facts, facts.contains("- Course : 31 km, 3,0 h (avant : 8 km, 0,8 h)"))
        assertTrue(facts, facts.contains("- Plus longue course : 21,1 km"))
        assertTrue(facts, facts.contains("- VFC moyenne : 58 ms")) // 56 et 60 dans la période
    }
}
