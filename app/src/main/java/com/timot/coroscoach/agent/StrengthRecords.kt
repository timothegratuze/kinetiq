package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.StrengthSessionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

/**
 * Meilleures performances par exercice (calcul local, sans IA), à consulter à la salle : 1RM estimé (Epley), charge la
 * plus lourde, meilleure charge pour chaque nombre de répétitions déjà fait, dernière séance et la cible pour faire
 * mieux la prochaine fois.
 */
object StrengthRecords {
    /**
     * Hausse de charge proposée (kg) : plus petit écart courant entre deux disques (2 × 1,25 kg). Choix validé par
     * l'athlète le 23/12/2026 : l'ACSM (2009) parle de 2 à 10 % quand la cible est dépassée de 1 à 2 répétitions, sans
     * incrément fixe.
     */
    const val INCREMENT_KG = 2.5

    /**
     * RPE au-delà duquel on ne propose pas de charger plus : 9 = une répétition en réserve. Choix validé par l'athlète
     * le 23/12/2026 : l'échelle en répétitions en réserve (Zourdos 2016) ne donne pas de règle de progression.
     */
    const val PROGRESS_RPE = 8.5

    /**
     * Hausse de charge plafonnée à cette part de la charge (2 à 10 % ; ACSM 2009) : sous 25 kg, [INCREMENT_KG] fait trop
     * et l'exercice progresse par les répétitions.
     */
    const val MAX_STEP = 0.10

    /** Répétitions à partir desquelles la charge monte quand même : au-delà, le 1RM estimé n'a plus de sens. */
    const val MAX_REPS = 15

