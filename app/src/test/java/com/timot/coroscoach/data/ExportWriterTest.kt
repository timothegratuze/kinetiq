package com.timot.coroscoach.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class ExportWriterTest {
    @Test
    fun `nom de fichier date`() {
        assertEquals("coros-coach-2026-10-18.json", ExportWriter.fileName(LocalDate.of(2026, 10, 18)))
    }

    @Test
    fun `garde les 8 exports les plus recents et ignore les autres fichiers`() {
        val names = (1..10).map { "coros-coach-2026-%02d-01.json".format(it) } + listOf("notes.txt", "coros-coach-manuel.txt")
        val removed = ExportWriter.toDelete(names, keep = 8)
        assertEquals(listOf("coros-coach-2026-02-01.json", "coros-coach-2026-01-01.json"), removed)
    }

    @Test
    fun `rapports purges par sorte, les exports ne sont pas touches`() {
        val names = (1..7).map { "banc-coach-2026-10-%02d-1200.txt".format(it) } + "taille-requetes-2026-10-16.txt" + "coros-coach-2026-10-11.json"
        assertEquals(listOf("banc-coach-2026-10-02-1200.txt", "banc-coach-2026-10-01-1200.txt"), ExportWriter.toDelete(names, 5, "banc-coach-", ".txt"))
        assertEquals(emptyList<String>(), ExportWriter.toDelete(names, 5, "taille-requetes-", ".txt"))
    }
}
