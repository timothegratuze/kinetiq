package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.DashboardStats.SportCategory
import com.timot.coroscoach.data.db.ActivityLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Onglet Plan : sport de chaque séance, faits lisibles, semaines et jours, ravitaillement résumé. */
class PlanViewTest {
    private val today = LocalDate.of(2026, 10, 15) // jeudi

    private fun row(title: String, iso: String? = null, details: String = "") = PlanRow(title, null, details, isoDate = iso)

    @Test
    fun `calendrier lu par tranches de 4 semaines jusqu'a J+89`() {
        assertEquals(DateWindow(0, 27), ContextSnapshot.planWindow(0))
        assertEquals(DateWindow(28, 55), ContextSnapshot.planWindow(1))
        assertEquals(DateWindow(56, 83), ContextSnapshot.planWindow(2))
        assertEquals(DateWindow(84, 89), ContextSnapshot.planWindow(3))
        assertEquals(null, ContextSnapshot.planWindow(4))
    }

    @Test
    fun `sport d'apres le nom de la seance`() {
        val expected = mapOf(
            "EF 40' + 4 lignes droites" to SportCategory.RUN,
            "Sortie vélo 2h" to SportCategory.BIKE,
            "Home trainer 1h" to SportCategory.BIKE,
            "Renfo gainage" to SportCategory.STRENGTH,
            "Muscu haut du corps" to SportCategory.STRENGTH,
            "Natation 2 km" to SportCategory.SWIM,
            "Padel" to SportCategory.OTHER,
            "Yoga mobilité" to SportCategory.OTHER,
            "Mobilité 20'" to SportCategory.OTHER,
            "Étirements" to SportCategory.OTHER,
        )
        assertEquals(expected, expected.keys.associateWith { PlanView.category(row(it)) })
        assertTrue(PlanView.isKey(row("6x1000 @ 3:45", details = "Estimated Time: 55:00")))
        assertTrue(PlanView.isKey(row("Sortie vélo", details = "Estimated Time: 2:30:00")))
        assertFalse(PlanView.isKey(row("EF 40'", details = "Estimated Time: 40:00")))
        assertFalse(PlanView.isKey(row("Renfo gainage", details = "Estimated Time: 1:40:00")))
        // La veille de course reste une séance facile ; la course elle-même est une séance clé.
        assertFalse(PlanView.isKey(row("20' très facile + 3 lignes droites (veille de course)", details = "Estimated Time: 24:00")))
        assertTrue(PlanView.isKey(row("CROS DE VAISE 10 km — course B : pacing imposé", details = "Estimated Time: 44:00")))
        assertFalse(PlanView.isKey(row("Cursa i Caminada Louis Pradel — accompagnement lent", details = "Estimated Time: 1:15:00")))
    }

    @Test
    fun `faits lisibles`() {
        fun facts(details: String) = PlanView.facts(row("EF 40'", details = details))
        assertEquals("7,4 km · 45 min · charge 49", facts("Distance: 7.43 km · Estimated Time: 45:16 · Load: 49 TL"))
        assertEquals("10 km · 1 h 35 · Ascent: 120 m", facts("Distance: 10.00 km · Estimated Time: 1:35:00 · Ascent: 120 m"))
        assertEquals("", facts(""))
    }

    private fun swim(date: String, km: Double?, seconds: Int?, sport: String = "Pool Swim") = ActivityLogEntity("$date-$sport", date, sport, "Séance", seconds, km)

    @Test
    fun `allure de nage - mediane des cinq dernieres natations`() {
        val swims = listOf(
            swim("2026-10-12", 1.0, 2100),
            swim("2026-10-10", 1.0, 1900),
            swim("2026-10-08", 0.8, 1600),
            swim("2026-10-06", 1.0, 2200),
            swim("2026-10-04", 1.0, 1800),
        )
        assertEquals(200, PlanView.swimPace(swims.shuffled()))
        assertNull("trop peu de natations", PlanView.swimPace(swims.take(2)))
        // Plus anciennes, montre oubliée en marche, distance absente, autre sport : sans effet.
        val noise = listOf(swim("2026-09-01", 1.0, 3000), swim("2026-09-02", 1.0, 3000), swim("2026-10-13", 1.0, 7200), swim("2026-10-14", null, 1800), swim("2026-10-14", 10.0, 3000, "Outdoor Run"))
        assertEquals(200, PlanView.swimPace(swims + noise))
    }

