package com.timot.coroscoach.ui

import androidx.compose.ui.graphics.Color
import com.timot.coroscoach.ui.charts.LineSeries
import com.timot.coroscoach.ui.charts.barSummary
import com.timot.coroscoach.ui.charts.lineSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bandeau d'erreur actionnable et graphiques lisibles par TalkBack. */
class UxLotCTest {

    @Test
    fun `session COROS expiree reconnue, panne reseau non`() {
        assertTrue(FriendlyError.isSession("HTTP 401 Unauthorized"))
        assertTrue(FriendlyError.isSession("COROS non connecté"))
        assertFalse(FriendlyError.isSession("Unable to resolve host mcp.coros.com"))
        assertFalse(FriendlyError.isSession("Request timeout"))
        // Base locale illisible : à réessayer, pas à reconnecter.
        assertFalse(FriendlyError.isSession("no such table: strength_sessions (code 1 SQLITE_ERROR)"))
        assertTrue(FriendlyError.isSession("Session expired"))
        assertEquals("Session COROS expirée : reconnecte COROS dans Réglages.", FriendlyError.of("token revoked"))
    }

    @Test
    fun `resume d'un graphique en courbes - derniere valeur et etendue`() {
        val hrv = LineSeries("VFC", Color.Green, listOf(62f, null, 70f, 68f)) { "${it.toInt()} ms" }
        assertEquals(
            "VFC : 68 ms (01/12), de 62 ms à 70 ms sur la période.",
            lineSummary(listOf("04/11", "13/11", "22/11", "01/12"), listOf(hrv)),
        )
        assertEquals("Pas de données sur la période.", lineSummary(listOf("a"), listOf(hrv.copy(values = listOf(null)))))
    }

    @Test
    fun `resume d'un graphique en barres - derniere et maximum`() {
        assertEquals(
            "3 barres. Dernière : 120 (S48). Maximum : 300 (S47).",
            barSummary(listOf("S46", "S47", "S48"), listOf(200f, 300f, 120f)) { it.toInt().toString() },
        )
    }
}