    /** Moins de répétitions que cela après une hausse : le pas est trop grand pour cette charge, on ajoute des répétitions. */
    private const val MIN_REPS = 5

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
        /** Ses suites, une par séance type où il est prévu ([StrengthHistory.tracks]). */
        val tracks: List<StrengthHistory.Track> = emptyList(),
        /** Pas de charge choisi par l'athlète ; null : règle de l'app. */
        val step: Double? = null,
    ) {
        /** Séries d'un jour [mode], comme dans la séance proposée ; prévu dans plusieurs, celles de la dernière faite. */
        fun day(today: LocalDate, mode: StrengthPlan.Mode): StrengthBaseline.Today? =
            tracks.maxByOrNull { it.perfs.last().date }?.let { StrengthBaseline.today(it.perfs, it.sets, step, today, mode, lastDone = lastDate) }
    }

    private fun kg(v: Double) = String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

    fun setLabel(reps: Int, kg: Double): String = if (kg <= 0) "$reps rép. au poids du corps" else "$reps × ${kg(kg)} kg"

    /** Séries d'un exercice dans une séance : détaillées (version 4), sinon la meilleure série seule. */
    fun series(ex: ExerciseVolume): List<SetDone> = ex.series.ifEmpty {
        if (ex.bestReps > 0) listOf(SetDone(ex.bestReps, ex.bestKg, ex.rpe)) else emptyList()
    }

    enum class Step {
        /** Un pas de charge de plus sur toutes les séries de travail. */
        LOAD,

        /** Une répétition de plus : la première série de travail, ou chacune pour regagner des répétitions perdues. */
        REP,

        /** Séries finies sous la meilleure : elles remontent d'abord. */
        FILL,

        /** RPE 10 : la même séance à refaire. */
        REDO,
    }

    /** Séance suivante d'un exercice : [sets], toutes ses séries dans l'ordre (sans RPE), et ce qui change ([step]). */
    data class Next(val step: Step, val top: SetDone, val goal: SetDone, val rpe: Double?, val work: List<SetDone>, val sets: List<SetDone>)

    /** Séries de travail : toutes celles à la charge de la meilleure, qu'elle soit la première ou la dernière (rangs dans [sets]). */
    fun work(sets: List<SetDone>): List<Int> {
        val top = sets.maxWithOrNull(StrengthBaseline.LEVEL) ?: return emptyList()
        return sets.indices.filter { sets[it].kg == top.kg }
    }

    /**
     * RPE de l'exercice : le plus haut de ses séries de travail. Un RPE facile ne compte que si la dernière d'entre
     * elles est notée : la première seule ne dit rien des suivantes, plus dures (choix de l'app, validé par l'athlète).
     */
    fun workRpe(sets: List<SetDone>): Double? {
        val work = work(sets)
        val rated = work.mapNotNull { sets[it].rpe }.maxOrNull() ?: return null
        return rated.takeIf { it > PROGRESS_RPE || sets[work.last()].rpe != null }
    }

    /** Répétitions à [kg] pour le même 1RM estimé (Epley) que [reps] à [from] : la charge monte, l'effort non. */
    private fun worth(reps: Int, from: Double, kg: Double): Int = (30 * (from * (1 + reps / 30.0) / kg - 1) + 1e-6).toInt()

    private fun small(kg: Double, step: Double?): Boolean = kg * MAX_STEP < (step ?: INCREMENT_KG)

    /** Charge au-dessus de [kg]. Petite charge sans pas choisi : 1 kg sous la barre à vide, comme les boutons de réglage. */
    fun heavier(kg: Double, step: Double?): Double = kg + (step ?: if (small(kg, null) && kg < StrengthPlan.BAR_KG) 1.0 else INCREMENT_KG)

    /**
     * Progression d'une séance à l'autre (choix validés, voir [PROGRESS_RPE], [INCREMENT_KG] et [MAX_STEP]), lue sur
     * les séries de travail ([work]) et leur RPE ([workRpe]). Les autres séries (montée en charge, séries plus légères)
     * restent les mêmes. [step] : pas de charge choisi pour cet exercice, sinon [INCREMENT_KG].
     *
     * [base] : répétitions de départ de l'exercice ([StrengthBaseline.Reference.base]) ; null, celles de la meilleure
     * série. Choix de l'app, validés par l'athlète le 23/12/2026 :
     * - une série n'est « courte » que sous ce nombre : 6, 5, 5, 5 proposés par l'app à un exercice en 5 et faits
     *   facilement font monter la charge, au lieu d'attendre trois séances que les autres séries passent à 6 ;
     * - sans RPE ou au-dessus de [PROGRESS_RPE], les répétitions gagnées finissent par valoir le pas de charge (même 1RM
     *   estimé) : la charge monte et les répétitions reviennent au départ, au lieu de grimper sans fin ;
     * - à [MAX_REPS] répétitions, même retour, avec moins de répétitions qu'au départ si le pas est grand ;
     * - un jour facile, chaque série sous ce nombre regagne une répétition, l'équivalent d'un pas de charge : une à la
     *   fois en tout, un seul mauvais jour (4 × 3 au lieu de 4 × 5) coûterait huit séances.
     */
    fun next(last: List<SetDone>, step: Double? = null, base: Int? = null): Next? {
        val top = last.maxWithOrNull(StrengthBaseline.LEVEL) ?: return null
        val work = work(last)
        val rpe = workRpe(last)
        val weakest = work.minOf { last[it].reps }
        val aim = base ?: top.reps
        // Sous les répétitions de départ d'abord, puis sous la meilleure série.
        val short = work.firstOrNull { last[it].reps < minOf(aim, top.reps) } ?: work.firstOrNull { last[it].reps < top.reps }
        val small = small(top.kg, step)
        val easy = rpe != null && rpe <= PROGRESS_RPE
        val heavier = heavier(top.kg, step)
        val worth = worth(weakest, top.kg, heavier)
        val capped = short == null && weakest >= aim && worth >= MIN_REPS && (top.reps == MAX_REPS || (small && easy && top.reps > MAX_REPS))
        val change = when {
            rpe != null && rpe >= 10.0 -> Step.REDO
            top.kg > 0 && ((easy && !small && weakest >= aim) || worth >= aim || capped) -> Step.LOAD
            short != null -> Step.FILL
            else -> Step.REP
        }
        val raised = when (change) {
            Step.LOAD -> work
            Step.REDO -> emptyList()
            Step.FILL, Step.REP -> work.filter { easy && last[it].reps < aim }.ifEmpty { listOf(short ?: work.first()) }
        }
        val goal = if (change == Step.LOAD) SetDone(if (easy && !small) weakest else worth, heavier) else SetDone(maxOf(top.reps, raised.maxOfOrNull { last[it].reps + 1 } ?: 0), top.kg)
        val sets = last.mapIndexed { i, s ->
            when {
                i !in raised -> SetDone(s.reps, s.kg)
                change == Step.LOAD -> goal
                else -> SetDone(s.reps + 1, s.kg)
            }
        }
        return Next(change, top, goal, rpe, work.map { last[it] }, sets)
    }

    /** Cible du jour, lisible : celle de la séance proposée et ce qui l'explique ; une ligne par séance type si elles diffèrent. */
    private fun target(tracks: List<StrengthHistory.Track>, step: Double?, today: LocalDate, mode: StrengthPlan.Mode, lastDone: LocalDate): String? {
        val texts = tracks.mapNotNull { t ->
            val day = StrengthBaseline.today(t.perfs, t.sets, step, today, mode, lastDone) ?: return@mapNotNull null
            val top = day.sets.maxWithOrNull(StrengthBaseline.LEVEL) ?: return@mapNotNull null
            val sets = "${setLabel(top.reps, top.kg)}, ${day.sets.size} série${if (day.sets.size > 1) "s" else ""}"
            t.title to when {
                day.note != null -> "$sets. ${day.note}"
                mode == StrengthPlan.Mode.LIGHT -> "$sets : allégé cette semaine"
                mode == StrengthPlan.Mode.MAINTAIN -> "$sets : affûtage"
                else -> target(StrengthBaseline.fit(day.from, day.usual), step, day.base).orEmpty()
            }
        }
        return if (texts.distinctBy { it.second }.size <= 1) texts.firstOrNull()?.second else texts.joinToString("\n") { (title, text) -> "« $title » : $text" }
    }

    /** Cible d'un jour normal, lisible : la meilleure série et ce qui change ([next]). */
    fun target(last: List<SetDone>, step: Double? = null, base: Int? = null): String? {
        val n = next(last, step, base) ?: return null
        val rpe = n.rpe?.let { " à RPE ${StrengthEntry.rpeText(it)}" }.orEmpty()
        val before = if (n.top.kg <= 0) "${n.top.reps}" else setLabel(n.top.reps, n.top.kg)
        return when (n.step) {
            Step.REDO -> "${setLabel(n.top.reps, n.top.kg)} à refaire plus facilement (RPE 10 la dernière fois)"
            Step.FILL -> "${setLabel(n.goal.reps, n.goal.kg)} à tenir sur plus de séries (dernière fois ${n.work.joinToString(", ") { "${it.reps}" }}$rpe)"
            Step.LOAD, Step.REP -> "${setLabel(n.goal.reps, n.goal.kg)} (dernière fois $before$rpe)"
        }
    }

    /** Records et cibles du jour d'après la base locale. */
    suspend fun load(db: CoachDatabase, settings: Settings, today: LocalDate): List<Exercise> {
        val sessions = db.strength().all()
        val known = StrengthBaseline.load(db, settings, today)
        return withContext(Dispatchers.Default) { compute(sessions, known) }
    }

    /** Exercices nommés de toutes les séances, du plus récemment travaillé au plus ancien. */
    fun compute(sessions: List<StrengthSessionEntity>, known: StrengthBaseline.Known = StrengthBaseline.Known()): List<Exercise> {
        data class Row(val date: LocalDate, val ex: ExerciseVolume)
        val rows = sessions.mapNotNull { s -> runCatching { LocalDate.parse(s.date) }.getOrNull()?.let { d -> d to s } }
            .flatMap { (d, s) -> StrengthParser.exercises(s).map { Row(d, it) } }
        val today = known.today ?: rows.maxOfOrNull { it.date } ?: return emptyList()
        val history = StrengthHistory(sessions, known, today)
        val mode = known.past.mode(today)
        return rows.groupBy { StrengthPlan.key(it.ex.name) }.map { (key, list) ->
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
            val tracks = history.tracks(key)
            val step = known.step(last.ex.name)
            Exercise(
                name = last.ex.name,
                groups = last.ex.muscles.ifEmpty { Muscles.groups(last.ex.name) },
                bestE1rm = bestE1rm,
                heaviest = heaviest,
                byReps = byReps,
                lastDate = last.date,
                lastSets = lastSets,
                sessions = sorted.map { it.date }.distinct().size,
                target = target(tracks, step, today, mode, last.date),
                tracks = tracks,
                step = step,
            )
        }.sortedWith(compareByDescending<Exercise> { it.lastDate }.thenBy { it.name })
    }
}
