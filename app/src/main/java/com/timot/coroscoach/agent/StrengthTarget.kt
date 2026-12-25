package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity

/**
 * Séances de muscu visées par semaine, selon la priorité de l'athlète (course ou force, réglée dans l'app) et la
 * semaine de la charpente. Le réglage de l'athlète remplace le défaut, sauf en affûtage, récupération et semaine allégée.
 *
 * Sources (lues en résumé, textes intégraux à vérifier) et choix, à valider par l'athlète :
 * - priorité course : [RUN_DEFAULT] séances, bas de la fourchette de 2 à 3 séances par semaine recommandée pour l'économie
 *   de course (Blagrove 2018, Sports Med, revue systématique de 24 études ; coureurs plutôt entraînés) ;
 * - priorité force : [STRENGTH_DEFAULT] séances ; gains de force plus grands de 1 à 3 séances par semaine, mais surtout
 *   par le volume total : à volume égal, pas d'effet de la fréquence (Grgic 2018, Sports Med, méta-analyse ; sujets
 *   surtout peu entraînés) ;
 * - affûtage et récupération : [MAINTENANCE] séance à intensité gardée, ce qui entretient la force (Spiering 2021, JSCR,
 *   revue ; Rønnestad 2010, cyclistes entraînés). L'appliquer à l'affûtage est un choix de l'app : volume réduit,
 *   intensité gardée (Murach & Bagley 2015 pour la force ; Mujika & Padilla 2003 pour l'endurance) ;
 * - semaine de récup (allégée) : [DELOAD] séance plus légère, choix de l'athlète du 16/12/2026 (sources et contenu :
 *   [RecoveryWeek]).
 */
object StrengthTarget {
    enum class Priority(val label: String) { RUN("course"), STRENGTH("force") }

    data class Preference(val priority: Priority = Priority.RUN, val sessions: Int? = null)

    const val RUN_DEFAULT = 2
    const val STRENGTH_DEFAULT = 3
    const val MAINTENANCE = 1
    const val DELOAD = 1

    /** Réglage stocké (priorité « RUN » / « STRENGTH », séances 0 = défaut) vers la préférence. */
    fun preference(priority: String, sessions: Int): Preference =
        Preference(Priority.entries.firstOrNull { it.name == priority } ?: Priority.RUN, sessions.takeIf { it > 0 })

    fun base(pref: Preference): Int = pref.sessions ?: if (pref.priority == Priority.STRENGTH) STRENGTH_DEFAULT else RUN_DEFAULT

    /** Séances visées la semaine [week] de la charpente (null : pas de charpente active). */
    fun forWeek(pref: Preference, week: FrameWeekEntity?): Int = when {
        week == null -> base(pref)
        week.phase == RaceModels.Phase.TAPER.name || week.phase == RaceModels.Phase.RECOVERY.name -> minOf(base(pref), MAINTENANCE)
        week.deload -> minOf(base(pref), DELOAD)
        else -> base(pref)
    }

    /** Ligne d'une semaine de l'onglet Plan : séances faites et prévues face à la cible ; dit ce qui manque. */
    fun weekLine(target: Int, done: Int, planned: Int): String {
        val parts = listOfNotNull(
            "$done faite${if (done > 1) "s" else ""}".takeIf { done > 0 },
            "$planned prévue${if (planned > 1) "s" else ""}".takeIf { planned > 0 },
        ).ifEmpty { listOf("aucune prévue") }
        val missing = target - done - planned
        return "Muscu : ${parts.joinToString(", ")} sur $target visée${if (target > 1) "s" else ""}" + if (missing > 0) " · $missing à placer" else ""
    }

    /** Ligne du brief et du contexte : cible, d'où elle vient, et séances faites la semaine d'avant si connues. */
    fun line(pref: Preference, week: FrameWeekEntity?, doneLastWeek: Int? = null): String {
        val n = forWeek(pref, week)
        val origin = if (pref.sessions != null) "réglage de l'athlète" else "défaut de l'app"
        val why = when {
            week == null -> null
            week.phase == RaceModels.Phase.TAPER.name -> "affûtage : entretien, intensité gardée, volume réduit"
            week.phase == RaceModels.Phase.RECOVERY.name -> "récupération : entretien"
            week.deload -> "semaine de récup : ${RecoveryWeek.STRENGTH}"
            else -> null
        }
        return "Muscu visée : $n séance${if (n > 1) "s" else ""} cette semaine (priorité ${pref.priority.label}, $origin" +
            (why?.let { " ; $it" }.orEmpty()) + ")" +
            (doneLastWeek?.let { " ; faites la semaine dernière : $it" }.orEmpty()) + "."
    }
}
