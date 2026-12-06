package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.MemoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MemoryBookTest {
    private val notes = listOf(
        MemoryEntity(id = 4, text = "Préfère courir le matin"),
        MemoryEntity(id = 9, text = "Genou gauche sensible en descente"),
        MemoryEntity(id = 12, text = "Vélo le samedi"),
    )

    @Test
    fun `numeros continus dans l'ordre d'ajout`() {
        assertEquals(listOf(1 to 4L, 2 to 9L, 3 to 12L), MemoryBook.numbered(notes.reversed()).map { it.first to it.second.id })
        assertEquals(12L, MemoryBook.byNumber(notes, 3)!!.id)
        assertNull(MemoryBook.byNumber(notes, 4))
        assertEquals("- [#1] Préfère courir le matin\n- [#2] Genou gauche sensible en descente\n- [#3] Vélo le samedi", MemoryBook.describe(notes))
    }

    @Test
    fun `doublons reperes sans tenir compte des accents ni de la casse`() {
        assertEquals(2, MemoryBook.duplicate(notes, "genou gauche SENSIBLE en descente !")!!.first)
        assertEquals(1, MemoryBook.duplicate(notes, "Préfère courir le matin, avant le travail")!!.first) // contient une note existante
        assertNull(MemoryBook.duplicate(notes, "Allergie au gluten"))
    }

    @Test
    fun `donnees de l'ecran Plan pour le coach`() {
        val text = ScreenContext.plan(listOf(PlanRow("SL 18 km", "samedi 17 oct.", "Estimated Time: 1:35:00", isoDate = "2026-10-17"), PlanRow("EF 40'", null, "", isoDate = "2026-10-18")))
        assertEquals("Écran Plan : calendrier COROS des 4 prochaines semaines, lu à l'instant.\n- samedi 17 oct. · SL 18 km · Estimated Time: 1:35:00\n- 2026-10-18 · EF 40'", text)
    }
}
