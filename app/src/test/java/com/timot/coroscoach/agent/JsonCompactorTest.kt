package com.timot.coroscoach.agent

import com.timot.coroscoach.mcp.CorosMcpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonCompactorTest {

    private val longText = buildString {
        appendLine("Training Load Assessment")
        repeat(30) { i -> appendLine("2026-09-${10 + i % 20}\nShort-Term Load: ${100 + i}\nLoad Ratio: 1.${i}") }
    }

    @Test
    fun `texte encode en chaine JSON n'est plus tronque a 400 caracteres`() {
        val encoded = kotlinx.serialization.json.JsonPrimitive(longText).toString()
        val out = JsonCompactor.compact(encoded, 10_000)
        assertFalse(out.startsWith("\""))
        assertTrue(out.contains("\n"))
        assertTrue(out.length > 400)
        assertTrue(out.endsWith("Load Ratio: 1.29"))
    }

    @Test
    fun `retire les coordonnees GPS des sorties`() {
        val text = "1. Outdoor Run — 2026-10-13\n   Start Coordinates: 41.0, 2.0\n   Distance: 13.20 km"
        val out = JsonCompactor.compact(text, 1_000)
        assertFalse(out.contains("Coordinates"))
        assertTrue(out.contains("Distance: 13.20 km"))
    }

    @Test
    fun `le budget maxChars reste respecte`() {
        val out = JsonCompactor.compact(longText, 100)
        assertTrue(out.endsWith("…[tronqué]"))
        assertEquals(100 + "…[tronqué]".length, out.length)
    }

    @Test
    fun `retire les series temporelles et deduplique les consignes repetees`() {
        val hint = "To view or modify this workout, use queryScheduledWorkoutDetails then updateScheduledWorkout with this date and idInPlan."
        val text = """
            HRV Assessment — Last 7 days
            2026-10-14:
              HRV Avg: 83 ms — Normal
            Sleep HRV Time Series — Last 7 days
            2026-10-08:
              timestamp=1791410990, timezone=8, hrv=59 ms, status=4, confidence=100000
              timestamp=1791411290, timezone=8, hrv=73 ms, status=4, confidence=100000
            2026-10-14
            EF 40'
            $hint
            2026-10-15
            EF 30'
            $hint
            Time Window: startTimestamp=1 | endTimestamp=2
        """.trimIndent()
        val out = JsonCompactor.compact(text, 10_000, JsonCompactor.SNAPSHOT_EXTRA_DROPS)
        assertTrue(out.contains("HRV Avg: 83 ms"))
        assertFalse(out.contains("timestamp=1791410990"))
        assertFalse(out.contains("Time Series"))
        assertFalse(out.contains("Time Window"))
        assertEquals(1, Regex("To view or modify").findAll(out).count())
        assertTrue(out.contains("EF 30'"))
    }

    @Test
    fun `decode le texte COROS encode en JSON`() {
        assertEquals("Recovery: 90%\nLevel: ok", CorosMcpClient.unwrapJsonString("\"Recovery: 90%\nLevel: ok\""))
        assertEquals("texte brut", CorosMcpClient.unwrapJsonString("texte brut"))
        assertEquals("\"pas fermé", CorosMcpClient.unwrapJsonString("\"pas fermé"))
    }
}
