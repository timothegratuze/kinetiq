package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.floor
import kotlin.math.round

/**
 * Séance de muscu du jour, calculée par l'app sans IA ni réseau : une séance type de l'athlète ([StrengthProgram], sinon
 * déduite de ses séances passées), la progression de « Mes records » depuis sa dernière séance normale
 * ([StrengthBaseline]), et ce que la semaine impose (récup, affûtage, course proche, jambes encore chargées, séance
 * clé). Aucun exercice n'est inventé : sans séance détaillée ni séance type, rien n'est proposé. L'athlète change ce
 * qu'il veut en salle.
 *
 * Sources (résumés lus) et choix de l'app ; allègement, affûtage et repos validés par l'athlète le 23/12/2026 :
 * - semaine de récup et récupération après course : consigne de [RecoveryWeek.STRENGTH] ;
 * - affûtage : charges gardées, séries réduites de moitié. La force se maintient avec une séance par semaine et une série
 *   par exercice tant que la charge reste la même (Spiering 2021, JSCR, revue narrative, population générale ; les
 *   auteurs n'ont pas assez de données pour les athlètes) ; une séance par semaine a suffi 12 semaines chez des
 *   footballeurs professionnels (Rønnestad 2011, JSCR, 14 joueurs). La moitié des séries est un choix de l'app ;
 * - course proche : jambes retirées aux mêmes délais que le correcteur du plan ([PlanRules.STRENGTH_TAPER_DAYS_A]) ;
 * - exercice repris après [MuscleFreshness.NOVELTY_DAYS] jours : allégé comme en semaine de récup (choix de l'app) ;
 * - repos : [restSeconds] ; échauffement : [warmup].
 */
object StrengthPlan {
    /** Séances des derniers [HISTORY_DAYS] jours d'où se déduit une séance type pas encore enregistrée. */
    const val HISTORY_DAYS = 84L

    /**
     * Repos entre deux séries, en secondes : durées courtes choisies par l'athlète, pour des séances plus rapides. Les
     * repères sont plus longs sur les séries lourdes : 3 à 5 min de 1 à 6 répétitions, 1 à 2 min de 6 à 12 (ACSM 2009) ;
     * 3 min ont fait plus progresser la force que 1 min chez 21 pratiquants (Schoenfeld 2016, JSCR). La position de
     * l'ACSM de 2026 ne retrouve pas d'effet constant. Valeurs de départ, réglables en salle.
     */
    const val REST_HEAVY = 120
    const val REST_COMPOUND = 90
    const val REST_ISOLATION = 60
    const val HEAVY_REPS = 6

    /** Sous cette charge de travail, pas de série d'échauffement proposée (choix de l'app). */
    private const val WARMUP_MIN_KG = 40.0
    private const val WARMUP_REPS = 6

    /** Barre olympique vide. */
    const val BAR_KG = 20.0

    private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    /**
     * Exercice à faire : [sets] du jour, d'après la séance du [lastDate] ([last]). Jamais fait : pas de charge inventée,
     * seulement le nombre de séries voulu ([count]).
     */
    data class Item(
        val name: String,
        val sets: List<SetDone>,
        val last: List<SetDone>,
        val lastDate: LocalDate?,
        val warmup: List<SetDone>,
        val restSeconds: Int,
        /** Ce qui change pour cet exercice seul (reprise après une pause, séries à compléter) ; null sinon. */
        val note: String? = null,
        val count: Int = sets.size,
        /** Une séance plus légère a suivi celle du [lastDate], sans la remplacer. */
        val later: Boolean = false,
        /** Pas de charge choisi par l'athlète ; null : règle de l'app. */
        val step: Double? = null,
        /** Répétitions de départ de l'exercice ([StrengthBaseline.Reference.base]). */
        val base: Int? = null,
        /** Séries d'un jour normal, quand l'app en a retiré aujourd'hui. */
        val usual: Int = count,
    )

    /**
     * Séance type adaptée au jour. [lastDate] : sa dernière fois (null : jamais faite) ; [notes] : ce qui la change
     * aujourd'hui ; [program] : la séance type entière, exercices retirés du jour compris.
     */
    data class Proposal(
        val title: String,
        val lastDate: LocalDate?,
        val items: List<Item>,
        val notes: List<String>,
        val program: StrengthProgram = StrengthProgram(title = title, exercises = items.map { ProgramExercise(it.name, it.count) }),
    ) {
        val sets: Int get() = items.sumOf { it.count }
    }

