package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.floor

/**
 * D'où repart un exercice : sa dernière séance normale. Une séance allégée (récup, affûtage, reprise, maladie) ou
 * interrompue ne la remplace pas ; sinon chaque semaine de récup ferait repartir la suivante de plus bas, avec moitié
 * moins de séries. Choix de l'app, validés par l'athlète le 23/12/2026 :
 * - jour normal, au moins la moitié des séries prévues : la séance devient la référence ; s'il manquait des séries, la
 *   même charge est reproposée sur toutes les séries ;
 * - un jour normal nettement plus léger ([DROP]) : un mauvais jour ou une faute de frappe ne fait pas perdre des
 *   semaines de progression, la charge d'avant est reproposée ; la seconde fois de suite, c'est un choix, l'app suit ;
 * - moins de la moitié, ou séance allégée : référence gardée, sauf séance aussi longue et au moins aussi lourde ;
 * - fait hors de sa séance type ([StrengthHistory.perfs]) : compte s'il est au moins aussi lourd ;
 * - exercice arrêté [MuscleFreshness.NOVELTY_DAYS] jours puis repris plus léger, ou charge pas tenue depuis [FADED_DAYS]
 *   jours : on repart de la dernière séance faite, avec toutes ses séries, puis la progression reprend ;
 * - charge pas tenue depuis [MuscleFreshness.NOVELTY_DAYS] jours, l'exercice toujours travaillé : la même, sans hausse.
 */
object StrengthBaseline {
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    /** Milieu de la baisse de charge de [RecoveryWeek.STRENGTH] (−10 à −15 %). */
    private const val LIGHT_SHARE = 0.875

    /** Baisse de charge au-delà de laquelle une seule séance ne suffit pas à changer la référence (choix de l'app). */
    private const val DROP = 0.10

    /** Au-delà, même sans arrêt, la charge de référence n'est plus un bon point de départ (choix de l'app). */
    private const val FADED_DAYS = 42L

    /**
     * Exercice fait un jour : ses séries dans l'ordre, et ce que l'app demandait ce jour-là ([Past.mode]). [own] faux :
     * fait hors de la séance type ; il compte pour la charge, pas pour les répétitions de départ ([Reference.base]).
     */
    data class Perf(val date: LocalDate, val sets: List<SetDone>, val mode: StrengthPlan.Mode = StrengthPlan.Mode.NORMAL, val own: Boolean = true) {
        val top: SetDone get() = sets.maxWith(LEVEL)
    }

    data class Reference(
        val sets: List<SetDone>,
        val date: LocalDate,
        /** Dernier jour où sa charge a été tenue, sur moins de séries comprises (affûtage). */
        val held: LocalDate,
        /** Faux : des séries manquaient ; elles se complètent avant de progresser. */
        val whole: Boolean,
        /** Séance normale nettement plus légère faite depuis, pas encore confirmée par une autre. */
        val lower: Perf? = null,
        /** Exercice repris plus léger après un arrêt : la progression repart de la dernière séance. */
        val resumed: Boolean = false,
        /** Répétitions de départ de l'exercice (5 pour un 4 × 5), auxquelles il revient à chaque hausse de charge. */
        val base: Int = 0,
    ) {
        val top: SetDone get() = sets.maxWith(LEVEL)
    }

    /**
     * [sets] du jour, d'après la séance du [date] ([from]) ; [later] : une séance plus légère a suivi, sans compter ;
     * [usual] : séries d'un jour normal.
     */
    data class Today(val sets: List<SetDone>, val from: List<SetDone>, val date: LocalDate, val later: Boolean, val note: String?, val base: Int, val usual: Int)

    /** Ce que l'app demandait les jours passés, d'après la charpente ([weeks], par lundi) et les statuts déclarés. */
    class Past(private val weeks: Map<String, FrameWeekEntity> = emptyMap(), private val statuses: List<AthleteStatusEntity> = emptyList()) {
        fun week(date: LocalDate): FrameWeekEntity? = weeks[PlanRules.monday(date).toString()]

        fun mode(date: LocalDate): StrengthPlan.Mode = StrengthPlan.mode(week(date), guidance(date))

        /** Statut en cours ce jour-là, dernier jour compris : une séance du matin précède la guérison déclarée le soir. */
        private fun guidance(date: LocalDate): AthleteStatus.Guidance? = statuses.lastOrNull { s ->
            val start = runCatching { LocalDate.parse(s.startDate) }.getOrNull() ?: return@lastOrNull false
            val end = s.endDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: start.plusDays(AthleteStatus.RETURN_DAYS - 1).takeIf { AthleteStatus.Kind.of(s.kind) == AthleteStatus.Kind.RETURN }
            !date.isBefore(start) && (end == null || !date.isAfter(end))
        }?.let { AthleteStatus.guidance(it, date) }
    }

