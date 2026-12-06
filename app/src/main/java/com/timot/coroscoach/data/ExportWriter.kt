package com.timot.coroscoach.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.time.LocalDate

/**
 * Écrit les rapports sans donnée de santé (banc d'essai sur un athlète fictif, taille des requêtes) dans
 * Téléchargements/CoachCOROS (MediaStore : aucune permission, et les fichiers survivent à une désinstallation).
 * Android 9 : dossier propre à l'app. Les exports et la sonde COROS restent dans l'app ([PrivateExports]).
 */
object ExportWriter {
    const val FOLDER = "Kinetiq"
    const val PREFIX = "coros-coach-"
    private val relativePath = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/"

    /** Rapports de Téléchargements/CoachCOROS : les [REPORTS_KEEP] plus récents de chaque sorte sont gardés. */
    private val REPORT_PREFIXES = listOf("banc-coach-", "taille-requetes-")
    private const val REPORTS_KEEP = 5

    /** Sondes COROS (réponses brutes de santé) écrites ici avant qu'elles ne restent dans l'app. */
    private const val PROBE_PREFIX = "sonde-coros-"
    private const val MAINTENANCE = "maintenance"
    private const val LEGACY_PURGED = "legacy_exports_purged"

    fun fileName(date: LocalDate = LocalDate.now()) = "$PREFIX$date.json"

    /** Fichiers à supprimer pour n'en garder que [keep] (les plus récents d'après la date du nom). */
    fun toDelete(names: List<String>, keep: Int, prefix: String = PREFIX, suffix: String = ".json"): List<String> =
        names.filter { it.startsWith(prefix) && it.endsWith(suffix) }.sortedDescending().drop(keep)

    /** Anciens fichiers de santé du dossier (exports JSON, sondes COROS) : les rapports sans donnée de santé restent. */
    fun legacy(names: List<String>): List<String> =
        names.filter { (it.startsWith(PREFIX) && it.endsWith(".json")) || it.startsWith(PROBE_PREFIX) }

    /**
     * Une fois par installation : supprime les exports de santé et sondes COROS écrits ici avant qu'ils ne restent dans
     * l'app. Ceux d'une installation précédente n'appartiennent plus à l'app (MediaStore ne les lui montre pas) : ils
     * sont à supprimer à la main.
     */
    fun purgeLegacyOnce(context: Context) {
        val prefs = context.getSharedPreferences(MAINTENANCE, Context.MODE_PRIVATE)
        if (prefs.getBoolean(LEGACY_PURGED, false)) return
        deleteNamed(context, legacy(list(context)))
        prefs.edit().putBoolean(LEGACY_PURGED, true).apply()
    }

    /** Rapports qui s'accumulent (banc d'essai, taille des requêtes) : les plus anciens sont supprimés. */
    fun pruneReports(context: Context) {
        val names = list(context)
        REPORT_PREFIXES.forEach { prefix -> deleteNamed(context, toDelete(names, REPORTS_KEEP, prefix, ".txt")) }
    }

    /** Écrit le fichier et renvoie son emplacement lisible. */
    fun write(context: Context, name: String, text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
            File(dir, name).writeBytes(bytes)
            return "${dir.absolutePath}/$name"
        }
        val resolver = context.contentResolver
        // Ré-export le même jour : on remplace le fichier du jour.
        deleteNamed(context, listOf(name))
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".txt")) "text/plain" else "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("création du fichier impossible")
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("écriture impossible")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return "Téléchargements/$FOLDER/$name"
    }

    private fun list(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return File(context.getExternalFilesDir(null), "exports").list()?.toList().orEmpty()
        }
        val names = mutableListOf<String>()
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(relativePath),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(0)
        }
        return names
    }

    private fun deleteNamed(context: Context, names: List<String>) {
        if (names.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            names.forEach { File(File(context.getExternalFilesDir(null), "exports"), it).delete() }
            return
        }
        names.forEach { name ->
            runCatching {
                context.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(relativePath, name),
                )
            }
        }
    }
}