    /** [proposals] : la première est celle que l'app propose. [notes] : ce qui vaut pour toute séance de muscu ce jour-là. */
    data class Day(
        val proposals: List<Proposal>,
        val notes: List<String>,
        val doneThisWeek: Int,
        val target: Int,
        /** Ce que la semaine ou l'état du jour change aux séries, exercice ajouté en salle compris. */
        val mode: Mode = Mode.NORMAL,
        /** Course trop proche pour charger les jambes (« course A « Semi » dans 3 jours ») ; null sinon. */
        val legsOff: String? = null,
    )

    /** Séries du jour : la suite de la dernière fois, moitié moins de séries, ou charges allégées en plus. */
    @Serializable
    enum class Mode { NORMAL, MAINTAIN, LIGHT }

    /** Ce que l'app sait du jour, hors historique de muscu. */
    data class Context(
        val today: LocalDate,
        val week: FrameWeekEntity? = null,
        val races: List<RaceEntity> = emptyList(),
        val freshness: List<MuscleFreshness.ZoneState> = emptyList(),
        val guidance: AthleteStatus.Guidance? = null,
        /** Séances prévues dans COROS aujourd'hui et demain, par leur nom. */
        val todayWorkouts: List<String> = emptyList(),
        val tomorrowWorkouts: List<String> = emptyList(),
        val preference: StrengthTarget.Preference = StrengthTarget.Preference(),
        /** Séances types, jours passés allégés et pas de charge. */
        val known: StrengthBaseline.Known = StrengthBaseline.Known(),
    )

    fun key(exercise: String): String = plainText(exercise.trim())

    private fun zones(ex: ExerciseVolume): Set<MuscleFreshness.Zone> =
        ex.muscles.ifEmpty { Muscles.groups(ex.name) }.flatMapTo(LinkedHashSet()) { MuscleFreshness.zonesOf(it) }

    /** Exercice de jambes, d'après son nom. */
    fun legs(name: String): Boolean = Muscles.groups(name).any { g -> MuscleFreshness.zonesOf(g).any { it.legs } }

    /** Ce que la semaine ou l'état du jour demande ; un jour passé se lit de la même façon ([StrengthBaseline.Past]). */
    fun mode(week: FrameWeekEntity?, guidance: AthleteStatus.Guidance?): Mode = when {
        lightReason(week, guidance) != null -> Mode.LIGHT
        week?.phase == RaceModels.Phase.TAPER.name -> Mode.MAINTAIN
        else -> Mode.NORMAL
    }

    private fun lightReason(week: FrameWeekEntity?, guidance: AthleteStatus.Guidance?): String? = when {
        guidance?.kind == AthleteStatus.Kind.RETURN -> "Reprise"
        guidance?.noIntensity == true -> "Si tu t'entraînes quand même"
        week?.deload == true -> "Semaine de récup"
        week?.phase == RaceModels.Phase.RECOVERY.name -> "Récupération après la course"
        else -> null
    }

    /** Nom d'une séance type d'après ses exercices. */
    fun title(names: List<String>): String = titleOf(names.map { ExerciseVolume(it, 0, 0, 0.0) })

    /** Un seul exercice : le sien, sinon une séance de tractions prendrait le nom de la séance « Haut du corps » habituelle. */
    internal fun titleOf(exercises: List<ExerciseVolume>): String {
        exercises.distinctBy { key(it.name) }.singleOrNull()?.let { return it.name.trim() }
        if (exercises.isNotEmpty() && exercises.all { Muscles.of(it.name) == MuscleGroup.CORE }) return "Gainage"
        val placed = exercises.map { zones(it) }.filter { it.isNotEmpty() }
        val legs = placed.count { z -> z.any { it.legs } }
        return when {
            placed.isEmpty() -> "Muscu"
            legs == 0 -> "Haut du corps"
            legs == placed.size -> "Jambes"
            else -> "Corps entier"
        }
    }

    /** Charge arrondie à ce qui se règle en salle : 2,5 kg à partir de 20 kg, 1 kg en dessous. */
    fun rounded(kg: Double): Double = if (kg >= BAR_KG) round(kg / 2.5) * 2.5 else round(kg)

    /** Repos de départ : long sur un mouvement lourd à plusieurs articulations, court sur l'isolation et le poids du corps léger. */
    fun restSeconds(exercise: String, sets: List<SetDone>): Int {
        val top = sets.maxByOrNull { it.kg }
        return when {
            top == null || !Muscles.compound(exercise) -> REST_ISOLATION
            top.kg > 0 && top.reps <= HEAVY_REPS -> REST_HEAVY
            else -> REST_COMPOUND
        }
    }

