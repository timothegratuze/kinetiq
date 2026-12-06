package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.DashboardStats.SportCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(PlanView.isKey(row("CROS DE SANTS 10 km — course B : pacing imposé", details = "Estimated Time: 44:00")))
        assertFalse(PlanView.isKey(row("Cursa i Caminada Lluís Companys — accompagnement lent", details = "Estimated Time: 1:15:00")))
    }

    @Test
    fun `faits lisibles`() {
        assertEquals("7,4 km · 45 min · charge 49", PlanView.facts("Distance: 7.43 km · Estimated Time: 45:16 · Load: 49 TL"))
        assertEquals("10 km · 1 h 35 · Ascent: 120 m", PlanView.facts("Distance: 10.00 km · Estimated Time: 1:35:00 · Ascent: 120 m"))
        assertEquals("", PlanView.facts(""))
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
