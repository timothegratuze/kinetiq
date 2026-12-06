package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/**
 * Prédictions face aux résultats, sans IA. Pour chaque course sur route courue pour le temps (A ou B, ni plaisir ni
 * accompagnement) : la dernière prédiction COROS d'avant-course (gardée chaque matin par l'app, en général celle de
 * la veille, au plus 14 jours avant) et
 * l'objectif, comparés au temps réel.
 * - Écart moyen à COROS : au moins 2 courses, les écarts de plus de 10 % écartés (chaleur, parcours, blessure),
 *   plafonné à ±5 % ; il corrige l'objectif suggéré ([GoalSuggestion]).
 * - Exposant de Riegel personnel : deux résultats à des distances d'un rapport d'au moins 1,5, à moins de 120 jours
 *   d'écart (forme comparable) ; gardé entre 1,00 et 1,20, au-delà jugé non représentatif.
 * Écart à COROS et exposant de Riegel sur le temps équivalent au frais ([RaceHeat]) ; l'écart à l'objectif reste sur
 * le temps réel (l'objectif a-t-il été tenu).
 */
object PredictionCheck {
    const val MIN_RACES = 2
    const val MAX_GAP = 0.10
    const val MAX_CORRECTION = 0.05
    const val RIEGEL_MIN = 1.0
    const val RIEGEL_MAX = 1.2
    private const val EVE_DAYS = 14L
    private const val PAIR_DAYS = 120L
    private const val PAIR_RATIO = 1.5
    private const val RECENT = 5

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    data class Entry(
        val race: RaceEntity,
        val km: Double,
        val standard: RaceResults.Standard?,
        val result: Int,
        /** Dernière prédiction COROS d'avant-course pour la distance (null : pas gardée, ou distance hors standard). */
        val predicted: Int?,
        val goal: Int?,
        /** Ralentissement dû à la chaleur le jour de la course (%, [RaceHeat]), null s'il n'est pas évalué. */
        val heatPct: Double? = null,
    ) {
        /** Temps équivalent au frais : la prédiction COROS et l'exposant de Riegel supposent des conditions neutres. */
        val neutral: Int get() = RaceHeat.neutral(result, heatPct)

        /** Écart du temps au frais à la prédiction : +0,02 = 2 % plus lent que prévu. */
        val predictionGap: Double? get() = predicted?.let { (neutral - it).toDouble() / it }
        val goalGap: Double? get() = goal?.let { (result - it).toDouble() / it }
    }

    data class Report(
        val entries: List<Entry>,
        /** Écart moyen à la prédiction COROS, toutes distances (null sous [MIN_RACES] courses). */
        val corosBias: Double?,
        val corosCount: Int,
        val goalBias: Double?,
        val goalCount: Int,
        val riegel: Double?,
        val riegelPairs: Int,
    )

    /** Correction appliquée à une prédiction COROS : écart moyen, nombre de courses, même distance ou toutes. */
    data class Correction(val share: Double, val races: Int, val sameDistance: Boolean)

    /** Course sur route courue pour le temps, avec un résultat et une distance. */
    fun eligible(race: RaceEntity): Boolean =
        RaceHistory.time(race) != null && !race.dismissed && race.priority != RacePriority.C &&
            GoalSuggestion.isRoadRun(race) && !GoalSuggestion.isCasual(race) && (race.distanceKm ?: race.resultDistanceKm) != null

    /** Périodes de prédictions utiles : les [EVE_DAYS] jours avant chaque course comparable (début inclus, course exclue). */
    fun windows(races: List<RaceEntity>): List<Pair<String, String>> = races.filter(::eligible).mapNotNull { race ->
        runCatching { LocalDate.parse(race.date).minusDays(EVE_DAYS).toString() to race.date }.getOrNull()
    }