    @Test
    fun `natation prevue - duree d'apres les natations faites`() {
        fun swimRow(details: String) = row("Natation technique", "2026-10-19", details)
        val coros = swimRow("Distance: 1.20 km · Estimated Time: 7:00")
        assertEquals("1,2 km · ≈ 40 min", PlanView.facts(coros, 200))
        assertEquals("≈ 40 min d'après les dernières natations faites, pauses comprises", PlanView.swimNote(coros, 200))
        assertEquals("sans durée COROS", "1,2 km · ≈ 40 min · charge 20", PlanView.facts(swimRow("Distance: 1.20 km · Load: 20 TL"), 200))

        // Trop peu de natations faites : une durée impossible à nager est tue, une durée plausible est gardée.
        assertEquals("1,2 km", PlanView.facts(coros))
        assertNull(PlanView.swimNote(coros, null))
        val plausible = swimRow("Distance: 1.20 km · Estimated Time: 45:00")
        assertEquals("1,2 km · 45 min", PlanView.facts(plausible))
        // Durée COROS plus longue que l'estimation : c'est elle qui compte.
        assertEquals("1,2 km · 45 min", PlanView.facts(plausible, 200))
        assertNull(PlanView.swimNote(plausible, 200))
        // Natation au temps, sans distance : rien à estimer.
        assertEquals("30 min", PlanView.facts(swimRow("Estimated Time: 30:00"), 200))

        val run = row("EF 40'", "2026-10-20", "Distance: 7.43 km · Estimated Time: 45:16")
        assertEquals("autre sport inchangé", "7,4 km · 45 min", PlanView.facts(run, 200))
        assertEquals("Semaine du 19 oct. · 2 séances · 1 h 25", PlanView.weekLabel(PlanView.weeks(listOf(coros, run), 200).single(), today))
        assertEquals("Semaine du 19 oct. · 2 séances · 45 min", PlanView.weekLabel(PlanView.weeks(listOf(coros, run)).single(), today))
        assertEquals("calculs de charge : durée COROS gardée", 420, KeyWeather.estimatedSeconds(coros))
        assertTrue(ScreenContext.plan(listOf(coros), 200).endsWith("· Distance: 1.20 km · Estimated Time: 7:00 (≈ 40 min d'après les dernières natations faites, pauses comprises)"))
    }

    @Test
    fun `semaines et jours`() {
        val rows = listOf(
            row("EF 40'", "2026-10-14", "Estimated Time: 45:16"),
            row("EF 30'", "2026-10-15", "Estimated Time: 20:00"),
            row("Renfo gainage", "2026-10-15"),
            row("SL 18 km", "2026-10-19", "Estimated Time: 1:35:00"),
        )
        val weeks = PlanView.weeks(rows)
        assertEquals(listOf(LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 19)), weeks.map { it.start })
        assertEquals(listOf(1, 2), weeks[0].days.map { it.rows.size })
        assertEquals("Cette semaine · 3 séances · 1 h 05", PlanView.weekLabel(weeks[0], today))
        assertEquals("Semaine du 19 oct. · 1 séance · 1 h 35", PlanView.weekLabel(weeks[1], today))
        assertEquals("Aujourd'hui · jeudi 15 oct.", PlanView.dayLabel(today, today))
        assertEquals("Demain · vendredi 16 oct.", PlanView.dayLabel(today.plusDays(1), today))
        assertEquals("Lundi 19 oct.", PlanView.dayLabel(LocalDate.of(2026, 10, 19), today))
    }

    @Test
    fun `ravitaillement resume pour la carte`() {
        val h = Hydration.estimate(2.0, 20.0)
        val b = Fueling.brief(Fueling.plan(Fueling.Sport.RUN, 2.0, h), h)
        assertEquals("75 g/h · 5 gels · 0,6 L/h", b.summary)
        assertEquals("À préparer : 83 g de malto + 42 g de fructose (125 g de glucides)", b.lines[0])
        assertEquals("Timing : 0:20 gel 1 · 0:40 gel 2 · 1:00 gel 3 · 1:20 gel 4 · 1:40 gel 5", b.lines[1])
        assertEquals("Boire : 0,6 L/h (≈ 141 ml toutes les 15 min), 1,1 L au total", b.lines[2])
        assertEquals("Sodium : 562 mg sur la sortie", b.lines[3])
        val bike = Hydration.estimate(4.0, 20.0)
        assertEquals("75 g/h · 3 bidons énergie · 2 gels · 66 g de bonbons · 0,6 L/h", Fueling.brief(Fueling.plan(Fueling.Sport.BIKE, 4.0, bike), bike).summary)
        val easy = Hydration.estimate(1.0, 20.0, intensity = Hydration.Intensity.EASY)
        assertEquals("eau seule · 0,4 L/h", Fueling.brief(Fueling.plan(Fueling.Sport.RUN, 1.0, easy, Hydration.Intensity.EASY), easy).summary)
    }
}
