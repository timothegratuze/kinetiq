package com.timot.coroscoach.agent

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.roundToInt

/** Exercice d'une séance en salle : [targets] à faire, [done] faites, [last] la dernière fois. */
@Serializable
data class GymExercise(
    val name: String,
    val targets: List<SetDone> = emptyList(),
    val done: List<SetDone> = emptyList(),
    val warmup: List<SetDone> = emptyList(),
    val last: List<SetDone> = emptyList(),
    /** Date ISO de la dernière fois ; null si l'exercice n'a jamais été fait. */
    val lastDate: String? = null,
    val restSeconds: Int = StrengthPlan.REST_ISOLATION,
    /** Meilleur 1RM estimé et charge la plus lourde avant la séance (0 : inconnus) : reconnaissent un record. */
    val bestE1rm: Double = 0.0,
    val heaviest: Double = 0.0,
    /** Ce qui change pour cet exercice aujourd'hui (reprise allégée, jambes à éviter avant une course) ; null sinon. */
    val note: String? = null,
    /** Séries voulues d'un exercice de séance type jamais fait : la charge reste à choisir. */
    val count: Int = 0,
    /** Arrêté là pour aujourd'hui, même sans toutes ses séries : il ne retient plus la fin de la séance. */
    val closed: Boolean = false,
    /** Exercice prévu dont celui-ci prend la place aujourd'hui (machine occupée). */
    val replaces: String? = null,
    /** Une séance plus légère a suivi celle du [lastDate], sans la remplacer ([StrengthBaseline]). */
    val later: Boolean = false,
    /** Pas de charge choisi par l'athlète ; null : règle de l'app. */
    val step: Double? = null,
    /** Répétitions de départ de l'exercice ([StrengthBaseline.Reference.base]). */
    val base: Int? = null,
    /** Séries d'un jour normal : plus que [planned] quand l'app en a retiré aujourd'hui (allègement, affûtage, reprise). */
    val usual: Int = 0,
) {
    /** Séries prévues aujourd'hui ; 0 pour un exercice nouveau ajouté en salle : l'athlète décide. */
    val planned: Int get() = maxOf(targets.size, count)

    /** Toutes les séries prévues sont faites ; jamais vrai si rien n'est prévu. */
    val complete: Boolean get() = planned > 0 && done.size >= planned

    /** Rien n'appelle à y revenir : terminé, arrêté là, ou commencé sans rien de prévu. */
    val settled: Boolean get() = closed || complete || (planned == 0 && done.isNotEmpty())

    /**
     * Séries de cet exercice un jour normal, à reprendre dans une séance type : celles faites, sauf si l'app en avait
     * retiré aujourd'hui ([usual]) et que l'athlète s'y est tenu.
     */
    val usualSets: Int get() = if (planned in 1 until usual && done.size == planned) usual else done.size

    /**
     * Série proposée ensuite : la cible de ce rang, sinon la dernière faite. Une charge changée sur place est gardée
     * pour les séries prévues à la même charge.
     */
    val next: SetDone? get() {
        val target = targets.getOrNull(done.size)
        val previous = done.lastOrNull() ?: return target
        val aimed = targets.getOrNull(done.size - 1)
        return when {
            target == null -> SetDone(previous.reps, previous.kg)
            aimed != null && aimed.kg == target.kg -> target.copy(kg = previous.kg)
            else -> target
        }
    }
}

/** Repos en cours, en heure du téléphone (ms). */
@Serializable
data class GymRest(val startedAt: Long, val endsAt: Long)

/**
 * Séance en cours à la salle : état complet, écrit à chaque série ([com.timot.coroscoach.data.GymStore]) pour survivre à
 * la fermeture de l'app. Fonctions pures : chaque action rend une nouvelle séance.
 */
