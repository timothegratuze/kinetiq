package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.WellnessEntity
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Constats personnels « habitude de la veille → nuit mesurée », calculés sur le téléphone, sans IA.
 *
 * Les habitudes notées dans le journal du jour J décrivent la veille au soir ; COROS date la nuit au jour du
 * réveil, donc on compare à la VFC et au sommeil du même jour J.
 *
 * Méthode (n-of-1, prudente car la VFC varie de 10 à 20 % d'un jour à l'autre — Buchheit 2014) :
 * - écart de chaque nuit à ta ligne de base des 28 nuits précédentes (VFC en ln, sommeil en minutes) ;
 * - régression écart ~ habitude + minutes d'entraînement de la veille (la charge influence aussi la nuit) ;
 * - intervalle de confiance par bootstrap ; constat affiché seulement avec au moins [MIN_NIGHTS] nuits de chaque
 *   côté, un effet plus grand que le plus petit changement utile (0,5 écart type) et après correction des tests
 *   multiples (Benjamini-Hochberg). Formulé en association, jamais en cause.
 * Caféine : « tardive » à moins de 9 h du coucher de la nuit (heure de coucher COROS, 23 h à défaut) — un café
 * ~9 h avant le coucher perturbe encore le sommeil (méta-analyse Gardiner 2023).
 */
object HabitInsights {
    enum class Habit(val label: String) {
        LATE_CAFFEINE("Caféine moins de ${CAFFEINE_HOURS_BEFORE_BED} h avant le coucher"),
        LATE_MEAL("Repas tardif"),
        LATE_SCREENS("Écrans tard"),
        ALCOHOL("Alcool"),
    }

    enum class Metric(val label: String) { HRV("VFC"), SLEEP("sommeil") }

    /** Un café (~100 mg) au moins ~9 h avant le coucher pour ne pas gêner le sommeil (méta-analyse Gardiner 2023). */
    const val CAFFEINE_HOURS_BEFORE_BED = 9

    /** Coucher retenu quand COROS ne donne pas la fenêtre de sommeil de la nuit. */
    const val DEFAULT_BEDTIME_MIN = 23 * 60

    /** Heure de coucher « HH:mm » en minutes depuis minuit de la veille (00:30 → 24 h 30). */
    fun bedtimeMinutes(sleepStart: String?): Int {
        val m = sleepStart?.let { Regex("""(\d{1,2}):(\d{2})""").find(it) } ?: return DEFAULT_BEDTIME_MIN
        val minutes = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        return if (minutes < 12 * 60) minutes + 24 * 60 else minutes
    }
    const val MIN_NIGHTS = 10
    const val BASELINE_DAYS = 28L
    private const val MIN_BASELINE = 7
    private const val BOOTSTRAP = 1000
    private const val FDR = 0.10

    data class Finding(
        val habit: Habit,
        val metric: Metric,
        val withNights: Int,
        val withoutNights: Int,
        /** VFC : écart en % ; sommeil : écart en minutes. */
        val effect: Double,
        val low: Double,
        val high: Double,
    ) {
        fun describe(): String {
            val unit = if (metric == Metric.HRV) " %" else " min"
            val direction = if (effect < 0) "plus bas" else "plus haut"
            fun n(v: Double) = abs(v).roundToInt()
            val (a, b) = listOf(n(low), n(high)).sorted()
            return "${habit.label} : ${metric.label} $direction de ${n(effect)}$unit (IC 95 % : $a à $b$unit), " +
                "$withNights nuits contre $withoutNights — association, pas forcément une cause."
        }
    }

    /** Soirées notées pour une habitude (pour montrer où en est la collecte). */
    data class Progress(val habit: Habit, val withNights: Int, val withoutNights: Int) {
        val ready: Boolean get() = withNights >= MIN_NIGHTS && withoutNights >= MIN_NIGHTS
    }

    data class Result(val findings: List<Finding>, val progress: List<Progress>)

    /**
     * L'habitude était-elle présente la veille ? null si la section n'a pas été remplie.
     * [sleepStart] : heure de coucher de la nuit (COROS) ; la caféine compte « tardive » à moins de 9 h du coucher.
     */
    fun has(w: WellnessEntity, habit: Habit, sleepStart: String? = null): Boolean? {
        if (!w.habitsLogged) return null
        return when (habit) {
            // Caféine sans heure connue : on ne peut pas dire si elle était tardive.
            Habit.LATE_CAFFEINE -> if (w.caffeineSources.isBlank()) false else w.caffeineLastHour?.let { hour ->
                bedtimeMinutes(sleepStart) - hour * 60 < CAFFEINE_HOURS_BEFORE_BED * 60
            }
            Habit.LATE_MEAL -> w.lateMeal
            Habit.LATE_SCREENS -> w.lateScreens
            // Dès un verre : effet sur la récupération nocturne visible dès ≤ 0,25 g/kg (Pietilä 2018).
            Habit.ALCOHOL -> w.alcoholDrinks?.let { it >= 1 } ?: false
        }
    }

    private fun value(m: DailyMetricEntity, metric: Metric): Double? = when (metric) {
        Metric.HRV -> m.hrv?.takeIf { it > 0 }?.let { ln(it.toDouble()) }
        Metric.SLEEP -> m.sleepMinutes?.takeIf { it > 0 }?.toDouble()
    }

