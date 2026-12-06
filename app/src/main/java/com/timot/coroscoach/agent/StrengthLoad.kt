package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import kotlin.math.roundToInt

/**
 * La muscu dans la charge de séance (méthode de Foster : durée × RPE), sans saisie en plus.
 *
 * Choix de l'athlète (« déduire des RPE de séries ») et de l'app, à valider, sans source publiée :
 * - RPE de séance = moyenne des RPE saisis par série, arrondie. Les deux échelles diffèrent : le RPE de série se lit en
 *   répétitions en réserve (10 = échec), le RPE de séance de Foster sur une échelle de 0 à 10 donnée après la séance ;
 *   aucune correspondance publiée n'est retenue ici. Sans RPE saisi, la séance garde le RPE par défaut de la muscu.
 * - Séance saisie dans l'app sans activité COROS : comptée comme une activité de muscu de [SET_MINUTES] min par série
 *   (effort et repos compris). Quand la séance COROS du jour arrive, la saisie lui est rattachée et n'est plus comptée
 *   deux fois ([StrengthEntry]).
 * Un RPE déclaré au débrief prime toujours sur l'estimation.
 */
object StrengthLoad {
    /** Durée prêtée à une série d'une séance saisie dans l'app (effort et repos) : choix à valider. */
    const val SET_MINUTES = 3.0

    /** RPE de séance déduit des séries ; null sans aucun RPE saisi. */
    fun sessionRpe(session: StrengthSessionEntity): Int? {
        val rpes = StrengthParser.exercises(session).flatMap { ex -> StrengthRecords.series(ex).mapNotNull { it.rpe } }
        return rpes.takeIf { it.isNotEmpty() }?.average()?.roundToInt()?.coerceIn(1, 10)
    }

    /** RPE de séance déduits, par identifiant de séance (celui de l'activité COROS pour une séance de la montre). */
    fun rpeByLabel(sessions: List<StrengthSessionEntity>): Map<String, Int> =
        sessions.mapNotNull { s -> sessionRpe(s)?.let { s.labelId to it } }.toMap()

    /** Séances saisies dans l'app sans activité COROS correspondante, sous forme d'activités de muscu. */
    fun manualActivities(sessions: List<StrengthSessionEntity>, activities: List<ActivityLogEntity>): List<ActivityLogEntity> {
        val known = activities.mapTo(HashSet()) { it.labelId }
        return sessions.filter { StrengthEntry.isManual(it.labelId) && it.labelId !in known && it.sets > 0 }.map { s ->
            ActivityLogEntity(
                labelId = s.labelId,
                date = s.date,
                sport = "Musculation (saisie dans l'app)",
                title = "Muscu saisie dans l'app",
                durationSeconds = (s.sets * SET_MINUTES * 60).roundToInt(),
            )
        }
    }
}
