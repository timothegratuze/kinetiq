package com.timot.coroscoach.ui

import com.timot.coroscoach.data.db.WellnessEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class UxHelpersTest {
    private val zone = ZoneId.of("Europe/Paris")
    private fun at(h: Int, m: Int, day: Int = 4) = LocalDateTime.of(2026, 11, day, h, m).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `age de la derniere lecture COROS en clair`() {
        val now = at(14, 0)
        assertNull(SyncAge.label(null, now, zone))
        assertEquals("à l'instant", SyncAge.label(at(13, 59, ) + 30_000, now, zone))
        assertEquals("il y a 12 min", SyncAge.label(at(13, 48), now, zone))
        assertEquals("il y a 5 h", SyncAge.label(at(8, 30), now, zone))
        assertEquals("hier", SyncAge.label(at(22, 0, day = 3), now, zone))
        assertEquals("le 1/11", SyncAge.label(at(9, 0, day = 1), now, zone))
    }

    @Test
    fun `erreurs techniques traduites`() {
        assertEquals("Pas de réseau : vérifie ta connexion, puis réessaie.", FriendlyError.of("Unable to resolve host \"api.coros.com\""))
        assertTrue(FriendlyError.of("HTTP 401 Unauthorized").startsWith("Session COROS expirée"))
        assertTrue(FriendlyError.of("SocketTimeoutException: timeout").startsWith("COROS met trop de temps"))
        assertTrue(FriendlyError.of("429 Too Many Requests").startsWith("Trop de requêtes"))
        assertEquals("Lecture impossible : calendrier vide", FriendlyError.of("calendrier vide"))
        assertEquals("Lecture impossible. Réessaie dans un moment.", FriendlyError.of(null))
    }

    @Test
    fun `journal modifie seulement si un champ de l'ecran change`() {
        val base = WellnessEntity(date = "2026-11-04", feeling = "good", caffeineSources = "coffee,tea", caffeineLastHour = 14)
        assertFalse(JournalDraft.changed(base, base.copy(updatedAt = 0, caffeineSources = "tea,coffee")))
        assertTrue(JournalDraft.changed(base, base.copy(note = "jambes lourdes")))
        assertTrue(JournalDraft.changed(base, base.copy(caffeineLastHour = 16)))
        // Pas encore de journal : l'écran vide n'est pas une modification.
        assertFalse(JournalDraft.changed(null, WellnessEntity(date = "2026-11-04")))
        assertTrue(JournalDraft.changed(null, WellnessEntity(date = "2026-11-04", fatigue = 3)))
    }
}
