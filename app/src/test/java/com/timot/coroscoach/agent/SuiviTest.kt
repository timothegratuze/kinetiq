package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Écran Suivi : verdicts, bilan de forme, objectif suggéré. */
class SuiviTest {
    private val today = LocalDate.of(2026, 10, 15)
    private fun day(daysAgo: Long) = today.minusDays(daysAgo).toString()

    @Test
    fun `verdicts de charge et de ratio`() {
        assertEquals("Ratio 0,70 : charge récente faible.", DashboardText.ratioVerdict(0.7))
        assertEquals("Ratio 1,20 : dans la zone COROS.", DashboardText.ratioVerdict(1.2))
        assertEquals("Ratio 1,62 : hausse brutale, surveille ta fatigue.", DashboardText.ratioVerdict(1.62))
        val metrics = listOf(
            DailyMetricEntity(day(28), shortLoad = 80, longLoad = 85),
            DailyMetricEntity(day(0), shortLoad = 151, longLoad = 93),
        )
        assertEquals("Court terme 151 · long terme 93\nTu charges plus que d'habitude.\nCondition en hausse (+9 % en 4 sem.).", DashboardText.loadVerdict(metrics))
    }

    @Test
    fun `verdicts de recuperation et de volume`() {
        val metrics = (0L..27L).map { d ->
            DailyMetricEntity(
                day(d),
                hrv = if (d < 7) 68 else 85,
                hrvLow = 72,
                hrvHigh = 100,
                sleepMinutes = if (d in listOf(1L, 3L)) 360 else 450,
                sleepScore = 80,
                restingHr = if (d == 0L) 56 else 49,
            )
        }
        assertEquals("7 nuits : 68 ms, sous ta plage (72–100)\nEn baisse face aux 28 nuits (81 ms).", DashboardText.hrvVerdict(metrics, today))
        assertEquals("Moyenne 7 h 04 · score 80\n2 nuits sous 6 h 30.", DashboardText.sleepVerdict(metrics, today))
        assertEquals("56 bpm · moyenne 49\n+7 bpm : à surveiller (fatigue, chaleur, maladie ?).", DashboardText.restingHrVerdict(metrics, today))
        val weekly = listOf(5.0, 6.0, 7.0, 3.0).mapIndexed { i, h -> today.minusWeeks(3L - i) to h }
        assertEquals("Semaine dernière : 7 h 00\n+17 % vs la précédente.", DashboardText.volumeVerdict(weekly))
    }

    @Test
    fun `explications en rubriques`() {
        val sections = DashboardText.infoSections(DashboardText.INFO_RATIO)
        assertEquals(listOf("À quoi ça sert", "Comment lire", "Quoi viser"), sections.map { it.first })
        assertTrue(sections[2].second, sections[2].second.startsWith("De 0,8 à 1,5"))
        assertTrue(sections.all { it.second.first().isUpperCase() })
        assertEquals(listOf(null to "Une ligne sans intitulé reste entière."), DashboardText.infoSections("Une ligne sans intitulé reste entière."))
    }

    private val semi = RaceEntity(id = 7, name = "Semi de Sitges", date = "2026-10-24", distanceKm = 21.1, priority = "B")

    @Test
    fun `objectif suggere depuis la prediction COROS`() {
        val predictions = listOf(
            RacePredictionEntity(day(28), halfSec = 5640), // 1:34:00
            RacePredictionEntity(day(0), halfSec = 5568), // 1:32:48, soit 18 s gagnées par semaine
        )
        val s = GoalSuggestion.suggest(semi, predictions, today)!!
        // 1:32:48 − (18 s × 9/7 semaine × 0,5) ≈ 1:32:36, arrondi aux 30 s les plus proches.
        assertEquals("1:32:30", s.goal)
        assertEquals("Prédiction COROS 1:32:48, progression récente de 18 s par semaine, prolongée à moitié jusqu'au 24 octobre.", s.explanation)
        assertEquals("1:32:30 · finir en forme", GoalSuggestion.applied(semi.copy(goal = "finir en forme"), s))
        assertEquals(5550, RaceResults.goalSeconds(GoalSuggestion.applied(semi.copy(goal = "finir en forme"), s), 21.1))
        val draft = GoalSuggestion.draft(semi, s)
        assertTrue(draft, draft.contains("course #7") && draft.contains("update_race") && draft.endsWith("(${s.explanation})"))
    }

    @Test
    fun `pas de suggestion si objectif chiffre, trail ou priorite C`() {
        val predictions = listOf(RacePredictionEntity(day(0), tenKSec = 2454, halfSec = 5568))
        assertFalse(GoalSuggestion.needsGoal(semi.copy(goal = "sub 1h30"), today))
        assertFalse(GoalSuggestion.needsGoal(semi.copy(priority = "C"), today))
        assertFalse(GoalSuggestion.needsGoal(semi.copy(name = "Cursa i Caminada — accompagnement lent"), today))
        assertFalse(GoalSuggestion.needsGoal(semi.copy(distanceKm = null), today))
        assertNull(GoalSuggestion.suggest(semi.copy(name = "Trail de Collserola", distanceKm = 25.0), predictions, today))
        // Distance hors standard : formule de Riegel depuis la distance la plus proche (semi pour 15 km).
        val s = GoalSuggestion.suggest(semi.copy(name = "15 km de Gràcia", distanceKm = 15.0), predictions, today)!!
        assertTrue(s.explanation, s.explanation.startsWith("Prédiction COROS (Semi, convertie à 15,0 km)"))
        assertTrue(s.seconds in 3800..3900) // 5568 × (15 / 21,0975)^1,06 ≈ 3860 s
    }

    @Test
    fun `objectif saisi a la main, sans IA`() {
        assertTrue(GoalSuggestion.isValidGoal("40:00"))
        assertTrue(GoalSuggestion.isValidGoal("1:31:30"))
        assertTrue(GoalSuggestion.isValidGoal("finir"))
        assertFalse(GoalSuggestion.isValidGoal("40"))
        assertTrue(GoalSuggestion.isValidGoal("39:45 · plaisir"))
        assertEquals("39:30 · finir fort", GoalSuggestion.cleaned("  39:30   · finir fort "))
        assertFalse(GoalSuggestion.isValidGoal("  "))
        val race = com.timot.coroscoach.data.db.RaceEntity(name = "Sants 10 km", date = "2026-10-18", goal = "plaisir")
        assertEquals("39:45 · plaisir", GoalSuggestion.applied(race, " 39:45 "))
        assertEquals("39:45", GoalSuggestion.applied(race.copy(goal = ""), "39:45"))
    }
}
