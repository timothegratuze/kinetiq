package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Séances de muscu passées, lues une seule fois et de la même façon pour la séance proposée ([StrengthPlan]), « Mes
 * records », l'exercice ajouté en salle et le coach : la cible d'un exercice est la même partout.
 */
class StrengthHistory(sessions: List<StrengthSessionEntity>, known: StrengthBaseline.Known, private val today: LocalDate) {
    /** Séance d'un jour, et ce que l'app demandait ce jour-là. */
    class Done(val date: LocalDate, val exercises: List<ExerciseVolume>, val mode: StrengthPlan.Mode) {
        /** Un exercice en deux blocs (deux charges, deux lignes déclarées) n'en fait qu'un. */
        val byKey: Map<String, List<ExerciseVolume>> = exercises.groupBy { StrengthPlan.key(it.name) }
        private val perfs = byKey.mapValues { (_, same) -> StrengthBaseline.Perf(date, same.flatMap { StrengthRecords.series(it) }, mode) }
        /** Exercices qui font reconnaître la séance ([main]). */
        val main: Set<String> = main(exercises.map { it.name })
        val sets: Int = perfs.values.sumOf { it.sets.size }

        fun perf(key: String): StrengthBaseline.Perf? = perfs[key]
    }

    /** Séance type et ses séances passées, de la plus ancienne à la plus récente. */
    class Type(val program: StrengthProgram, val sessions: List<Done>) {
        private val own = sessions.toSet()
        private val sets = program.exercises.associate { StrengthPlan.key(it.name) to it.sets }

        operator fun contains(session: Done): Boolean = session in own

        /** Séries prévues de l'exercice ; null s'il n'est pas dans la séance type. */
        fun sets(key: String): Int? = sets[key]
    }

    /** Suite d'un exercice : ses fois passées et ses [sets] séries dans la séance type [title] ; null hors de toute séance type. */
    data class Track(val title: String?, val perfs: List<StrengthBaseline.Perf>, val sets: Int?)