    fun compute(races: List<RaceEntity>, predictions: List<RacePredictionEntity>): Report {
        val sorted = predictions.sortedBy { it.date }
        val entries = races.filter(::eligible).sortedBy { it.date }.map { race ->
            val km = race.distanceKm ?: race.resultDistanceKm!!
            val standard = RaceResults.Standard.of(km)
            val from = runCatching { LocalDate.parse(race.date).minusDays(EVE_DAYS).toString() }.getOrDefault(race.date)
            val predicted = standard?.let { s ->
                sorted.lastOrNull { it.date < race.date && it.date >= from && Trajectory.seconds(it, s) != null }?.let { Trajectory.seconds(it, s) }
            }
            Entry(race, km, standard, RaceHistory.time(race)!!, predicted, RaceResults.goalSeconds(race.goal, km), race.resultHeatPct)
        }
        val coros = entries.mapNotNull { it.predictionGap }.filter { abs(it) <= MAX_GAP }.takeLast(RECENT)
        val goals = entries.mapNotNull { it.goalGap }.takeLast(RECENT)
        val exponents = riegelPairs(entries).takeLast(RECENT)
        return Report(
            entries = entries,
            corosBias = coros.takeIf { it.size >= MIN_RACES }?.average(),
            corosCount = coros.size,
            goalBias = goals.takeIf { it.size >= MIN_RACES }?.average(),
            goalCount = goals.size,
            riegel = exponents.takeIf { it.isNotEmpty() }?.average(),
            riegelPairs = exponents.size,
        )
    }

    /** Exposants t2 = t1 × (d2/d1)^e tirés des paires de courses proches dans le temps, de la plus ancienne à la plus récente. */
    private fun riegelPairs(entries: List<Entry>): List<Double> {
        val dated = entries.mapNotNull { e -> runCatching { LocalDate.parse(e.race.date) }.getOrNull()?.let { it to e } }
        val pairs = mutableListOf<Pair<LocalDate, Double>>()
        for (i in dated.indices) for (j in i + 1 until dated.size) {
            val (d1, a) = dated[i]
            val (d2, b) = dated[j]
            if (ChronoUnit.DAYS.between(d1, d2) > PAIR_DAYS) continue
            val (short, long) = if (a.km < b.km) a to b else b to a
            if (long.km / short.km < PAIR_RATIO) continue
            val e = ln(long.neutral.toDouble() / short.neutral) / ln(long.km / short.km)
            if (e in RIEGEL_MIN..RIEGEL_MAX) pairs += d2 to e
        }
        return pairs.sortedBy { it.first }.map { it.second }
    }

    /** Correction pour une distance : les courses de cette distance s'il y en a assez, sinon toutes. */
    fun correction(report: Report, standard: RaceResults.Standard): Correction? {
        val usable = report.entries.filter { e -> e.predictionGap?.let { abs(it) <= MAX_GAP } == true }
        val same = usable.filter { it.standard == standard }.takeLast(RECENT)
        val sameDistance = same.size >= MIN_RACES
        val pool = if (sameDistance) same else usable.takeLast(RECENT)
        if (pool.size < MIN_RACES) return null
        return Correction(pool.map { it.predictionGap!! }.average().coerceIn(-MAX_CORRECTION, MAX_CORRECTION), pool.size, sameDistance)
    }

    /** « +1,8 % », « −0,4 % ». */
    fun pct(share: Double): String {
        val value = String.format(Locale.FRENCH, "%.1f", abs(share * 100))
        return (if (value == "0,0") "±" else if (share > 0) "+" else "−") + value + " %"
    }

    private fun races(n: Int) = if (n > 1) "$n courses" else "1 course"

