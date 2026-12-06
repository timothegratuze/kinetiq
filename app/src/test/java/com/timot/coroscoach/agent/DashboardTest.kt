package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.ui.charts.niceTicks
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class DashboardTest {
    private val today = LocalDate.of(2026, 10, 14)

    private val sections = mapOf(
        SnapshotSection.HRV to """
            2026-10-14:
              HRV Avg: 83 ms — Normal
              Normal Range: 72 - 100 ms
              Baseline: 86 ms
            2026-10-13:
              HRV Avg: 108 ms — Above normal
              Normal Range: 73 - 99 ms
              Baseline: 86 ms
        """.trimIndent(),
        SnapshotSection.SLEEP to """
            2026-10-13
            Sleep Score: 87
            Main Sleep (asleep): 8h 9min
            Main Sleep Window: 2026-10-13 00:24 - 2026-10-13 08:40

            2026-10-14
            Sleep Score: 82
            Main Sleep (asleep): 8h 10min
        """.trimIndent(),
        SnapshotSection.RESTING_HR to "2026-10-14: 50 bpm\n2026-10-13: 51 bpm",
        SnapshotSection.LOAD to """
            2026-10-14
            Comment: Optimized
            Short-Term Load: 100
            Long-Term Load: 91
            Load Ratio: 1.09

            2026-10-13
            Comment: Optimized
            Short-Term Load: 116
            Long-Term Load: 93
            Load Ratio: 1.24
        """.trimIndent(),
    )

    @Test
    fun `lit toutes les journees de chaque section`() {
        val m = MetricsParser.parse(sections)
        assertEquals(setOf("2026-10-13", "2026-10-14"), m.keys)
        val d13 = m.getValue("2026-10-13")
        assertEquals(108, d13.hrv)
        assertEquals(73, d13.hrvLow)
        assertEquals(86, d13.hrvBaseline)
        assertEquals(8 * 60 + 9, d13.sleepMinutes)
        assertEquals(51, d13.restingHr)
        assertEquals(116, d13.shortLoad)
        assertEquals(1.24, d13.loadRatio!!, 0.001)
        assertEquals("Optimized", d13.loadComment)
        assertEquals(82, m.getValue("2026-10-14").sleepScore)
    }

    @Test
    fun `la fusion ne perd pas un champ deja connu`() {
        val old = DailyMetricEntity("2026-10-14", hrv = 83, sleepMinutes = 490)
        val merged = MetricsParser.merge(old, DailyMetricEntity("2026-10-14", restingHr = 50))
        assertEquals(83, merged.hrv)
        assertEquals(490, merged.sleepMinutes)
        assertEquals(50, merged.restingHr)
    }

    @Test
    fun `volume hebdo par sport`() {
        val activities = listOf(
            ActivityLogEntity("1", "2026-10-13", "Outdoor Run", "3 x 2000 m", durationSeconds = 3600),
            ActivityLogEntity("2", "2026-10-11", "Strength", "Muscu", durationSeconds = 1800),
            ActivityLogEntity("3", "2026-10-10", "Cycling", "Vélo", durationSeconds = 4 * 3600),
            ActivityLogEntity("4", "2026-10-10", "Padel", "Padel", durationSeconds = 3600),
        )
        val weeks = DashboardStats.weeklyVolume(activities, 2, today)
        assertEquals(listOf(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 12)), weeks.map { it.first })
        val previous = weeks[0].second
        assertEquals(4.0, previous.getValue(DashboardStats.SportCategory.BIKE), 0.001)
        assertEquals(0.5, previous.getValue(DashboardStats.SportCategory.STRENGTH), 0.001)
        assertEquals(1.0, previous.getValue(DashboardStats.SportCategory.OTHER), 0.001)
        assertEquals(1.0, weeks[1].second.getValue(DashboardStats.SportCategory.RUN), 0.001)
    }

    @Test
    fun `graduations rondes`() {
        assertEquals(listOf(70f, 80f, 90f, 100f, 110f), niceTicks(72f, 108f))
        assertEquals(listOf(0f, 2.5f, 5f, 7.5f, 10f), niceTicks(0f, 9.9f))
    }
}
