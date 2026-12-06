package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyMetricEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Un même ratio, un même verdict partout ; une allure jamais « 4:60 ». */
class LoadThresholdsTest {
    private val today = LocalDate.of(2026, 10, 19)
    private val metrics = (0L..7L).map { d ->
        DailyMetricEntity(today.minusDays(d).toString(), hrv = 90, hrvLow = 75, hrvHigh = 100, restingHr = 50, sleepMinutes = 480, sleepScore = 90, loadRatio = 1.5)
    }

    @Test
    fun `ratio de 1,50, meme statut sur la notification, l'anneau, le contributeur et la carte`() {
        val load = LoadMonitor.compute(metrics, emptyList(), emptyList(), today)
        assertTrue(load.signals.any { it.level == LoadMonitor.Level.ALERT && it.text.contains("1,50") })
        val status = TodayStatus.build(null, null, metrics, load, today)
        assertEquals("élevée", status.rings.last().caption)
        assertEquals(TodayStatus.Status.ATTENTION, status.contributors.first { it.label == "Charge" }.status)
        assertEquals("Ratio 1,50 : hausse brutale, surveille ta fatigue.", DashboardText.ratioVerdict(1.5))
        // Juste en dessous : dans la zone partout.
        assertEquals(LoadThresholds.Zone.OPTIMAL, LoadThresholds.zone(1.49))
        assertEquals("Ratio 1,49 : dans la zone COROS.", DashboardText.ratioVerdict(1.49))
    }

    @Test
    fun `charge des 7 jours aux bornes 1,30 et 1,50, meme zone pour la notification et l'accueil`() {
        assertEquals(LoadThresholds.Acwr.ALERT, LoadThresholds.acwr(1.5))
        assertEquals(LoadThresholds.Acwr.CAUTION, LoadThresholds.acwr(1.49))
        assertEquals(LoadThresholds.Acwr.CAUTION, LoadThresholds.acwr(1.3))
        assertEquals(LoadThresholds.Acwr.OPTIMAL, LoadThresholds.acwr(1.29))
        assertEquals(LoadThresholds.Acwr.LOW, LoadThresholds.acwr(0.79))
        fun contributor(week: Int) = TodayStatus.build(null, null, emptyList(), report(week), today).contributors.first { it.label == "Charge ressentie 7 j" }.status
        assertEquals(TodayStatus.Status.ATTENTION, contributor(150))
        assertEquals(TodayStatus.Status.FAIR, contributor(130))
        assertEquals(TodayStatus.Status.OPTIMAL, contributor(129))
    }

    private fun report(weekLoad: Int) = LoadMonitor.Report(
        weekLoad = weekLoad, chronicWeekLoad = 100, monotony = null, strain = null, previousStrain = null, hrv7 = null, hrv28 = null,
        corosRatio = null, corosComment = null, estimatedShare = 0.0, signals = emptyList(),
    )

    @Test
    fun `durees lisibles d'une seule source`() {
        assertEquals("7 h 05", Durations.hm(425))
        assertEquals("45 min", Durations.short(45))
        assertEquals("1 h 35", PlanView.duration(95 * 60))
        assertEquals("6 h", RaceHistory.hm(6 * 3600 - 10))
        assertEquals("4:00", Fueling.hm(240))
    }

    @Test
    fun `allure arrondie a la seconde d'abord`() {
        assertEquals("5:00", Pace.format(299.7))
        assertEquals("4:59", Pace.format(299.4))
        assertEquals("5:42 /km", RunningForm.pace(342))
    }
}