    /** Verdict de la carte Suivi : COROS, objectifs, exposant personnel ; [next] = prochaine course comparable. */
    fun verdict(report: Report, next: RaceEntity? = null): String = buildList {
        val compared = report.entries.count { it.predicted != null }
        val bias = report.corosBias
        when {
            bias != null && bias > 0.005 -> add("Tes temps : ${pct(bias)} en moyenne face à la prédiction COROS d'avant-course (${races(report.corosCount)}) : COROS te voit plus rapide que tu ne l'es.")
            bias != null && bias < -0.005 -> add("Tes temps : ${pct(bias)} en moyenne face à la prédiction COROS d'avant-course (${races(report.corosCount)}) : tu fais mieux que prévu.")
            bias != null -> add("COROS prédit juste : ${pct(bias)} en moyenne (${races(report.corosCount)}).")
            compared == 1 -> add("1 course comparée à COROS : il en faut $MIN_RACES pour corriger l'objectif suggéré.")
            compared > 1 -> add("$compared courses comparées, mais trop peu à moins de 10 % d'écart pour corriger l'objectif suggéré.")
            else -> add("Pas encore de course comparée : KINÉTIQ garde chaque matin la prédiction COROS, pour la comparer à ton temps.")
        }
        report.goalBias?.let { g ->
            add(
                "Tes objectifs : ${pct(g)} en moyenne (${races(report.goalCount)})" + when {
                    g > 0.005 -> ", plutôt ambitieux."
                    g < -0.005 -> ", plutôt prudents."
                    else -> ", justes."
                },
            )
        }
        report.riegel?.let { e ->
            add("Ton exposant de Riegel : ${String.format(Locale.FRENCH, "%.2f", e)} (repère courant 1,06 ; plus haut, tu ralentis davantage quand la distance s'allonge).")
        }
        if (next != null && bias == null) {
            val day = runCatching { LocalDate.parse(next.date).format(DateTimeFormatter.ofPattern("d MMMM", Locale.FRENCH)) }.getOrDefault(next.date)
            add("Prochaine comparaison : ${RaceLabels.shortName(next.name)}, le $day.")
        }
    }.joinToString("\n")

    /** « 18 oct. · Sants 10 km : 40:12 · COROS 39:50 (+0,9 %) · objectif 39:45 (+1,2 %) ». */
    fun line(e: Entry): String = buildString {
        append(runCatching { LocalDate.parse(e.race.date).format(DAY) }.getOrDefault(e.race.date))
        append(" · ${RaceLabels.shortName(e.race.name)} : ${RaceResults.format(e.result)}${RaceHeat.note(e.result, e.heatPct)}")
        e.predicted?.let { append(" · COROS ${RaceResults.format(it)} (${pct(e.predictionGap!!)})") }
        e.goal?.let { append(" · objectif ${RaceResults.format(it)} (${pct(e.goalGap!!)})") }
    }

    /** Résultat d'une course face à la prédiction COROS d'avant-course, pour sa fiche dans Courses › Passées. */
    fun raceLine(report: Report, race: RaceEntity): String? =
        report.entries.firstOrNull { it.race.id == race.id }?.predicted?.let { p ->
            "COROS prévoyait ${RaceResults.format(p)} avant la course (${pct((RaceHistory.time(race)!! - p).toDouble() / p)})."
        }

    /** Section du contexte du coach ; null sans course comparable. */
    fun describe(report: Report): String? {
        if (report.entries.isEmpty()) return null
        return buildString {
            appendLine(verdict(report))
            appendLine("Dernières courses (temps réel, prédiction COROS d'avant-course, objectif) :")
            report.entries.takeLast(RECENT).reversed().forEach { appendLine("- ${line(it)}") }
        }.trim()
    }

    /** Prochaine course comparable : A ou B à venir, sur route, à distance standard. */
    fun next(races: List<RaceEntity>, today: LocalDate): RaceEntity? = races
        .filter { !it.dismissed && it.priority != RacePriority.C && it.date >= today.toString() && GoalSuggestion.isRoadRun(it) && !GoalSuggestion.isCasual(it) && RaceResults.Standard.of(it.distanceKm) != null }
        .minByOrNull { it.date }
}