    /** Écart de chaque nuit à la moyenne des [BASELINE_DAYS] nuits précédentes (au moins [MIN_BASELINE]). */
    internal fun deviations(metrics: List<DailyMetricEntity>, metric: Metric): Map<LocalDate, Double> {
        val series = metrics.mapNotNull { m -> value(m, metric)?.let { LocalDate.parse(m.date) to it } }.sortedBy { it.first }
        return series.mapNotNull { (date, v) ->
            val window = series.filter { it.first < date && it.first >= date.minusDays(BASELINE_DAYS) }.map { it.second }
            if (window.size < MIN_BASELINE) null else date to (v - window.average())
        }.toMap()
    }

    private class Row(val tag: Double, val load: Double, val dev: Double)

    /** Coefficient de l'habitude dans dev ~ 1 + tag + load (moindres carrés) ; null si non identifiable. */
    private fun fit(rows: List<Row>): Double? {
        val n = rows.size.toDouble()
        val mt = rows.sumOf { it.tag } / n
        val ml = rows.sumOf { it.load } / n
        val md = rows.sumOf { it.dev } / n
        var stt = 0.0; var sll = 0.0; var stl = 0.0; var std = 0.0; var sld = 0.0
        rows.forEach { r ->
            val t = r.tag - mt; val l = r.load - ml; val d = r.dev - md
            stt += t * t; sll += l * l; stl += t * l; std += t * d; sld += l * d
        }
        if (stt == 0.0) return null
        val det = stt * sll - stl * stl
        // Charge constante (aucune variation) : simple différence de moyennes.
        return if (sll == 0.0 || abs(det) < 1e-9) std / stt else (std * sll - stl * sld) / det
    }

    fun analyze(
        wellness: List<WellnessEntity>,
        metrics: List<DailyMetricEntity>,
        activities: List<ActivityLogEntity>,
        random: Random = Random(42),
    ): Result {
        val trainingMinutes = activities.groupBy { it.date }.mapValues { (_, list) -> list.sumOf { (it.durationSeconds ?: 0) / 60.0 } }
        val logged = wellness.filter { it.habitsLogged }.associateBy { LocalDate.parse(it.date) }
        val bedtimes = metrics.associate { it.date to it.sleepStart }
        val progress = Habit.entries.map { habit ->
            val values = logged.values.mapNotNull { has(it, habit, bedtimes[it.date]) }
            Progress(habit, values.count { it }, values.count { !it })
        }
        data class Test(val habit: Habit, val metric: Metric, val rows: List<Row>, val effect: Double, val low: Double, val high: Double, val p: Double, val swc: Double, val withN: Int, val withoutN: Int)
        val tests = mutableListOf<Test>()
        Metric.entries.forEach { metric ->
            val dev = deviations(metrics, metric)
            if (dev.isEmpty()) return@forEach
            val sd = dev.values.let { v -> val m = v.average(); sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1).coerceAtLeast(1)) }
            Habit.entries.forEach { habit ->
                val rows = logged.mapNotNull { (date, w) ->
                    val tag = has(w, habit, bedtimes[w.date]) ?: return@mapNotNull null
                    val d = dev[date] ?: return@mapNotNull null
                    Row(if (tag) 1.0 else 0.0, trainingMinutes[date.minusDays(1).toString()] ?: 0.0, d)
                }
                val withN = rows.count { it.tag == 1.0 }
                val withoutN = rows.size - withN
                if (withN < MIN_NIGHTS || withoutN < MIN_NIGHTS) return@forEach
                val effect = fit(rows) ?: return@forEach
                val boots = (1..BOOTSTRAP).mapNotNull { fit(List(rows.size) { rows[random.nextInt(rows.size)] }) }.sorted()
                if (boots.size < BOOTSTRAP / 2) return@forEach
                val low = boots[(boots.size * 0.025).toInt()]
                val high = boots[(boots.size * 0.975).toInt().coerceAtMost(boots.size - 1)]
                val p = (2.0 * minOf(boots.count { it <= 0 }, boots.count { it >= 0 }) / boots.size).coerceAtMost(1.0)
                tests += Test(habit, metric, rows, effect, low, high, p, 0.5 * sd, withN, withoutN)
            }
        }
        // Benjamini-Hochberg sur tous les couples testés.
        val ranked = tests.sortedBy { it.p }
        val m = ranked.size
        val cutoff = ranked.indices.lastOrNull { i -> ranked[i].p <= FDR * (i + 1) / m } ?: -1
        val findings = ranked.take(cutoff + 1)
            .filter { abs(it.effect) > it.swc && (it.low > 0 || it.high < 0) }
            .map { t ->
                fun scale(v: Double) = if (t.metric == Metric.HRV) (exp(v) - 1) * 100 else v
                Finding(t.habit, t.metric, t.withN, t.withoutN, scale(t.effect), scale(t.low), scale(t.high))
            }
        return Result(findings, progress)
    }

    /** Bloc pour le contexte du coach ; null s'il n'y a encore rien à dire. */
    fun describe(result: Result): String? {
        val collecting = result.progress.filter { it.withNights > 0 && !it.ready }
        if (result.findings.isEmpty() && collecting.isEmpty()) return null
        return buildString {
            result.findings.forEach { appendLine("- ${it.describe()}") }
            if (result.findings.isEmpty()) appendLine("- Aucun constat solide pour l'instant.")
            collecting.forEach { appendLine("- ${it.habit.label} : collecte en cours (${it.withNights}/${MIN_NIGHTS} soirées avec, ${it.withoutNights}/${MIN_NIGHTS} sans).") }
        }.trim()
    }
}
