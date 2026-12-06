package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.util.Locale

/**
 * Meilleures performances par exercice (calcul local, sans IA), à consulter à la salle : 1RM estimé (Epley), charge la
 * plus lourde, meilleure charge pour chaque nombre de répétitions déjà fait, dernière séance et la cible pour faire
 * mieux la prochaine fois.
 */
object StrengthRecords {
    /**
     * Hausse de charge proposée (kg) : plus petit écart courant entre deux disques (2 × 1,25 kg). Choix à valider :
     * l'ACSM (2009) parle de 2 à 10 % quand la cible est dépassée de 1 à 2 répétitions, sans incrément fixe.
     */
    const val INCREMENT_KG = 2.5

    /**
     * RPE au-delà duquel on ne propose pas de charger plus : 9 = une répétition en réserve. Choix à valider : l'échelle
     * en répétitions en réserve (Zourdos 2016) ne donne pas de règle de progression.
     */
    const val PROGRESS_RPE = 8.5

    data class Lift(val reps: Int, val kg: Double, val date: LocalDate, val rpe: Double? = null) {
        val e1rm: Double get() = StrengthParser.e1rm(kg, reps)
    }

    data class Exercise(
        val name: String,
        val groups: List<MuscleGroup>,
        /** Meilleure série au sens du 1RM estimé ; null au poids du corps. */
        val bestE1rm: Lift?,
        val heaviest: Lift?,
        /** Meilleure charge (ou, au poids du corps, la série) pour chaque nombre de répétitions fait, du plus petit au plus grand. */
        val byReps: List<Lift>,
        val lastDate: LocalDate,
        val lastSets: List<SetDone>,
        val sessions: Int,
        /** Cible proposée pour la prochaine séance, lisible ; null si rien à proposer. */
        val target: String?,
    )

    private fun kg(v: Double) = String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

    fun setLabel(reps: Int, kg: Double): String = if (kg <= 0) "$reps rép. au poids du corps" else "$reps × ${kg(kg)} kg"

    /** Séries d'un exercice dans une séance : détaillées (version 4), sinon la meilleure série seule. */
    fun series(ex: ExerciseVolume): List<SetDone> = ex.series.ifEmpty {
        if (ex.bestReps > 0) listOf(SetDone(ex.bestReps, ex.bestKg, ex.rpe)) else emptyList()
    }

    /**
     * Cible de la prochaine séance d'après la meilleure série de la dernière (choix à valider, voir [PROGRESS_RPE] et
     * [INCREMENT_KG]) : RPE connu et au plus 8,5, même nombre de répétitions avec [INCREMENT_KG] de plus ; RPE plus
     * haut, une répétition de plus à la même charge ; RPE 10, la même série à refaire. Sans RPE : une répétition de
     * plus. Au poids du corps : une répétition de plus.
     */
    fun target(last: List<SetDone>): String? {
        val top = last.maxWithOrNull(compareBy<SetDone> { StrengthParser.e1rm(it.kg, it.reps) }.thenBy { it.kg }.thenBy { it.reps }) ?: return null
        if (top.kg <= 0) return "${top.reps + 1} rép. au poids du corps (dernière fois ${top.reps})"
        val rpe = top.rpe
        return when {
            rpe != null && rpe >= 10.0 -> "${setLabel(top.reps, top.kg)} à refaire plus facilement (RPE 10 la dernière fois)"
            rpe != null && rpe <= PROGRESS_RPE -> "${setLabel(top.reps, top.kg + INCREMENT_KG)} (dernière fois ${setLabel(top.reps, top.kg)} à RPE ${StrengthEntry.rpeText(rpe)})"
            else -> "${setLabel(top.reps + 1, top.kg)} (dernière fois ${setLabel(top.reps, top.kg)}${rpe?.let { " à RPE ${StrengthEntry.rpeText(it)}" }.orEmpty()})"
        }
    }

    /** Exercices nommés de toutes les séances, du plus récemment travaillé au plus ancien. */
    fun compute(sessions: List<StrengthSessionEntity>): List<Exercise> {
        data class Row(val date: LocalDate, val ex: ExerciseVolume)
        val rows = sessions.mapNotNull { s -> runCatching { LocalDate.parse(s.date) }.getOrNull()?.let { d -> d to s } }
            .flatMap { (d, s) -> StrengthParser.exercises(s).map { Row(d, it) } }
        return rows.groupBy { plainText(it.ex.name.trim()) }.map { (_, list) ->
            val sorted = list.sortedBy { it.date }
            val lifts = sorted.flatMap { r -> series(r.ex).map { Lift(it.reps, it.kg, r.date, it.rpe) } }
            val loaded = lifts.filter { it.kg > 0 }
            // À égalité, la plus ancienne : le record date du jour où il a été fait.
            val bestE1rm = loaded.filter { it.e1rm > 0 }.maxWithOrNull(compareBy<Lift> { it.e1rm }.thenByDescending { it.date })
            val heaviest = loaded.maxWithOrNull(compareBy<Lift> { it.kg }.thenBy { it.reps }.thenByDescending { it.date })
            val byReps = lifts.groupBy { it.reps }.mapNotNull { (_, l) -> l.maxWithOrNull(compareBy<Lift> { it.kg }.thenByDescending { it.date }) }
                .sortedBy { it.reps }
            val last = sorted.last()
            val lastSets = sorted.filter { it.date == last.date }.flatMap { series(it.ex) }
            Exercise(
                name = last.ex.name,
                groups = last.ex.muscles.ifEmpty { Muscles.groups(last.ex.name) },
                bestE1rm = bestE1rm,
                heaviest = heaviest,
                byReps = byReps,
                lastDate = last.date,
                lastSets = lastSets,
                sessions = sorted.map { it.date }.distinct().size,
                target = target(lastSets),
            )
        }.sortedWith(compareByDescending<Exercise> { it.lastDate }.thenBy { it.name })
    }
}
