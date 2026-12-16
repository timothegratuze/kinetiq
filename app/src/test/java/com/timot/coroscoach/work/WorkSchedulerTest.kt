package com.timot.coroscoach.work

import com.timot.coroscoach.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

class WorkSchedulerTest {
    private val checkIn = LocalTime.of(6, 45)

    @Test
    fun `prochain passage juste au changement d'heure`() {
        val paris = java.time.ZoneId.of("Europe/Paris")
        // Samedi 24/10/2026 22 h : l'heure d'hiver arrive dans la nuit (3 h → 2 h).
        val now = java.time.ZonedDateTime.of(2026, 10, 24, 22, 0, 0, 0, paris)
        val next = WorkScheduler.nextRun(now, LocalTime.of(7, 0))
        assertEquals(java.time.LocalDateTime.of(2026, 10, 25, 7, 0), next.toLocalDateTime())
        assertEquals(10, java.time.Duration.between(now, next).toHours())
        // Hebdomadaire : dimanche 19 h vu un dimanche à 20 h → dimanche suivant.
        val sunday = java.time.ZonedDateTime.of(2026, 10, 25, 20, 0, 0, 0, paris)
        assertEquals(java.time.LocalDateTime.of(2026, 11, 1, 19, 0), WorkScheduler.nextRun(sunday, LocalTime.of(19, 0), DayOfWeek.SUNDAY).toLocalDateTime())
    }

    @Test
    fun `changement d'heure detecte, petit retard tolere`() {
        // Passage à l'heure d'hiver (25/10/2026) : un cycle de 24 h retombe une heure plus tôt.
        assertTrue(WorkScheduler.drifted(LocalDateTime.of(2026, 10, 26, 5, 45), checkIn, null))
        assertFalse(WorkScheduler.drifted(LocalDateTime.of(2026, 10, 15, 6, 50), checkIn, null))
        // Autour de minuit : 23 h 58 pour 0 h 05 = 7 min d'écart.
        assertFalse(WorkScheduler.drifted(LocalDateTime.of(2026, 10, 15, 23, 58), LocalTime.of(0, 5), null))
    }

    @Test
    fun `taches hebdomadaires, jour et heure`() {
        val sunday = LocalDateTime.of(2026, 10, 18, 19, 0)
        assertFalse(WorkScheduler.drifted(sunday, LocalTime.of(19, 0), DayOfWeek.SUNDAY))
        assertTrue(WorkScheduler.drifted(sunday.plusDays(1), LocalTime.of(19, 0), DayOfWeek.SUNDAY))
        assertTrue(WorkScheduler.drifted(sunday.minusHours(1), LocalTime.of(19, 0), DayOfWeek.SUNDAY))
    }

    @Test
    fun `heures cibles tirees des reglages`() {
        val targets = WorkScheduler.targets(Settings(checkInHour = 6, checkInMinute = 45, weeklyEnabled = false, autoExportEnabled = false))
        assertEquals(checkIn to null, targets["morning_checkin"])
        assertFalse("weekly_review" in targets) // bilan et export désactivés : rien à recaler
        // Tâche du soir unique (22 h) : planifiée pour la météo des séances clés même sans débrief, course ni agenda.
        val evening = WorkScheduler.targets(Settings(debriefEnabled = false, racePrepEnabled = false, agendaEnabled = false, keyWeatherEnabled = true))
        assertEquals(LocalTime.of(22, 0) to null, evening["activity_watch_daily"])
        val none = Settings(debriefEnabled = false, racePrepEnabled = false, agendaEnabled = false, keyWeatherEnabled = false, missedEnabled = false, planningEnabled = false)
        assertFalse("activity_watch_daily" in WorkScheduler.targets(none))
        // Séance clé non faite seule : la tâche du soir reste planifiée.
        assertTrue("activity_watch_daily" in WorkScheduler.targets(none.copy(missedEnabled = true)))
        // Brief du dimanche : tâche de 18 h, et tâche du soir pour l'envoi de 22 h ; l'agenda seul ne la planifie plus.
        assertTrue("activity_watch_daily" in WorkScheduler.targets(none.copy(planningEnabled = true)))
        assertFalse("activity_watch_daily" in WorkScheduler.targets(none.copy(agendaEnabled = true)))
        assertEquals(LocalTime.of(18, 0) to java.time.DayOfWeek.SUNDAY, WorkScheduler.targets(Settings())["sunday_planning"])
        // 5 tâches au plus : check-in, soir, semaine (bilan + export), brief du dimanche, mois (hors recalage).
        assertEquals(setOf("morning_checkin", "activity_watch_daily", "weekly_review", "sunday_planning"), WorkScheduler.targets(Settings()).keys)
        assertTrue("weekly_review" in WorkScheduler.targets(Settings(weeklyEnabled = false, autoExportEnabled = true)))
    }

    @Test
    fun `bilan mensuel le 1er du mois`() {
        assertEquals(LocalDateTime.of(2026, 11, 1, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 10, 15, 12, 0), 19))
        assertEquals(LocalDateTime.of(2026, 11, 1, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 11, 1, 18, 0), 19))
        assertEquals(LocalDateTime.of(2026, 12, 1, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 11, 1, 20, 0), 19))
    }

    @Test
    fun `bilan mensuel decale quand le 1er a deja le bilan hebdo`() {
        val sunday = setOf(java.time.DayOfWeek.SUNDAY)
        assertEquals(sunday, WorkScheduler.reviewDays(Settings()))
        // 1er novembre 2026 : un dimanche, le bilan du mois attend le lundi 2.
        assertEquals(LocalDateTime.of(2026, 11, 2, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 10, 15, 12, 0), 19, sunday))
        assertEquals(LocalDateTime.of(2026, 11, 2, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 11, 1, 20, 0), 19, sunday))
        // Une fois fait, le suivant est en décembre (mardi 1er).
        assertEquals(LocalDateTime.of(2026, 12, 1, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 11, 2, 20, 0), 19, sunday))
        // Dimanche et lundi pris : le 3 au plus tard, encore le mois civil écoulé.
        val both = setOf(java.time.DayOfWeek.SUNDAY, java.time.DayOfWeek.MONDAY)
        assertEquals(LocalDateTime.of(2026, 11, 3, 19, 0), WorkScheduler.nextMonthly(LocalDateTime.of(2026, 10, 15, 12, 0), 19, both))
        assertEquals("octobre 2026", com.timot.coroscoach.agent.MonthlyReview.periodFor(java.time.LocalDate.of(2026, 11, 3)).title)
    }

    @Test
    fun `heures hors plage - bornees, la planification ne plante pas`() {
        val targets = WorkScheduler.targets(Settings(checkInHour = 25, checkInMinute = 75, debriefHour = -1, weeklyHour = 24))
        assertEquals(LocalTime.of(23, 59), targets.getValue("morning_checkin").first)
        assertEquals(LocalTime.of(0, 0), targets.getValue("activity_watch_daily").first)
        assertEquals(LocalTime.of(23, 0), targets.getValue("weekly_review").first)
    }
}