    /**
     * Montée en charge avant la première série : 6 répétitions à 40 % puis à 80 % de la charge de travail, protocole le
     * plus favorable au développé couché ; au squat, 80 % seuls ont fait mieux, chez 40 pratiquants (Ribeiro 2020,
     * IJERPH, résumé). La garder au squat et l'étendre aux autres mouvements chargés est un choix de l'app. Rien si la
     * séance contient déjà sa montée. [step] : pas de charge de l'exercice.
     */
    fun warmup(exercise: String, sets: List<SetDone>, step: Double? = null): List<SetDone> {
        val first = sets.firstOrNull()?.kg ?: return emptyList()
        val top = sets.maxOf { it.kg }
        if (top < WARMUP_MIN_KG || first < top * 0.9 || !Muscles.compound(exercise)) return emptyList()
        val floor = if (Muscles.barbell(exercise)) BAR_KG else 0.0
        return listOf(0.4, 0.8).map { maxOf(floor, StrengthBaseline.near(top * it, top, step)) }.filter { it > 0 }.distinct().map { SetDone(WARMUP_REPS, it) }
    }

    /** Disques de chaque côté d'une barre de [BAR_KG], du plus lourd au plus léger ; null si la charge ne se fait pas ainsi. */
    fun plates(kg: Double): List<Double>? {
        var side = (kg - BAR_KG) / 2
        if (side < 0) return null
        val out = mutableListOf<Double>()
        PLATES.forEach { p ->
            val n = floor(side / p + 1e-9).toInt()
            repeat(n) { out += p }
            side -= n * p
        }
        return out.takeIf { side < 1e-6 }
    }

    private val PLATES = listOf(20.0, 15.0, 10.0, 5.0, 2.5, 1.25)

    private fun keyRun(titles: List<String>): String? =
        titles.firstOrNull { !PlanRules.strengthTitle(it) && KeySession.matches(it, null, runOrBike = true) }

    fun compute(sessions: List<StrengthSessionEntity>, ctx: Context): Day {
        val today = ctx.today
        val known = ctx.known
        val history = StrengthHistory(sessions, known, today)
        val week = ctx.week
        val light = lightReason(week, ctx.guidance)
        val mode = mode(week, ctx.guidance)
        val race = ctx.races.filter { !it.dismissed }.mapNotNull { r ->
            val date = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: return@mapNotNull null
            val limit = when (r.priority) {
                "A" -> PlanRules.STRENGTH_TAPER_DAYS_A
                "B" -> PlanRules.STRENGTH_TAPER_DAYS_B
                else -> return@mapNotNull null
            }
            r to ChronoUnit.DAYS.between(today, date).takeIf { it in 0..limit }
        }.firstOrNull { it.second != null }
        val loaded = ctx.freshness.filter { it.loaded(today) }
        val tomorrow = keyRun(ctx.tomorrowWorkouts)

        val regular = history.types.any { it.program.id != 0L || it.sessions.size > 1 }
        data class Ranked(val proposal: Proposal, val conflicts: Int, val asleep: Boolean, val once: Boolean)
        val ranked = history.types.mapNotNull { type ->
            // Muscles déclarés par l'athlète pour cet exercice, sinon déduits de son nom.
            fun legs(e: ProgramExercise) = zones(history.volume(e.name)).any { it.legs }
            val removed = if (race == null) emptyList() else type.program.exercises.filter(::legs)
            val kept = type.program.exercises - removed.toSet()
            if (kept.isEmpty()) return@mapNotNull null
            val items = kept.map { e ->
                val key = key(e.name)
                val step = known.step(e.name)
                val day = StrengthBaseline.today(history.perfs(type, key), e.sets, step, today, mode, lastDone = history.lastDone(key))
                    ?: return@map Item(e.name, emptyList(), emptyList(), null, emptyList(), restSeconds(e.name, emptyList()), count = if (mode == Mode.NORMAL) e.sets else (e.sets + 1) / 2, step = step, usual = e.sets)
                Item(e.name, day.sets, day.from, day.date, emptyList(), restSeconds(e.name, day.sets), day.note, later = day.later, step = step, base = day.base, usual = day.usual)
            }
            val tired = kept.flatMap { zones(history.volume(it.name)) }.toSet().let { mine -> loaded.filter { it.zone in mine } }
            val keyNext = tomorrow?.takeIf { kept.any(::legs) }
            val notes = buildList {
                if (removed.isNotEmpty()) add("Jambes retirées (${removed.joinToString(", ") { it.name.trim() }}) : ${whenRace(race!!.first, race.second!!)}.")
                tired.forEach { z -> add("${z.zone.label} : chargé jusqu'au ${z.freeFrom!!.minusDays(1).format(SHORT)} inclus (${z.reason}).") }
                keyNext?.let { add("Séance clé demain (« ${it.trim()} ») : après des jambes lourdes, sa qualité risque de baisser pendant 24 à 48 h.") }
            }
            // Séance déduite amputée de ses jambes : nommée d'après ce qu'il en reste. Une séance type enregistrée garde son nom.
            val title = if (type.program.id != 0L || removed.isEmpty()) type.program.title else titleOf(kept.map { history.volume(it.name) })
            Ranked(
                Proposal(title, type.sessions.lastOrNull()?.date, withWarmups(items), notes, type.program),
                conflicts = tired.size + (if (keyNext != null) 1 else 0), asleep = history.asleep(type), once = regular && type.program.id == 0L && type.sessions.size == 1,
            )
        }.sortedWith(compareBy<Ranked> { it.conflicts > 0 }.thenBy { it.asleep }.thenBy { it.once }.thenBy { it.proposal.lastDate ?: LocalDate.MIN })

        val monday = PlanRules.monday(today).toString()
        val doneThisWeek = sessions.count { it.date >= monday && it.date <= today.toString() }
        val notes = buildList {
            ctx.guidance?.takeIf { it.kind != AthleteStatus.Kind.TRAVEL }?.let { g -> add("${g.title} : ${g.advice.firstOrNull().orEmpty()}".trimEnd(' ', ':')) }
            light?.let { add("$it : ${RecoveryWeek.STRENGTH}.") }
            if (mode == Mode.MAINTAIN) add("Affûtage : mêmes charges, moitié moins de séries.")
            if (ranked.isEmpty() && race != null && history.done.isNotEmpty()) add("${whenRace(race.first, race.second!!).replaceFirstChar(Char::uppercase)} : pas de muscu jambes d'ici là.")
            keyRun(ctx.todayWorkouts)?.let { add("Séance clé aujourd'hui (« ${it.trim()} ») : cours d'abord, la muscu au moins 3 h après (6 h si possible).") }
            if (sessions.any { it.date == today.toString() }) add("Une séance de muscu est déjà enregistrée aujourd'hui.")
        }
        val legsOff = race?.let { whenRace(it.first, it.second!!) }
        val titles = ranked.map { it.proposal }.filter { it.program.id != 0L }.mapTo(mutableListOf()) { it.title }
        val proposals = ranked.map { it.proposal }.map { p -> if (p.program.id != 0L) p else p.copy(title = freeTitle(p.title, titles).also { titles += it }) }
        return Day(proposals, notes, doneThisWeek, StrengthTarget.forWeek(ctx.preference, week), mode, legsOff)
    }

