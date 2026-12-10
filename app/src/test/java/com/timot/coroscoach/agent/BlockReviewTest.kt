package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BlockReviewTest {
    private val vaise = RaceEntity(id = 1, name = "Cros de Vaise", date = "2026-10-04", distanceKm = 10.0, priority = "B")
    private val cursa = RaceEntity(id = 2, name = "Cursa", date = "2026-11-15", distanceKm = 10.0, priority = "A", goal = "43:00 - 43:30")

    @Test
    fun `bloc entre deux courses qui en closent un`() {
        val races = listOf(vaise, cursa)
        assertTrue(BlockReview.closes(vaise, races))
        val period = BlockReview.period(cursa, races)!!
        assertEquals(LocalDate.of(2026, 10, 5) to LocalDate.of(2026, 11, 15), period.from to period.to)
        assertEquals("bloc de 6 semaines du 5 oct. au 15 nov.", period.label)
        // Course B à deux semaines de l'objectif : elle reste dans le bloc et n'en clôt pas.
        val prep = RaceEntity(id = 3, name = "10 km de préparation", date = "2026-11-01", priority = "B")
        assertFalse(BlockReview.closes(prep, races + prep))
        assertNull(BlockReview.period(prep, races + prep))
        assertEquals(LocalDate.of(2026, 10, 5), BlockReview.period(cursa, races + prep)!!.from)
        // Courses C et ignorées : pas de limite de bloc.
        val c = RaceEntity(id = 4, name = "Sortie", date = "2026-10-20", priority = "C")
        val ignored = vaise.copy(id = 5, date = "2026-10-25", priority = "A", dismissed = true)
        assertEquals(LocalDate.of(2026, 10, 5), BlockReview.period(cursa, races + c + ignored)!!.from)
    }

    @Test
    fun `bloc trop court ou plafonne a 16 semaines`() {
        val close = RaceEntity(id = 6, name = "Course A", date = "2026-10-25", priority = "A")
        assertNull(BlockReview.period(cursa, listOf(close, cursa)))
        // Deux courses B à 3 semaines : la première clôt son bloc, la seconde n'a pas de bilan.
        val nextB = RaceEntity(id = 7, name = "Course B", date = "2026-10-25", priority = "B")
        assertTrue(BlockReview.closes(vaise, listOf(vaise, nextB)))
        assertNull(BlockReview.period(nextB, listOf(vaise, nextB)))
        val alone = BlockReview.period(cursa, listOf(cursa))!!
        assertEquals(LocalDate.of(2026, 7, 27), alone.from)
        assertTrue(alone.label, alone.label.startsWith("bloc de 16 semaines"))
    }

    @Test
    fun `bilan du lendemain une fois le resultat lu, 3 jours au plus tard`() {
        val done = cursa.copy(resultSeconds = 2595)
        val races = listOf(vaise, done)
        assertTrue(BlockReview.due(done, races, LocalDate.of(2026, 11, 16)))
        assertFalse(BlockReview.due(done, races, LocalDate.of(2026, 11, 15)))
        assertFalse(BlockReview.due(cursa, listOf(vaise, cursa), LocalDate.of(2026, 11, 16)))
        assertTrue(BlockReview.due(cursa, listOf(vaise, cursa), LocalDate.of(2026, 11, 18)))
        assertFalse(BlockReview.due(done, races, LocalDate.of(2026, 11, 23)))
        // Discussion liée : le lien seul ne prouve pas le bilan fait (tour interrompu), RaceFlow regarde sa réponse.
        assertTrue(BlockReview.due(done.copy(blockReviewConversationId = 9), races, LocalDate.of(2026, 11, 16)))
        // Discussion restée vide retirable du 8e au 37e jour après la course.
        assertFalse(BlockReview.expired(done, LocalDate.of(2026, 11, 22)))
        assertTrue(BlockReview.expired(done, LocalDate.of(2026, 11, 23)))
        assertFalse(BlockReview.expired(done, LocalDate.of(2026, 12, 23)))
    }

    @Test
    fun `debut et fin du bloc, semaine de course exclue`() {
        val (start, end) = BlockReview.windows(BlockReview.period(cursa, listOf(vaise, cursa))!!)
        assertEquals(LocalDate.of(2026, 10, 5) to LocalDate.of(2026, 10, 21), start.from to start.to)
        assertEquals(LocalDate.of(2026, 10, 22) to LocalDate.of(2026, 11, 8), end.from to end.to)
        val (a, b) = BlockReview.windows(BlockReview.period(cursa, listOf(cursa))!!)
        assertEquals(LocalDate.of(2026, 7, 27) to LocalDate.of(2026, 8, 23), a.from to a.to)
        assertEquals(LocalDate.of(2026, 10, 12) to LocalDate.of(2026, 11, 8), b.from to b.to)
    }

    @Test
    fun `chiffres du bloc pour le coach`() {
        val race = cursa.copy(resultSeconds = 2595)
        val races = listOf(vaise, race)
        val period = BlockReview.period(race, races)!!
        val activities = listOf(
            ActivityLogEntity("1", "2026-10-06", "Outdoor Run", "EF 50'", 3000, 10.0),
            ActivityLogEntity("2", "2026-10-08", "Outdoor Run", "VMA 10x400", 3600, 12.0),
            ActivityLogEntity("3", "2026-10-23", "Outdoor Run", "EF", 4200, 14.0),
            ActivityLogEntity("4", "2026-10-29", "Outdoor Run", "SL 18 km", 5400, 18.0),
        )
        val predictions = listOf(
            RacePredictionEntity("2026-10-05", tenKSec = 2640, vo2max = 52, thresholdPace = "4:25"),
            RacePredictionEntity("2026-11-14", tenKSec = 2600, vo2max = 53, thresholdPace = "4:20"),
            RacePredictionEntity("2026-11-15", tenKSec = 2580),
        )
        val text = BlockReview.facts(race, period, activities, emptyList(), emptyList(), emptyList(), emptyList(), predictions)
        assertTrue(text, text.startsWith("Bloc : bloc de 6 semaines du 5 oct. au 15 nov., clos par « Cursa » (priorité A, 2026-11-15)."))
        assertTrue(text, "Course : 43:15 montre (objectif 43:00, +0:15) · 4:20 /km." in text)
        assertTrue(text, "Début (du 5 oct. au 21 oct.) → fin (du 22 oct. au 8 nov.), semaine de course exclue" in text)
        assertTrue(text, "- Course : 9 → 12 km ; plus longue sortie 12,0 → 18,0 km" in text)
        assertTrue(text, "- COROS, début → veille de la course : prédiction 10 km 44:00 → 43:20 ; seuil 4:25 → 4:20 /km ; VO2max 52 → 53" in text)
        assertFalse(text, "Muscu" in text)
    }
}
