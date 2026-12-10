package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Prédictions face aux résultats : écarts, exposant de Riegel personnel, objectif suggéré corrigé. */
class PredictionCheckTest {
    private val today = LocalDate.of(2026, 10, 15)

    private val vaise = RaceEntity(id = 1, name = "10 km de Vaise", date = "2026-06-14", distanceKm = 10.0, goal = "40:30", resultSeconds = 2460)
    private val semi = RaceEntity(id = 2, name = "Semi de Lyon", date = "2026-07-12", distanceKm = 21.0975, goal = "1:31:00", resultSeconds = 5520)
    private val hot = RaceEntity(id = 3, name = "5 km de Croix-Rousse", date = "2026-08-20", distanceKm = 5.0, resultSeconds = 1350)
    private val races = listOf(
        vaise, semi, hot,
        RaceEntity(id = 4, name = "Cursa accompagnement", date = "2026-08-01", distanceKm = 10.0, priority = "C", resultSeconds = 3300),
        RaceEntity(id = 5, name = "Trail du Pilat", date = "2026-09-06", distanceKm = 21.0975, resultSeconds = 9000),
    )
    private val predictions = listOf(
        RacePredictionEntity("2026-06-13", tenKSec = 2420, halfSec = 5400),
        RacePredictionEntity("2026-06-14", tenKSec = 2300), // jour de la course : peut suivre l'activité, ignorée
        RacePredictionEntity("2026-07-10", halfSec = 5440), // 2 jours avant : la dernière d'avant-course
        RacePredictionEntity("2026-08-19", fiveKSec = 1200),
    )

    @Test
    fun `ecarts a COROS et aux objectifs, courses retenues`() {
        val r = PredictionCheck.compute(races, predictions)
        assertEquals(listOf(1L, 2L, 3L), r.entries.map { it.race.id }) // ni la course C ni le trail
        assertEquals(listOf(2420, 5440, 1200), r.entries.map { it.predicted })
        // 5 km à +12,5 % (chaleur ?) : affiché, mais hors de la moyenne.
        assertEquals(2, r.corosCount)
        assertEquals(0.0156, r.corosBias!!, 0.0001)
        assertEquals(0.0117, r.goalBias!!, 0.0001)
        // 10 km et semi à 4 semaines d'écart : 1,083 ; les paires avec le 5 km (< 1,00) sont écartées.
        assertEquals(1, r.riegelPairs)
        assertEquals(1.0826, r.riegel!!, 0.0001)
        assertEquals(
            listOf(
                "Tes temps : +1,6 % en moyenne face à la prédiction COROS d'avant-course (2 courses) : COROS te voit plus rapide que tu ne l'es.",
                "Tes objectifs : +1,2 % en moyenne (2 courses), plutôt ambitieux.",
                "Ton exposant de Riegel : 1,08 (repère courant 1,06 ; plus haut, tu ralentis davantage quand la distance s'allonge).",
            ),
            PredictionCheck.verdict(r).lines(),
        )
        assertEquals("14 juin · 10 km de Vaise : 41:00 · COROS 40:20 (+1,7 %) · objectif 40:30 (+1,2 %)", PredictionCheck.line(r.entries[0]))
        assertEquals("COROS prévoyait 1:30:40 avant la course (+1,5 %).", PredictionCheck.raceLine(r, semi))
        assertTrue(PredictionCheck.describe(r)!!.contains("- 20 août · 5 km de Croix-Rousse : 22:30 · COROS 20:00 (+12,5 %)"))
    }

    @Test
    fun `correction par distance, sinon toutes distances`() {
        val r = PredictionCheck.compute(races, predictions)
        val half = PredictionCheck.correction(r, RaceResults.Standard.HALF)!!
        assertEquals(2 to false, half.races to half.sameDistance) // un seul semi : toutes distances
        assertEquals(0.0156, half.share, 0.0001)
        assertNull(PredictionCheck.correction(PredictionCheck.compute(listOf(vaise), predictions), RaceResults.Standard.TEN))
    }

    @Test
    fun `sans course comparee, la prochaine est annoncee`() {
        val annecy = RaceEntity(id = 9, name = "Semi d'Annecy", date = "2026-10-24", distanceKm = 21.1, priority = "A")
        val r = PredictionCheck.compute(listOf(annecy), emptyList())
        assertTrue(r.entries.isEmpty())
        assertNull(PredictionCheck.describe(r))
        assertEquals(annecy, PredictionCheck.next(listOf(annecy), today))
        assertEquals(
            "Pas encore de course comparée : KINÉTIQ garde chaque matin la prédiction COROS, pour la comparer à ton temps.\nProchaine comparaison : Semi d'Annecy, le 24 octobre.",
            PredictionCheck.verdict(r, annecy),
        )
    }

    @Test
    fun `objectif suggere corrige par l'ecart de COROS`() {
        val annecy = RaceEntity(id = 9, name = "Semi d'Annecy", date = "2026-10-24", distanceKm = 21.1, priority = "B")
        val current = listOf(RacePredictionEntity("2026-09-17", halfSec = 5640), RacePredictionEntity("2026-10-15", halfSec = 5568))
        val check = PredictionCheck.compute(races, predictions)
        val s = GoalSuggestion.suggest(annecy, current, today, check)!!
        // 1:32:48 × 1,0156 ≈ 1:34:15, moins la moitié de la tendance : 1:34:00 (sans correction : 1:32:30).
        assertEquals("1:34:00", s.goal)
        assertEquals(5568, s.prediction)
        assertEquals(
            "Prédiction COROS 1:32:48, corrigée à 1:34:15 (+1,6 %, écart moyen de COROS sur tes 2 dernières courses), progression récente de 18 s par semaine, prolongée à moitié jusqu'au 24 octobre.",
            s.explanation,
        )
        assertEquals("1:32:30", GoalSuggestion.suggest(annecy, current, today)!!.goal)
        // Distance hors standard : conversion avec l'exposant personnel.
        val fifteen = GoalSuggestion.suggest(annecy.copy(name = "15 km de Croix-Rousse", distanceKm = 15.0), current.takeLast(1), today, check)!!
        assertTrue(fifteen.explanation, fifteen.explanation.startsWith("Prédiction COROS (Semi, convertie à 15,0 km avec ton exposant 1,08) "))
        assertTrue(fifteen.seconds.toString(), fifteen.seconds in 3900..3920) // 5568 × (15 / 21,0975)^1,083 × 1,0156 ≈ 3909 s
    }
}
