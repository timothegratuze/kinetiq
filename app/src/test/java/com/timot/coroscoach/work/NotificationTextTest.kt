package com.timot.coroscoach.work

import com.timot.coroscoach.weather.MorningWeather
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationTextTest {
    @Test
    fun `markdown du coach rendu en texte simple`() {
        val reply = "## Avis du jour\n\n**Feu vert** pour le seuil.\n- échauffement 20'\n* retour au calme\n---\nVoir [le plan](https://x.y)."
        assertEquals(
            "Avis du jour\nFeu vert pour le seuil.\n• échauffement 20'\n• retour au calme\nVoir le plan.",
            NotificationText.plain(reply),
        )
    }

    @Test
    fun `texte court garde tel quel`() {
        val lines = listOf("Au programme : Seuil 4 x 6'", "Récup 82 % · VFC 64 ms")
        assertEquals(lines.joinToString("\n"), NotificationText.fit(lines))
    }

    @Test
    fun `texte trop long coupe par priorite avec la suite signalee`() {
        val lines = listOf(
            "Au programme : Seuil 4 x 6'",
            "• FC pendant le sommeil élevée (58 bpm, +6 vs nuits précédentes) : début de maladie ? Signale-le dans le journal si besoin",
            "Récup 41 % · VFC 52 ms (60-75) · Sommeil 5 h 40 (62) · FC repos 52",
            "Charge : ACWR 1,6 (pic) ; monotonie élevée",
            "Météo Lyon : 8 à 14 °C. Pluie probable de 7 h à 10 h (jusqu'à 70 %, 2,1 mm).",
        )
        val out = NotificationText.fit(lines)
        assertTrue(out, out.length <= NotificationText.MAX_CHARS)
        assertTrue(out.lines().size <= NotificationText.MAX_LINES)
        assertTrue(out.startsWith("Au programme : Seuil 4 x 6'\n• FC pendant le sommeil"))
        assertTrue(out.endsWith(NotificationText.MORE))
    }

    @Test
    fun `ligne coupee au mot avec points de suspension`() {
        val long = "mot ".repeat(120).trim()
        val out = NotificationText.fit(listOf(long))
        val first = out.lines().first()
        assertTrue(first, first.endsWith("mot…"))
        assertEquals(NotificationText.MORE, out.lines().last())
    }

    @Test
    fun `trop de lignes courtes ramenees au maximum`() {
        val out = NotificationText.fit((1..10).map { "ligne $it" })
        assertEquals(NotificationText.MAX_LINES, out.lines().size)
        assertEquals("ligne 1", out.lines().first())
        assertEquals(NotificationText.MORE, out.lines().last())
        assertFalse(NotificationText.fits((1..10).map { "ligne $it" }))
    }

    @Test
    fun `meteo detaillee si elle tient, sinon forme courte`() {
        val weather = MorningWeather("8–14 °C · pluie probable 70 %", "Météo Lyon : 8 à 14 °C. Pluie probable de 7 h à 10 h (jusqu'à 70 %, 2,1 mm).")
        assertTrue(Notifier.morning(listOf("Au programme : Footing"), weather).endsWith(weather.long))
        val busy = listOf(
            "Au programme : Seuil 4 x 6' + renforcement",
            "Récup 41 % · VFC 52 ms (60-75) · Sommeil 5 h 40 (62) · FC repos 52",
            "Charge : ACWR 1,6 (pic) ; monotonie élevée sur 7 jours",
            "• Sommeil court (5 h 40)",
            "• VFC sous la normale (52 ms < 60)",
        )
        val out = Notifier.morning(busy, weather)
        assertTrue(out, out.contains("Météo : ${weather.short}"))
        assertTrue(out.length <= NotificationText.MAX_CHARS)
    }
}
