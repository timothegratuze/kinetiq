package com.timot.coroscoach.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Fichiers d'export : anciens fichiers de santé du dossier partagé, exports gardés dans l'app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ExportCleanupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `anciens exports de sante supprimes une fois, rapports gardes`() {
        // Android 9 : le dossier propre à l'app tient lieu de Téléchargements/Kinetiq.
        val dir = File(app.getExternalFilesDir(null), "exports").apply { mkdirs() }
        listOf("coros-coach-2026-10-12.json", "sonde-coros-2026-10-14.txt", "banc-coach-2026-10-16-1200.txt").forEach { File(dir, it).writeText("x") }
        ExportWriter.purgeLegacyOnce(app)
        assertEquals(listOf("banc-coach-2026-10-16-1200.txt"), dir.list()!!.sorted())
        // Une fois par installation : un fichier écrit ensuite (copie choisie par l'athlète) n'est pas touché.
        File(dir, "coros-coach-2026-10-20.json").writeText("x")
        ExportWriter.purgeLegacyOnce(app)
        assertTrue(File(dir, "coros-coach-2026-10-20.json").exists())
    }

    @Test
    fun `anciens fichiers de sante reconnus, rapports a part`() {
        val names = listOf("coros-coach-2026-10-12.json", "sonde-coros-2026-10-14.txt", "taille-requetes-2026-10-16.txt", "coros-coach-notes.txt")
        assertEquals(listOf("coros-coach-2026-10-12.json", "sonde-coros-2026-10-14.txt"), ExportWriter.legacy(names))
    }

    @Test
    fun `exports prives, les plus recents gardes`() {
        (1..10).forEach { PrivateExports.write(app, "coros-coach-2026-10-%02d.json".format(it), "{}") }
        assertEquals(8, PrivateExports.prune(app, ExportWriter.PREFIX, 8, ".json"))
        assertEquals("coros-coach-2026-10-10.json", PrivateExports.latest(app, ExportWriter.PREFIX)!!.name)
        assertFalse(File(app.filesDir, "exports/coros-coach-2026-10-02.json").exists())
        assertTrue(File(app.filesDir, "exports/coros-coach-2026-10-03.json").exists())
    }
}