@Serializable
data class GymSession(
    /** Jour où la séance a commencé (ISO) : une séance finie après minuit reste à ce jour. */
    val date: String,
    val startedAt: Long,
    val title: String,
    val exercises: List<GymExercise> = emptyList(),
    /** Exercice à l'écran. */
    val current: Int = 0,
    /** Exercice de la dernière série notée : son RPE et son annulation la concernent. */
    val lastExercise: Int? = null,
    val rest: GymRest? = null,
    /** État du jour au départ ([StrengthPlan.Day]) : un exercice ajouté en cours de route le suit aussi. */
    val mode: StrengthPlan.Mode = StrengthPlan.Mode.NORMAL,
    val legsOff: String? = null,
    /** Séries déjà déclarées ce jour-là, lues au premier enregistrement : relancé après une coupure, il écrit le même total. */
    val before: List<StrengthEntry.Row>? = null,
    /** Séance type suivie, telle qu'au départ ([StrengthProgram]) ; null pour une séance libre. */
    val program: StrengthProgram? = null,
    /** Séance pas encore enregistrée comme séance type : à garder si l'athlète le veut (bilan). */
    val keep: Boolean = false,
    /** Écarts à la séance type que l'athlète veut garder ([ProgramChange.key]). */
    val accepted: Set<String> = emptySet(),
    /** Dernier geste de l'athlète (ms), pour rappeler une séance oubliée. */
    val activeAt: Long = 0,
) {
    val exercise: GymExercise? get() = exercises.getOrNull(current)
    val lastSet: SetDone? get() = lastExercise?.let { exercises.getOrNull(it) }?.done?.lastOrNull()
    val setsDone: Int get() = exercises.sumOf { it.done.size }
    val setsPlanned: Int get() = exercises.sumOf { maxOf(it.planned, it.done.size) }

    /** « 3 séries sur 10 ». */
    val progress: String get() = "$setsDone série${if (setsDone > 1) "s" else ""} sur $setsPlanned"
    val tonnageKg: Double get() = exercises.sumOf { e -> e.done.sumOf { it.reps * it.kg } }
    val complete: Boolean get() = setsDone > 0 && exercises.all { it.complete || it.closed }

    private val touchedAt: Long get() = maxOf(startedAt, activeAt)

    /** Heure (ms) à laquelle une séance laissée là se rappelle à l'athlète. */
    val idleAt: Long get() = touchedAt + IDLE_MS

    /** Plus rien noté depuis [IDLE_MS] : séance sans doute finie, pas enregistrée. */
    fun idle(now: Long): Boolean = now >= idleAt

    /** Séance d'un autre jour, laissée là : elle s'enregistre à sa date ou se supprime, elle ne se continue plus. */
    fun stale(today: LocalDate, now: Long): Boolean = date != today.toString() && idle(now)

    private fun edit(index: Int, change: (GymExercise) -> GymExercise): GymSession =
        copy(exercises = exercises.mapIndexed { i, e -> if (i == index) change(e) else e })

    /** Prochain exercice à finir après [from], en reprenant au début ; null si tout est fait. */
    private fun unfinished(from: Int): Int? = (exercises.indices.drop(from + 1) + exercises.indices.take(from + 1)).firstOrNull { !exercises[it].settled }

    /**
     * Série faite sur l'exercice affiché. Le repos démarre s'il reste une série à faire, et l'exercice suivant s'affiche
     * quand celui-ci est terminé.
     */
    fun log(reps: Int, kg: Double, now: Long): GymSession {
        val exercise = exercise ?: return this
        val logged = edit(current) { it.copy(done = it.done + SetDone(reps, kg), closed = false) }.copy(lastExercise = current)
        if (logged.complete) return logged.copy(rest = null)
        // Série en plus sur un exercice déjà terminé : l'écran y reste.
        val justFinished = logged.exercises[current].let { it.complete && it.done.size == it.planned }
        val following = if (justFinished) logged.unfinished(current) ?: current else current
        return logged.copy(current = following, rest = GymRest(now, now + exercise.restSeconds * 1000L))
    }

    /**
     * Série annoncée par la notification de fin de repos : la [rank]-ième (0 : première) de [name], même si un autre
     * exercice est affiché depuis. Déjà notée, ou exercice retiré : rien, un double appui ne la compte pas deux fois.
     */
    fun logAnnounced(name: String?, rank: Int, now: Long): GymSession {
        val index = exercises.indexOfFirst { it.name == name && it.done.size == rank }
        val next = exercises.getOrNull(index)?.next ?: return this
        return select(index).log(next.reps, next.kg, now)
    }

    /** RPE de la dernière série notée ; null l'efface. */
    fun rate(rpe: Double?): GymSession {
        val index = lastExercise ?: return this
        return edit(index) { e -> if (e.done.isEmpty()) e else e.copy(done = e.done.dropLast(1) + e.done.last().copy(rpe = rpe)) }
    }

    /** RPE de la série la plus dure de l'exercice [index], noté au bilan : porté par sa dernière série de travail. */
    fun rateWork(index: Int, rpe: Double?): GymSession = edit(index) { e ->
        val hardest = StrengthRecords.work(e.done).lastOrNull()
        e.copy(done = e.done.mapIndexed { i, s -> if (i == hardest) s.copy(rpe = rpe) else s })
    }

    /**
     * Exercices chargés dont le RPE manque pour décider de la prochaine charge. Il n'y sert ni un jour allégé, ni pour un
     * exercice coupé avant la moitié de ses séries ([StrengthBaseline.reference]) : pas de question alors.
     */
    fun unrated(): List<Int> = if (mode != StrengthPlan.Mode.NORMAL) emptyList() else exercises.indices.filter { i ->
        exercises[i].let { e -> e.done.size * 2 >= e.planned && e.done.any { it.kg > 0 } && StrengthRecords.workRpe(e.done) == null }
    }

    /** Dernière série notée retirée : son exercice revient à l'écran, le repos s'arrête. */
    fun undo(): GymSession {
        val index = lastExercise ?: return this
        val back = edit(index) { it.copy(done = it.done.dropLast(1)) }
        return back.copy(current = index, rest = null, lastExercise = index.takeIf { back.exercises[it].done.isNotEmpty() })
    }

    fun select(index: Int): GymSession = if (index in exercises.indices) copy(current = index) else this

    fun skipRest(): GymSession = copy(rest = null)

    /**
     * Repos en cours changé de [seconds] ; la durée de l'exercice suit, pour ses séries suivantes. Au moins
     * [MIN_REST] secondes au total.
     */
    fun adjustRest(seconds: Int): GymSession {
        val running = rest ?: return this
        val total = ((running.endsAt - running.startedAt) / 1000).toInt()
        val wanted = (total + seconds).coerceIn(MIN_REST, MAX_REST)
        val changed = copy(rest = running.copy(endsAt = running.startedAt + wanted * 1000L))
        return lastExercise?.let { i -> changed.edit(i) { it.copy(restSeconds = wanted) } } ?: changed
    }

    /**
     * Exercice ajouté en fin de séance et affiché ; déjà présent : seulement affiché. Connu ([records]), il reprend la
     * suite de sa dernière fois, adaptée au jour comme les autres ; sinon, une série à régler soi-même.
     */
    fun add(name: String, records: List<StrengthRecords.Exercise>): GymSession {
        val present = indexOf(name)
        return if (present >= 0) select(present) else copy(exercises = exercises + added(name, records), current = exercises.size)
    }

    private fun indexOf(name: String): Int = exercises.indexOfFirst { StrengthPlan.key(it.name) == StrengthPlan.key(name) }

    /**
     * [name] prend aujourd'hui la place de l'exercice [index] (machine occupée). Des séries déjà faites restent : le
     * remplaçant vient juste après. Déjà dans la séance : il s'affiche, et l'exercice [index] s'arrête là.
     */
    fun replace(index: Int, name: String, records: List<StrengthRecords.Exercise>): GymSession {
        val old = exercises.getOrNull(index) ?: return this
        val present = indexOf(name)
        if (present == index) return this
        if (present >= 0) return close(index).select(present)
        val new = added(name, records).let { it.copy(replaces = old.replaces ?: old.name, count = if (it.targets.isEmpty()) old.planned else 0) }
        if (old.done.isEmpty()) return copy(exercises = exercises.mapIndexed { i, e -> if (i == index) new else e }, current = index)
        return copy(
            exercises = exercises.take(index) + old.copy(closed = true) + new + exercises.drop(index + 1),
            current = index + 1,
            lastExercise = lastExercise?.let { if (it > index) it + 1 else it },
        )
    }

    /** Exercice [index] arrêté là pour aujourd'hui, fait en partie ou pas du tout ; une série notée ensuite le rouvre. */
    fun close(index: Int): GymSession {
        if (index !in exercises.indices) return this
        val closed = edit(index) { it.copy(closed = true) }
        return closed.copy(current = if (index == current) closed.unfinished(index) ?: index else current, rest = rest.takeUnless { closed.complete })
    }

    /** Pas de charge de l'exercice [index] ; tant qu'aucune série n'est faite, celles prévues passent sur ce pas. */
    fun step(index: Int, kg: Double?): GymSession = edit(index) { e ->
        val from = StrengthBaseline.fit(e.last, e.targets.size)
        val targets = when {
            e.done.isNotEmpty() || e.last.isEmpty() -> e.targets
            StrengthRecords.next(from, e.step, e.base)?.sets == e.targets -> StrengthRecords.next(from, kg, e.base)?.sets.orEmpty()
            else -> e.targets.map { s -> if (s.kg > 0) s.copy(kg = StrengthBaseline.near(s.kg, e.last.maxOf { it.kg }, kg)) else s }
        }
        e.copy(step = kg, targets = targets, warmup = if (e.warmup.isEmpty()) e.warmup else StrengthPlan.warmup(e.name, targets, kg))
    }

    private fun added(name: String, records: List<StrengthRecords.Exercise>): GymExercise {
        val legs = legsOff?.takeIf { StrengthPlan.legs(name) }?.let { "Jambes à éviter : $it." }
        val past = records.firstOrNull { StrengthPlan.key(it.name) == StrengthPlan.key(name) }
            ?: return GymExercise(name.trim(), restSeconds = StrengthPlan.restSeconds(name, listOf(SetDone(0, 0.0))), note = legs)
        val today = runCatching { LocalDate.parse(date) }.getOrDefault(past.lastDate)
        val day = past.day(today, mode)
        return GymExercise(
            name = past.name,
            targets = day?.sets.orEmpty(),
            warmup = day?.let { StrengthPlan.warmup(past.name, it.sets, past.step) }.orEmpty(),
            last = day?.from.orEmpty(),
            lastDate = day?.date?.toString(),
            restSeconds = StrengthPlan.restSeconds(past.name, day?.sets.orEmpty()),
            bestE1rm = past.bestE1rm?.e1rm ?: 0.0,
            heaviest = past.heaviest?.kg ?: 0.0,
            note = legs ?: day?.note,
            later = day?.later ?: false,
            step = past.step,
            base = day?.base,
            usual = day?.usual ?: 0,
        )
    }

    /** Exercice sans série faite retiré ; une série faite n'est jamais perdue ainsi. */
    fun remove(index: Int): GymSession {
        val target = exercises.getOrNull(index) ?: return this
        if (target.done.isNotEmpty()) return this
        val left = exercises.filterIndexed { i, _ -> i != index }
        fun shift(i: Int) = if (i > index) i - 1 else i
        return copy(
            exercises = left,
            current = shift(current).coerceIn(0, (left.size - 1).coerceAtLeast(0)),
            lastExercise = lastExercise?.let(::shift),
            rest = rest.takeUnless { left.isNotEmpty() && left.all { it.complete || it.closed } },
        )
    }

    /** Ce qui diffère de la séance type suivie ; rien n'est gardé sans l'accord de l'athlète ([accepted]). */
    fun changes(): List<ProgramChange> {
        val base = program ?: return emptyList()
        val worked = exercises.filter { it.done.isNotEmpty() }
        fun done(name: String?) = name != null && worked.any { StrengthPlan.key(it.name) == StrengthPlan.key(name) }
        val swapped = mutableSetOf<String>()
        val made = worked.mapNotNull { e ->
            val known = base.exercise(e.name)
            val instead = e.replaces?.let(base::exercise)?.takeIf { known == null && !done(it.name) }
            when {
                instead != null -> ProgramChange(ProgramChange.Kind.REPLACE, e.name, instead.sets, instead = instead.name).also { swapped += StrengthPlan.key(instead.name) }
                known == null -> ProgramChange(ProgramChange.Kind.ADD, e.name, e.usualSets)
                // Moins de séries un jour où l'app en avait retiré : ce n'est pas un choix.
                e.usualSets > known.sets || (e.usualSets < known.sets && e.planned >= known.sets) -> ProgramChange(ProgramChange.Kind.SETS, known.name, e.usualSets, before = known.sets)
                else -> null
            }
        }
        // Jambes retirées avant une course : l'app l'a voulu, pas l'athlète.
        val skipped = base.exercises.filter { !done(it.name) && StrengthPlan.key(it.name) !in swapped && !(legsOff != null && StrengthPlan.legs(it.name)) }
        return made + skipped.map { ProgramChange(ProgramChange.Kind.REMOVE, it.name, 0, before = it.sets) }
    }

    /** Écart [key] gardé dans la séance type, ou non. */
    fun accept(key: String, on: Boolean): GymSession = copy(accepted = if (on) accepted + key else accepted - key)

    /** Séance type à écrire une fois la séance enregistrée, ce jour compris : celle suivie avec les écarts cochés, ou une nouvelle ; null s'il n'y en a pas. */
    fun programToKeep(): StrengthProgram? {
        val kept = when {
            program != null && (program.id != 0L || keep) -> program.with(changes().filter { it.key in accepted })
            program != null || !keep -> null
            else -> exercises.filter { it.done.isNotEmpty() }.map { ProgramExercise(it.name.trim(), it.usualSets) }.takeIf { it.isNotEmpty() }
                ?.let { list -> StrengthProgram(title = StrengthPlan.title(list.map { it.name }), exercises = list) }
        }
        return kept?.let { it.copy(days = it.days + date) }
    }

    /** Séries faites, dans l'ordre des exercices, prêtes à enregistrer ([StrengthEntry.saveSession]). */
    fun rows(): List<StrengthEntry.Row> = exercises.flatMap { e -> e.done.map { StrengthEntry.Row(e.name.trim(), it.reps, it.kg, it.rpe) } }

    /** Durée de la séance ; laissée là, elle s'arrête au dernier geste. */
    fun minutes(now: Long): Int = (((if (idle(now)) touchedAt else now) - startedAt).coerceAtLeast(0) / 60_000.0).roundToInt()

    /** Records battus pendant la séance, un par exercice au plus. */
    fun records(): List<String> = exercises.mapNotNull { e -> record(e, e.done) }

    /** Record battu par la dernière série notée, face aux séances d'avant et aux séries précédentes. */
    fun freshRecord(): String? {
        val e = lastExercise?.let { exercises.getOrNull(it) } ?: return null
        val before = e.done.dropLast(1)
        val now = e.done.lastOrNull() ?: return null
        val best = maxOf(e.bestE1rm, before.maxOfOrNull { StrengthParser.e1rm(it.kg, it.reps) } ?: 0.0)
        val heaviest = maxOf(e.heaviest, before.maxOfOrNull { it.kg } ?: 0.0)
        return record(e.copy(bestE1rm = best.takeIf { e.bestE1rm > 0 } ?: 0.0, heaviest = heaviest.takeIf { e.heaviest > 0 } ?: 0.0), listOf(now))
    }

    companion object {
        const val MIN_REST = 15
        const val MAX_REST = 600

        /** Sans aucun geste depuis 40 min, bien plus que le plus long repos, la séance est sans doute finie. */
        const val IDLE_MS = 40 * 60_000L

        /** Écart minimal pour parler de record : sous 100 g, un arrondi du calcul. */
        private const val MARGIN = 0.1

        private fun record(e: GymExercise, sets: List<SetDone>): String? {
            val best = sets.maxByOrNull { StrengthParser.e1rm(it.kg, it.reps) } ?: return null
            val e1rm = StrengthParser.e1rm(best.kg, best.reps)
            if (e.bestE1rm > 0 && e1rm > e.bestE1rm + MARGIN) {
                return "${e.name.trim()} : 1RM estimé ${e1rm.fr(1).removeSuffix(",0")} kg (${StrengthRecords.setLabel(best.reps, best.kg)}), contre ${e.bestE1rm.fr(1).removeSuffix(",0")} kg"
            }
            val heavy = sets.maxBy { it.kg }
            if (e.heaviest > 0 && heavy.kg > e.heaviest + MARGIN) {
                return "${e.name.trim()} : ${StrengthRecords.setLabel(heavy.reps, heavy.kg)}, ta charge la plus lourde"
            }
            return null
        }

        /** Séance de [proposal] commencée à [now]. [records] : perfs connues ([StrengthRecords.compute]). */
        fun start(proposal: StrengthPlan.Proposal, records: List<StrengthRecords.Exercise>, today: LocalDate, now: Long): GymSession {
            val known = records.associateBy { StrengthPlan.key(it.name) }
            return GymSession(
                date = today.toString(),
                startedAt = now,
                title = proposal.title,
                exercises = proposal.items.map { item ->
                    val past = known[StrengthPlan.key(item.name)]
                    GymExercise(
                        name = item.name,
                        targets = item.sets,
                        count = if (item.sets.isEmpty()) item.count else 0,
                        warmup = item.warmup,
                        last = item.last,
                        lastDate = item.lastDate?.toString(),
                        later = item.later,
                        step = item.step,
                        base = item.base,
                        usual = item.usual,
                        restSeconds = item.restSeconds,
                        bestE1rm = past?.bestE1rm?.e1rm ?: 0.0,
                        heaviest = past?.heaviest?.kg ?: 0.0,
                        note = item.note,
                    )
                },
                program = proposal.program,
                // Séance déduite de l'historique : gardée comme séance type, sauf si l'athlète n'en veut pas.
                keep = proposal.program.id == 0L,
            )
        }

        /** Séance vide, remplie au fil des exercices ajoutés. [keep] : la garder comme séance type, à confirmer au bilan. */
        fun free(today: LocalDate, now: Long, keep: Boolean = false) = GymSession(date = today.toString(), startedAt = now, title = "Séance libre", keep = keep)
    }
}