    /** Une montée en charge par région (jambes, haut du corps) : sur le premier mouvement lourd seulement. */
    private fun withWarmups(items: List<Item>): List<Item> {
        val warm = mutableSetOf<Boolean>()
        return items.map { item ->
            val region = legs(item.name)
            val ramp = warmup(item.name, item.sets, item.step)
            // La séance contient déjà sa montée ([warmup] vide) : la région est quand même échauffée.
            if (item.sets.maxOfOrNull { it.kg }.let { it != null && it >= WARMUP_MIN_KG } && Muscles.compound(item.name) && warm.add(region)) item.copy(warmup = ramp) else item
        }
    }

    private fun whenRace(race: RaceEntity, days: Long): String =
        "course ${race.priority} « ${race.name} » " + when (days) {
            0L -> "aujourd'hui"
            1L -> "demain"
            else -> "dans $days jours"
        }

    /** Séance du jour d'après la base locale ; [todayWorkouts] et [tomorrowWorkouts] : calendrier COROS déjà lu. */
    suspend fun load(
        db: CoachDatabase,
        settings: Settings,
        today: LocalDate,
        todayWorkouts: List<String> = emptyList(),
        tomorrowWorkouts: List<String> = emptyList(),
    ): Day {
        val monday = PlanRules.monday(today).toString()
        val wellbeing = runCatchingCancellable { Wellbeing.load(db, today, withHabits = false) }.getOrNull()
        val sessions = db.strength().all()
        val context = Context(
            today = today,
            known = StrengthBaseline.load(db, settings, today),
            week = db.frames().active()?.let { f -> db.frames().weeks(f.id).firstOrNull { it.weekStart == monday } },
            races = db.races().between(today.toString(), today.plusDays(PlanRules.STRENGTH_TAPER_DAYS_A).toString()),
            freshness = wellbeing?.freshness.orEmpty(),
            guidance = wellbeing?.guidance,
            todayWorkouts = todayWorkouts,
            tomorrowWorkouts = tomorrowWorkouts,
            preference = StrengthTarget.preference(settings.strengthPriority, settings.strengthSessions),
        )
        // Des années de séances à relire : pas sur le fil de l'écran.
        return withContext(Dispatchers.Default) { compute(sessions, context) }
    }
}