    val done: List<Done> = sessions.mapNotNull { s ->
        val date = runCatching { LocalDate.parse(s.date) }.getOrNull()?.takeIf { !it.isAfter(today) } ?: return@mapNotNull null
        StrengthParser.exercises(s).filter { StrengthRecords.series(it).isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { Done(date, it, known.past.mode(date)) }
    }.sortedBy { it.date }

    /** Séances types enregistrées et en service, puis celles déduites des séances qui ne relèvent d'aucune. */
    val types: List<Type>

    init {
        val programs = known.programs.map { it to main(it) }
        val byDay = done.groupBy { it.date.toString() }
        // Suivie en salle : la séance de ce jour-là, même si ses exercices ne lui ressemblent plus (machines occupées, séance
        // type changée depuis). Plusieurs ce jour-là (gainage le matin) : la plus ressemblante. Deux séances types suivies le
        // même jour sont enregistrées en une seule séance : elle compte pour les deux.
        val followed = programs.associate { (p, main) ->
            p.id to p.days.mapNotNull { day ->
                val there = byDay[day].orEmpty()
                there.filter { overlap(it.main, main) > 0 }.maxByOrNull { overlap(it.main, main) } ?: there.singleOrNull()
            }
        }
        // Les autres (montre, saisie) relèvent de celle qui leur ressemble le plus ; d'une retirée seulement si aucune en
        // service ne leur ressemble, sinon la séance ne compterait nulle part. Le reste en fait de nouvelles.
        val others = (done - followed.values.flatten().toSet()).groupBy { d ->
            val alike = programs.filter { same(d, it.first, it.second) }
            alike.filter { !it.first.archived }.ifEmpty { alike }.maxByOrNull { overlap(d.main, it.second) }?.first?.id
        }
        val stored = known.programs.filter { !it.archived }.map { p -> Type(p, (followed.getValue(p.id) + others[p.id].orEmpty()).sortedBy { it.date }) }
        val free = groups(others[null].orEmpty().filter { !it.date.isBefore(today.minusDays(StrengthPlan.HISTORY_DAYS)) }).map(::derived)
        // Faite une seule fois il y a plus de 3 semaines : un essai, sauf si c'est tout ce qu'on connaît.
        val shown = (stored + free.filter { it.sessions.size > 1 || !asleep(it) }).ifEmpty { free.take(1) }
        // Même nom pour deux séances : la plus ancienne le garde, l'autre est numérotée, toujours de la même façon.
        val titles = stored.mapTo(mutableListOf()) { it.program.title }
        val named = (shown - stored.toSet()).sortedBy { it.sessions.first().date }.associateWith { t -> freeTitle(t.program.title, titles).also { titles += it } }
        types = shown.map { t -> named[t]?.let { Type(t.program.copy(title = it), t.sessions) } ?: t }
    }

    private val volumes: Map<String, ExerciseVolume> = done.flatMap { d -> d.byKey.entries }.associate { it.key to it.value.first() }

    /** Dernière fois où l'exercice a été fait, avec les muscles déclarés par l'athlète ; vide s'il ne l'a jamais été. */
    fun volume(exercise: String): ExerciseVolume = volumes[StrengthPlan.key(exercise)] ?: ExerciseVolume(exercise, 0, 0, 0.0)

    fun lastDone(key: String): LocalDate? = done.lastOrNull { it.perf(key) != null }?.date

    fun asleep(type: Type): Boolean =
        type.sessions.isNotEmpty() && ChronoUnit.DAYS.between(type.sessions.last().date, today) >= MuscleFreshness.NOVELTY_DAYS

    /** Séance type que l'athlète suit : enregistrée, ou déduite d'au moins deux séances, la dernière récente. */
    private fun followed(type: Type): Boolean = type.program.id != 0L || (type.sessions.size > 1 && !asleep(type))

    /**
     * Fois qui comptent pour l'exercice [key] de la séance type [type] (choix de l'app, validé par l'athlète le 23/12/2026) :
     * - prévu dans plusieurs séances types : les siennes, chacune a sa progression (force un jour, séries longues un autre) ;
     * - prévu dans celle-ci seulement : aussi ce qui est fait ailleurs, en séance libre, au même format et au moins aussi
     *   lourd ([StrengthBaseline.reference]) ;
     * - jamais fait dans cette séance type : toutes.
     */
    fun perfs(type: Type, key: String): List<StrengthBaseline.Perf> {
        val own = type.sessions.mapNotNull { it.perf(key) }
        if (own.isEmpty()) return done.mapNotNull { it.perf(key) }
        if (types.count { followed(it) && it.sets(key) != null } > 1) return own
        val model = (own.lastOrNull { it.mode == StrengthPlan.Mode.NORMAL } ?: own.last()).top
        return done.mapNotNull { d ->
            val p = d.perf(key)
            when {
                p == null || d in type -> p
                p.date.isBefore(own.first().date) || !comparable(p.top, model) -> null
                else -> p.copy(own = false)
            }
        }
    }

    /** Suites de l'exercice [key] : une par séance type suivie où il est prévu, sinon par séance faite une fois, sinon une seule. */
    fun tracks(key: String): List<Track> {
        val planned = types.filter { it.sets(key) != null }
        return planned.filter(::followed).ifEmpty { planned }.map { Track(it.program.title, perfs(it, key), it.sets(key)) }.filter { it.perfs.isNotEmpty() }
            .ifEmpty { listOfNotNull(done.mapNotNull { it.perf(key) }.takeIf { it.isNotEmpty() }?.let { Track(null, it, null) }) }
    }

    /** Séances du même genre ; [cut] : celles interrompues, contenues dans les autres. */
    private class Group(val alike: MutableList<Done>, val cut: MutableList<Done> = mutableListOf())

    /** Séance type déduite de séances qui se ressemblent : la dernière normale, sauf interrompue (moitié des séries ou moins). */
    private fun derived(group: Group): Type {
        val normal = StrengthPlan.Mode.NORMAL
        val model = group.alike.sortedBy { it.date }.reduce { kept, d -> if (d.mode == normal && (kept.mode != normal || d.sets * 2 > kept.sets)) d else kept }
        val exercises = model.byKey.map { (key, same) -> ProgramExercise(same.first().name, model.perf(key)!!.sets.size) }
        val sessions = (group.alike + group.cut).sortedBy { it.date }
        return Type(StrengthProgram(title = StrengthPlan.titleOf(model.exercises), exercises = exercises, days = sessions.mapTo(LinkedHashSet()) { it.date.toString() }), sessions)
    }

    /**
     * Séances qui se ressemblent ([half]) réunies. Faite une seule fois et contenue dans une autre ([within]), une séance
     * a été interrompue : elle n'en fait pas une de plus.
     */
    private fun groups(done: List<Done>): List<Group> {
        val out = mutableListOf<Group>()
        done.sortedByDescending { it.date }.forEach { d ->
            val same = out.firstOrNull { g -> half(g.alike.first().main, d.main) }
            if (same != null) same.alike += d else out += Group(mutableListOf(d))
        }
        // De la plus grande à la plus petite : ce qui l'absorbe ne peut plus l'être à son tour.
        out.filter { it.alike.size == 1 }.sortedByDescending { it.alike.first().main.size }.forEach { once ->
            val d = once.alike.first()
            val whole = out.filter { it !== once && within(d.main, it.alike.first().main) }.maxByOrNull { overlap(d.main, it.alike.first().main) }
            if (whole != null) { whole.cut += d; out -= once }
        }
        return out
    }

    companion object {
        /** Répétitions à un quart près : même format. Au-delà (5 et 8, 10 et 15), deux façons de travailler l'exercice. */
        private const val SAME_FORMAT = 1.25

        /** Même format, ou au moins aussi bien en charge et en répétitions. */
        private fun comparable(top: SetDone, model: SetDone): Boolean =
            (top.kg >= model.kg && top.reps >= model.reps) || maxOf(top.reps, model.reps) <= minOf(top.reps, model.reps) * SAME_FORMAT

        /**
         * Exercices, sans le gainage sauf s'il n'y a que lui : ajouté en fin de séance ou fait le matin, il ne change pas
         * la séance dont il s'agit.
         */
        private fun main(names: List<String>): Set<String> {
            val (core, others) = names.partition { Muscles.of(it) == MuscleGroup.CORE }
            return others.ifEmpty { core }.mapTo(LinkedHashSet()) { StrengthPlan.key(it) }
        }

        private fun main(program: StrengthProgram): Set<String> = main(program.exercises.map { it.name })

        /** Part d'exercices en commun entre deux séances. */
        private fun overlap(a: Set<String>, b: Set<String>): Double = a.count { it in b }.toDouble() / (a + b).size

        /** Assez pour y voir la même séance : la moitié des exercices en commun. */
        private fun half(a: Set<String>, b: Set<String>): Boolean = overlap(a, b) >= 0.5

        /** [a] faite aux deux tiers d'exercices de [b] : une partie de [b], une séance interrompue par exemple. */
        private fun within(a: Set<String>, b: Set<String>): Boolean = a.count { it in b } * 3 >= a.size * 2

        /**
         * La séance [d] ressemble à la séance type : la moitié des exercices en commun, ou les deux tiers de ce qui a été
         * fait (séance interrompue). L'inverse ne suffit pas : une petite séance type (« Tractions ») prendrait toutes
         * les séances qui la contiennent, et celles-ci ne seraient plus proposées. Avant la création de la séance type :
         * les deux tiers des exercices en commun, sinon une grande séance créée à la main ferait disparaître les
         * habitudes qu'elle réunit.
         */
        private fun same(d: Done, program: StrengthProgram, main: Set<String>): Boolean =
            if (d.date.toString() < program.since) d.main.count { it in main } * 3 >= (d.main + main).size * 2
            else half(d.main, main) || within(d.main, main)

        fun alike(a: StrengthProgram, b: StrengthProgram): Boolean = half(main(a), main(b))
    }
}