    /** Ce que l'app sait en plus des séries : jours allégés, séances types et pas de charge de l'athlète. */
    class Known(
        val today: LocalDate? = null,
        val past: Past = Past(),
        val programs: List<StrengthProgram> = emptyList(),
        val steps: Map<String, Double> = emptyMap(),
    ) {
        fun step(exercise: String): Double? = steps[StrengthPlan.key(exercise)]
    }

    suspend fun load(db: CoachDatabase, settings: Settings, today: LocalDate): Known {
        // Charpente active en dernier : elle l'emporte sur celles qu'elle a remplacées, qui couvrent les semaines d'avant.
        val frames = db.frames().all().filter { it.status != FrameStatus.DRAFT }.sortedWith(compareBy({ it.status == FrameStatus.ACTIVE }, { it.id }))
        val weeks = db.frames().allWeeks().groupBy { it.frameId }
        return Known(
            today = today,
            past = Past(frames.flatMap { weeks[it.id].orEmpty() }.associateBy { it.weekStart }, db.status().all()),
            programs = db.programs().all().mapNotNull(StrengthPrograms::read),
            steps = settings.strengthSteps,
        )
    }

    /** Meilleure série en premier critère ; sans 1RM estimé (poids du corps, longues séries), la charge puis les répétitions. */
    internal val LEVEL = compareBy<SetDone> { StrengthParser.e1rm(it.kg, it.reps) }.thenBy { it.kg }.thenBy { it.reps }

    /** Séances d'un même jour réunies, dans l'ordre des jours. */
    private fun byDay(perfs: List<Perf>): List<Perf> =
        perfs.filter { it.sets.isNotEmpty() }.groupBy { it.date }.map { (date, list) -> Perf(date, list.flatMap { it.sets }, list.first().mode, list.any { it.own }) }.sortedBy { it.date }

    /** Référence d'un exercice après [perfs] ; [wanted] : séries de la séance type, null sans séance type (le nombre fait fait foi). */
    fun reference(perfs: List<Perf>, wanted: Int?, step: Double? = null): Reference? {
        var ref: Reference? = null
        var previous: LocalDate? = null
        byDay(perfs).forEach { p ->
            val known = ref
            val expected = wanted ?: known?.sets?.size ?: p.sets.size
            val whole = p.sets.size >= expected
            val resumed = previous?.let { ChronoUnit.DAYS.between(it, p.date) >= MuscleFreshness.NOVELTY_DAYS } ?: false
            val top = p.top
            val strong = known != null && LEVEL.compare(top, known.top) >= 0
            // Moins lourd pour plus de répétitions, au même 1RM estimé : un autre format, pas une baisse.
            val dropped = known != null && !strong && top.kg < known.top.kg * (1 - DROP)
            val base = when {
                known == null -> top.reps
                p.own -> base(known, top, step)
                else -> known.base
            }
            ref = when {
                known == null -> Reference(p.sets, p.date, p.date, whole, base = base)
                // Plus léger en séance libre : un choix pour ce jour-là, la séance type n'a pas à redescendre. Sauf après un arrêt.
                !p.own && top.kg < known.top.kg -> if (resumed) known.copy(resumed = true) else known
                p.mode == StrengthPlan.Mode.NORMAL && !resumed && p.sets.size * 2 >= expected ->
                    // Une baisse proposée par l'app (reprise) n'a pas besoin d'être confirmée.
                    if (dropped && known.lower == null && !restarts(known, p.date)) known.copy(lower = p) else Reference(p.sets, p.date, p.date, whole || wanted == null, base = base)
                strong && whole -> Reference(p.sets, p.date, p.date, true, base = base)
                strong -> known.copy(held = p.date)
                resumed -> known.copy(resumed = true)
                else -> known
            }
            previous = p.date
        }
        return ref
    }

    /**
     * Répétitions de départ après une séance dont la meilleure série est [top] : elles ne changent que si l'athlète
     * change de format, plus léger et plus long, ou plus lourd qu'un pas et plus court. Une répétition gagnée, ou perdue
     * un mauvais jour, n'en est pas un.
     */
    private fun base(known: Reference, top: SetDone, step: Double?): Int {
        val kg = known.top.kg
        return if ((top.kg < kg && top.reps > known.base) || (top.kg > StrengthRecords.heavier(kg, step) && top.reps < known.base)) top.reps else known.base
    }

    private fun restarts(ref: Reference, day: LocalDate): Boolean = ref.resumed || ChronoUnit.DAYS.between(ref.held, day) >= FADED_DAYS

