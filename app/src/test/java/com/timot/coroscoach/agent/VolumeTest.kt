package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class VolumeTest {
    private val today = LocalDate.of(2026, 10, 14) // mercredi
    private val activities = listOf(
        ActivityLogEntity("1", "2026-10-13", "Outdoor Run", "3 x 2000 m", durationSeconds = 4156, distanceKm = 13.2),
        ActivityLogEntity("2", "2026-10-11", "Outdoor Run", "EF", durationSeconds = 2595, distanceKm = 7.95),
        ActivityLogEntity("3", "2026-10-07", "Outdoor Run", "EF 48'", durationSeconds = 3288, distanceKm = 9.6),
        ActivityLogEntity("4", "2026-10-10", "Cycling", "Route", durationSeconds = 14704, distanceKm = 107.7),
        ActivityLogEntity("5", "2026-10-12", "Pool Swim", "Piscine", durationSeconds = 2700, distanceKm = 1.8),
        ActivityLogEntity("6", "2026-10-11", "Strength", "Muscu", durationSeconds = 3121),
    )

    @Test
    fun `categories dont la natation`() {
        assertEquals(DashboardStats.SportCategory.SWIM, DashboardStats.category("Pool Swim"))
        assertEquals(DashboardStats.SportCategory.SWIM, DashboardStats.category("Open Water Swim"))
        assertEquals(DashboardStats.SportCategory.STRENGTH, DashboardStats.category("Strength"))
    }

    @Test
    fun `kilometres de course par semaine et moyenne`() {
        val weekly = DashboardStats.weeklyFor(activities, DashboardStats.SportCategory.RUN, DashboardStats.Measure.KM, 2, today)
        assertEquals(listOf(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 12)), weekly.map { it.first })
        assertEquals(9.6 + 7.95, weekly[0].second, 0.001) // semaine du 5/10
        assertEquals(13.2, weekly[1].second, 0.001) // semaine en cours
        val (current, average) = DashboardStats.currentVsAverage(weekly)
        assertEquals(13.2, current, 0.001)
        assertEquals(17.55, average!!, 0.001)
    }

    @Test
    fun `heures de velo et de muscu`() {
        val bike = DashboardStats.weeklyFor(activities, DashboardStats.SportCategory.BIKE, DashboardStats.Measure.HOURS, 2, today)
        assertEquals(14704 / 3600.0, bike[0].second, 0.001)
        val strength = DashboardStats.weeklyFor(activities, DashboardStats.SportCategory.STRENGTH, DashboardStats.Measure.HOURS, 1, today)
        assertEquals(0.0, strength.single().second, 0.001) // la muscu du 11/10 est la semaine d'avant
    }

    @Test
    fun `distance de natation en metres`() {
        assertTrue(DashboardStats.distanceLabel(1.8, swim = true).replace(' ', ' ').replace(' ', ' ').startsWith("1 800 m"))
        assertTrue(DashboardStats.distanceLabel(13.2, swim = false).endsWith("km"))
        assertNull(DashboardStats.currentVsAverage(listOf(today to 3.0)).second)
    }

    @Test
    fun `arguments de l'inspecteur au type attendu`() {
        val props = Json.parseToJsonElement("""{"labelId": {"type": "integer"}, "sportType": {"type": "string"}}""").jsonObject
        val args = StrengthInspector.activityArgs(props, listOf("labelId"), activities[5].copy(labelId = "480960328121745708", sportType = "402"))
        assertEquals(480960328121745708L, args["labelId"]!!.jsonPrimitive.long)
        assertEquals("402", args["sportType"]!!.jsonPrimitive.content)
    }
}
