package com.timot.coroscoach.data

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Exports et rapports qui contiennent des données de santé (export automatique, sonde COROS), gardés dans le stockage
 * privé de l'app : illisibles par les autres apps, une synchro cloud ou un PC branché, effacés à la désinstallation.
 * Une copie s'enregistre à la demande, où l'athlète veut (sélecteur de fichiers).
 */
object PrivateExports {
    const val PROBE_PREFIX = "sonde-coros-"
    const val PROBE_KEEP = 3

    private fun dir(context: Context) = File(context.filesDir, "exports").apply { mkdirs() }

    /** Écrit le fichier (remplace celui du même nom : ré-export le même jour). */
    fun write(context: Context, name: String, text: String): File =
        File(dir(context), name).apply { writeText(text, Charsets.UTF_8) }

    /** Le plus récent des fichiers commençant par [prefix] (d'après la date du nom), ou null. */
    fun latest(context: Context, prefix: String): File? =
        dir(context).listFiles()?.filter { it.name.startsWith(prefix) }?.maxByOrNull { it.name }

    /** Supprime les fichiers [prefix] au-delà des [keep] plus récents ; renvoie le nombre conservé. */
    fun prune(context: Context, prefix: String, keep: Int, suffix: String): Int {
        val files = dir(context).listFiles().orEmpty().associateBy { it.name }
        val old = ExportWriter.toDelete(files.keys.toList(), keep, prefix, suffix)
        old.forEach { files[it]?.delete() }
        return files.keys.count { it.startsWith(prefix) && it.endsWith(suffix) } - old.size
    }

    /** Copie [file] vers l'emplacement choisi dans le sélecteur de fichiers. */
    fun copyTo(context: Context, file: File, uri: Uri) {
        context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: error("fichier inaccessible")
    }
}
