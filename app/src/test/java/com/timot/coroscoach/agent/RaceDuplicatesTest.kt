package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Courses importées deux fois, courses en accompagnement et check-in tardif : données fictives. */
class RaceDuplicatesTest {
    private fun race(id: Long, name: String, date: String, km: Double?, official: Int? = null, watch: Int? = null, priority: String = "A") =
        RaceEntity(id = id, name = name, date = date, distanceKm = km, officialSeconds = official, resultSeconds = watch, priority = priority)

    private val tenK = race(1, "10 km de Vaise", "2026-10-18", 10.0, official = 2600)
    private val fiveK = race(2, "5 km de Lyon", "2026-11-29", 5.0, official = 1250)

    @Test
    fun `meme course importee sous un autre nom, distance de la montre, ou un jour plus tot`() {
        assertTrue(RaceDuplicates.same(tenK, race(9, "10 km Strava", "2026-10-18", 10.29, watch = 2680)))
        assertTrue(RaceDuplicates.same(tenK, race(9, "10 km Strava", "2026-10-17", 10.0, watch = 2606)))
        assertTrue(RaceDuplicates.same(tenK, race(9, "Course sans distance", "2026-10-18", null)))
    }

    @Test
    fun `courses distinctes gardees - autre distance, autre sport, deux jours de suite sans temps proches`() {
        assertFalse(RaceDuplicates.same(tenK, race(9, "5 km de Vaise", "2026-10-18", 5.0, watch = 1250)))
        assertFalse(RaceDuplicates.same(tenK, race(9, "Triathlon de Vaise", "2026-10-18", 10.0)))
        assertFalse(RaceDuplicates.same(tenK, race(9, "10 km de Caluire", "2026-10-19", 10.0, watch = 2900)))
        assertFalse(RaceDuplicates.same(tenK, race(9, "10 km de Caluire", "2026-10-19", 10.0)))
        // 43:20 samedi, 43:50 dimanche : deux courses.
        assertFalse(RaceDuplicates.same(tenK, race(9, "10 km de Caluire", "2026-10-19", 10.0, watch = 2630)))
        assertFalse(RaceDuplicates.same(tenK, race(9, "10 km Strava", "2026-10-20", 10.0, watch = 2600)))
    }

    @Test
    fun `premiere enregistree gardee, completee si elle n'avait pas de temps, course ignoree laissee de cote`() {
        val planned = race(3, "Cursa", "2026-09-06", 10.0)
        val extra = race(8, "10 km Strava", "2026-09-06", 10.1, watch = 2700)
        val ignored = race(4, "Footing", "2026-10-18", 10.0).copy(dismissed = true)
        val found = RaceDuplicates.find(listOf(extra, ignored, tenK, planned))
        assertEquals(listOf(8L), found.map { it.extra.id })
        assertEquals(3L, found.single().kept.id)
        assertEquals(2700, found.single().kept.resultSeconds)
        // Temps officiel déjà là : rien n'est remplacé.
        assertEquals(tenK, RaceDuplicates.find(listOf(tenK, race(9, "10 km Strava", "2026-10-18", 10.2, watch = 2680))).single().kept)
    }

    @Test
    fun `course a l'allure d'un ami - ni allures, ni ecart a COROS, mais plan d'allure garde`() {
        val friend = race(5, "Cursa de Caluire", "2026-11-15", 10.0, watch = 3000, priority = "B").copy(goal = "50:00 (~5:00/km avec un ami)")
        assertTrue(GoalSuggestion.notRaced(friend))
        assertFalse(GoalSuggestion.isCasual(friend))
        assertFalse(PredictionCheck.eligible(friend))
        assertNotNull(RacePacing.plan(friend.copy(resultSeconds = null)))
        assertTrue(GoalSuggestion.notRaced(tenK.copy(notes = "Couru en accompagnement, allure régulière")))
        // Les notes d'une course à fond peuvent citer un meneur ou le plaisir.
        assertFalse(GoalSuggestion.notRaced(tenK.copy(notes = "Meneur d'allure 43:00 suivi jusqu'au 8e, gros plaisir")))

        // Exposant et seuil : les mêmes avec et sans cette course.
        val today = LocalDate.of(2026, 12, 16)
        fun threshold(races: List<RaceEntity>) =
            PaceCalibration.calibrate(races, emptyList<ActivityLogEntity>(), null, PredictionCheck.compute(races, emptyList()).riegel, today)!!.thresholdSec
        assertEquals(threshold(listOf(tenK, fiveK)), threshold(listOf(tenK, fiveK, friend)))
    }

    @Test
    fun `check-in tardif - journee jouee quand tout ce qui etait prevu est fait, ou le soir`() {
        fun done(sport: String) = ActivityLogEntity(labelId = sport, date = "2026-12-06", sport = sport, title = sport, durationSeconds = 3600, distanceKm = null)
        val noon = LocalTime.of(12, 30)
        assertNull(CheckInTiming.over(listOf("EF 45 min"), emptyList(), noon))
        assertNotNull(CheckInTiming.over(listOf("Vélo Z2 2h00", "Vélo récup 1h15"), listOf(done("Outdoor Bike")), noon))
        // Natation du matin faite, seuil du soir à venir : l'avis sert encore.
        assertNull(CheckInTiming.over(listOf("Natation S3", "Seuil 3 x 6 min"), listOf(done("Pool Swim")), noon))
        assertNotNull(CheckInTiming.over(emptyList(), listOf(done("Trail Run")), noon))
        assertNull(CheckInTiming.over(emptyList(), listOf(done("Walk")), noon))
        assertNotNull(CheckInTiming.over(listOf("EF 45 min"), emptyList(), LocalTime.of(22, 0)))
        assertNull(CheckInTiming.describe(emptyList(), noon))
    }

    @Test
    fun `bilan de bloc de la semaine - il remplace le bilan du mois`() {
        val goal = race(6, "Cursa", "2026-11-29", 10.0, watch = 2600)
        assertTrue(BlockReview.coversMonth(listOf(goal), LocalDate.of(2026, 12, 1)))
        assertFalse(BlockReview.coversMonth(listOf(goal), LocalDate.of(2026, 12, 7)))
        assertFalse(BlockReview.coversMonth(listOf(goal.copy(priority = "C")), LocalDate.of(2026, 12, 1)))
    }
}
