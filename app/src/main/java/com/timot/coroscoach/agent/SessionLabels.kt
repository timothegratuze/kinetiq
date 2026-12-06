package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.SessionLabelEntity
import com.timot.coroscoach.data.runCatchingCancellable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Type de séance déclaré au coach pour une course ou une sortie vélo déjà faite : séance libre (COROS la nomme
 * d'après le lieu, « Barcelone Course ») ou nom trompeur. L'app la renomme chez elle, jamais dans COROS (le serveur
 * ne le permet pas) : « Fractionné 10 x 400 m · Barcelone Course ». Ce qui se fie au nom en tient compte (séance clé,
 * repère de VMA, courbes de foulée) et les tours sont relus. Les répétitions ne se voient que si la montre les a
 * enregistrées en tours (séance lancée sur la montre, ou bouton tour à chaque répétition).
 */
object SessionLabels {
    /** [title] : début du nouveau nom, choisi pour être reconnu par les règles qui lisent le nom ([KeySession]…). */
    enum class Kind(val key: String, val title: String, val description: String) {
        EASY("footing", "Footing", "footing, endurance fondamentale"),
        RECOVERY("recuperation", "Récupération", "footing de récupération"),
        LONG("sortie_longue", "Sortie longue", "sortie longue"),
        TEMPO("tempo", "Tempo", "allure tempo continue"),
        THRESHOLD("seuil", "Seuil", "seuil, continu ou en fractions"),
        INTERVALS("fractionne", "Fractionné", "fractionné : intervalles, allure spécifique"),
        VO2("vma", "VMA", "VMA : 30/30, répétitions courtes et rapides"),
        HILLS("cotes", "Côtes", "côtes"),
        RACE("course", "Course", "course, compétition"),
        ;

        companion object {
            fun of(key: String?): Kind? = entries.firstOrNull { it.key == key?.trim()?.lowercase() }
        }
    }

    /** Retire l'étiquette. */
    const val NONE = "aucun"

    /** Types où des répétitions sont attendues dans les tours. */
    val REPEATED = setOf(Kind.INTERVALS, Kind.VO2, Kind.HILLS)

    /** « Fractionné 10 x 400 m · Barcelone Course ». */
    fun title(original: String, kind: Kind, structure: String): String =
        listOf(kind.title, structure.trim()).filter { it.isNotEmpty() }.joinToString(" ") + " · " + original

    /** Nom d'une activité lue dans COROS, étiquette appliquée. */
    fun apply(activity: ActivityLogEntity, label: SessionLabelEntity?): ActivityLogEntity {
        val kind = Kind.of(label?.kind) ?: return activity
        return activity.copy(title = title(activity.title, kind, label!!.structure))
    }
}

/** Outil `label_session` du coach : étiquette une séance, met à jour son nom et son débrief, relit ses tours. */
class SessionLabeler(
    private val db: CoachDatabase,
    /** Relit le détail COROS et les tours d'une séance, analysée sous son nouveau nom ; null si COROS est indisponible. */
    private val reanalyze: suspend (ActivityLogEntity) -> ActivityDetailEntity?,
) {
    private val day = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    private fun isRunOrBike(a: ActivityLogEntity): Boolean = DashboardStats.isRunOrBike(a.sport)

    suspend fun label(date: LocalDate, labelId: String?, kindKey: String, structure: String = ""): String {
        val kind = SessionLabels.Kind.of(kindKey)
        if (kind == null && kindKey.trim().lowercase() != SessionLabels.NONE) {
            return "Erreur : kind inconnu ($kindKey) ; valeurs : ${SessionLabels.Kind.entries.joinToString { it.key }}, ${SessionLabels.NONE}."
        }
        val sessions = db.metrics().activitiesBetween(date.toString(), date.toString()).filter(::isRunOrBike)
        val activity = when {
            sessions.isEmpty() -> return "Aucune course ni sortie vélo le $date dans l'historique de l'app (synchronise la montre, puis Suivi ↻)."
            labelId != null -> sessions.firstOrNull { it.labelId == labelId } ?: return "Séance $labelId introuvable le $date."
            sessions.size > 1 -> return "Plusieurs séances le $date : précise label_id parmi " + sessions.joinToString { "${it.labelId} (${it.title})" } + "."
            else -> sessions.single()
        }
        val original = db.sessionLabels().get(activity.labelId)?.originalTitle?.takeIf { it.isNotBlank() } ?: activity.title
        val title = if (kind == null) original else SessionLabels.title(original, kind, structure)
        if (kind == null) {
            db.sessionLabels().delete(activity.labelId)
        } else {
            db.sessionLabels().upsert(SessionLabelEntity(activity.labelId, activity.date, kind.key, structure.trim(), original))
        }
        val renamed = activity.copy(title = title)
        db.metrics().upsertActivities(listOf(renamed))
        val key = KeySession.matches(title, activity.durationSeconds, runOrBike = true)
        db.debriefs().get(activity.labelId)?.let { d ->
            db.debriefs().upsert(d.copy(title = title, keySession = key || db.races().on(activity.date) != null))
        }
        val detail = runCatchingCancellable { reanalyze(renamed) }.getOrNull()
        val work = LapAnalysis.workLaps(LapAnalysis.decode(detail?.laps))
        return buildString {
            append(if (kind == null) "Étiquette retirée : « $title »." else "Séance du ${date.format(day)} étiquetée : « $title ».")
            append(if (key) " Séance clé." else " Pas une séance clé.")
            when {
                detail == null -> append(" Tours non relus (COROS indisponible) : l'analyse garde l'ancien nom.")
                work.isNotEmpty() -> append(" Tours relus : ${work.size} répétitions repérées (${SameSession.structure(work)}).")
                kind in SessionLabels.REPEATED -> append(
                    " Tours relus, mais les répétitions ne s'y voient pas (tours au km seulement) : pour qu'elles comptent, " +
                        "lance la séance sur la montre ou appuie sur le bouton tour au début et à la fin de chaque répétition.",
                )
                else -> append(" Tours relus.")
            }
        }
    }
}
