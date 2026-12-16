package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings

/**
 * Semaine type réglée par l'athlète dans l'app (Réglages › Semaine type) : séances par semaine de chaque discipline.
 * Valeurs par défaut choisies par l'athlète le 01/12/2026 : [RUN_DEFAULT] courses, [SWIM_DEFAULT] natations,
 * 2 séances de muscu (défaut de [StrengthTarget] pour la priorité course) et [BIKE_DEFAULT] sortie vélo.
 * Lue par le coach (section « Semaine type » du contexte) et par le brief de la semaine (natation, vélo, muscu) ; les
 * jours de course de la charpente sont fixés à sa construction (`build_frame`), d'après ce réglage.
 */
data class WeekShape(
    val run: Int = RUN_DEFAULT,
    val swim: Int = SWIM_DEFAULT,
    val bike: Int = BIKE_DEFAULT,
    val strength: StrengthTarget.Preference = StrengthTarget.Preference(),
) {
    /** « Course 4 · natation 2 · muscu 2 (priorité course, défaut de l'app) · vélo 1, par semaine. » */
    fun describe(): String {
        val origin = if (strength.sessions != null) "réglage de l'athlète" else "défaut de l'app"
        return "Course $run · natation $swim · muscu ${StrengthTarget.base(strength)} (priorité ${strength.priority.label}, $origin) · vélo $bike, par semaine."
    }

    /** Ligne vélo du brief de la semaine ; [recovery] : semaine de récup, une sortie facile et courte ([RecoveryWeek]). */
    fun bikeLine(recovery: Boolean = false): String =
        if (bike <= 0) "Pas de vélo cette semaine (réglage de l'athlète)."
        else if (recovery) "Vélo : 1 sortie facile cette semaine, ${RecoveryWeek.text(RecoveryWeek.BIKE_MAX_MIN)} au plus (semaine de récup)."
        else "Vélo d'endurance : $bike sortie${if (bike > 1) "s" else ""} cette semaine, en complément de la course (réglage de l'athlète)."

    companion object {
        const val RUN_DEFAULT = 4
        const val SWIM_DEFAULT = 2
        const val BIKE_DEFAULT = 1

        /** Bornes des réglages : jours de course acceptés par la charpente (2 à 7), le reste au choix de l'app. */
        val RUN_RANGE = 2..7
        val SWIM_RANGE = 0..4
        val BIKE_RANGE = 0..4

        fun from(s: Settings): WeekShape = WeekShape(
            run = s.runSessions.coerceIn(RUN_RANGE),
            swim = s.swimSessions.coerceIn(SWIM_RANGE),
            bike = s.bikeSessions.coerceIn(BIKE_RANGE),
            strength = StrengthTarget.preference(s.strengthPriority, s.strengthSessions),
        )
    }
}