    /**
     * Séries à faire le [today] : la suite de la référence un jour normal, sinon ce que le [mode] du jour en garde.
     * [lastDone] : dernière fois où l'exercice a été fait, dans une autre séance type comprise. Null sans séance connue.
     */
    fun today(
        perfs: List<Perf>,
        wanted: Int?,
        step: Double?,
        today: LocalDate,
        mode: StrengthPlan.Mode,
        lastDone: LocalDate? = null,
    ): Today? {
        val done = byDay(perfs).filter { !it.date.isAfter(today) }
        val ref = reference(done, wanted, step) ?: return null
        val last = done.last()
        val n = wanted ?: ref.sets.size
        val away = ChronoUnit.DAYS.between(maxOf(last.date, lastDone ?: last.date), today)
        val unheld = ChronoUnit.DAYS.between(ref.held, today)
        fun of(sets: List<SetDone>, note: String? = null) = Today(sets.map { SetDone(it.reps, it.kg) }, ref.sets, ref.date, last.date > ref.date, note, ref.base, n)
        if (away >= MuscleFreshness.NOVELTY_DAYS) {
            return of(light(fit(ref.sets, n), step), "Reprise après $away jours : séries allégées.".takeIf { mode != StrengthPlan.Mode.LIGHT })
        }
        if (mode == StrengthPlan.Mode.LIGHT) return of(light(fit(ref.sets, n), step))
        if (last.date > ref.date && restarts(ref, today)) {
            val start = fit(last.sets, n)
            val sets = when {
                mode == StrengthPlan.Mode.MAINTAIN -> halved(start)
                last.sets.size < n -> start
                else -> StrengthRecords.next(start, step, ref.base)?.sets.orEmpty()
            }
            return Today(
                sets.map { SetDone(it.reps, it.kg) }, last.sets, last.date, later = false,
                note = "${StrengthRecords.setLabel(ref.top.reps, ref.top.kg)} pas refait depuis le ${ref.held.format(DAY)} : tu repars de ta dernière séance.",
                base = ref.base, usual = n,
            )
        }
        val base = fit(ref.sets, n)
        return when {
            mode == StrengthPlan.Mode.MAINTAIN -> of(halved(base))
            ref.lower != null -> of(
                base,
                "${StrengthRecords.setLabel(ref.lower.top.reps, ref.lower.top.kg)} le ${ref.lower.date.format(DAY)} : ta charge d'avant est reproposée. Si tu baisses encore, l'app te suivra.",
            )
            unheld >= MuscleFreshness.NOVELTY_DAYS && last.date > ref.date -> of(base, "Charge pas refaite depuis le ${ref.held.format(DAY)} : la même aujourd'hui, sans hausse.")
            !ref.whole -> of(base, "${ref.sets.size} série${if (ref.sets.size > 1) "s" else ""} sur $n le ${ref.date.format(DAY)} : même charge, toutes les séries d'abord.")
            else -> of(StrengthRecords.next(base, step, ref.base)?.sets.orEmpty())
        }
    }

    /** Les [n] séries les plus lourdes, dans leur ordre ; à charge égale, les premières. */
    private fun heaviest(sets: List<SetDone>, n: Int): List<SetDone> =
        sets.withIndex().sortedByDescending { it.value.kg }.take(n).sortedBy { it.index }.map { it.value }

    /**
     * Séries ramenées à [n] : les plus lourdes s'il y en a trop, la dernière à la charge de travail répétée s'il en
     * manque. Une série retirée laisse son RPE à la dernière gardée, faite avant elle à la même charge.
     */
    internal fun fit(sets: List<SetDone>, n: Int): List<SetDone> {
        if (sets.isEmpty() || sets.size == n) return sets
        if (sets.size < n) {
            val top = sets.maxOf { it.kg }
            return sets + List(n - sets.size) { SetDone(sets.last { it.kg == top }.reps, top) }
        }
        val kept = heaviest(sets, n.coerceAtLeast(1))
        val end = kept.last()
        val rpe = end.rpe ?: sets.drop(kept.size).filter { it.kg == end.kg }.mapNotNull { it.rpe }.maxOrNull()
        return kept.dropLast(1) + end.copy(rpe = rpe)
    }

    /** Moitié moins de séries (arrondi au-dessus), les plus lourdes. */
    private fun halved(sets: List<SetDone>): List<SetDone> = heaviest(sets, (sets.size + 1) / 2)

    private fun light(sets: List<SetDone>, step: Double?): List<SetDone> =
        halved(sets).map { SetDone(it.reps, if (it.kg > 0) minOf(it.kg, near(it.kg * LIGHT_SHARE, it.kg, step)) else 0.0) }

    /**
     * Charge réglable la plus proche de [target] : arrondi de l'app, ou nombre entier de pas depuis [from], une charge
     * déjà faite sur cet appareil. À distance égale, la plus légère.
     */
    internal fun near(target: Double, from: Double, step: Double?): Double =
        if (step == null) StrengthPlan.rounded(target) else (from - floor((from - target) / step + 0.5) * step).coerceAtLeast(0.0)
}
