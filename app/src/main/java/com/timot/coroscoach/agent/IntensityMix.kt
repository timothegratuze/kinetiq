package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Répartition de l'intensité des courses à pied (sans IA), d'après les tours gardés et l'allure au seuil COROS du
 * moment. Zones d'allure de Friel (temps au km rapporté à celui du seuil, comme les allures du profil) regroupées en
 * trois zones (modèle de Seiler) : facile = récupération et endurance (122 % et plus, seuil relevé pour
 * aligner la zone facile avec ~70 % FCmax et ne pas compter les footings en Z3 comme faciles), modéré = tempo et seuil
 * (99 à 121 %), dur = plus vite que le seuil (VMA). Allure corrigée du dénivelé quand COROS la donne.
 * Repère : 75 à 80 % du temps en facile chez les coureurs d'endurance entraînés (Seiler 2010 ; Stöggl et
 * Sperlich 2014). Limite : un tour au km qui mêle travail et récupération est classé sur son allure moyenne.
 */
object IntensityMix {
    const val EASY_RATIO = PlanRules.EASY_RATIO
    const val HARD_RATIO = 0.99
    const val TARGET_LOW = 75
    const val TARGET_HIGH = 80

    private val PACE = Regex("""\d{1,2}:\d{2}""")

    /** En dessous d'une heure de course classée, pas de verdict. */
    private const val MIN_SECONDS = 3600.0

    data class Mix(val easySec: Double = 0.0, val moderateSec: Double = 0.0, val hardSec: Double = 0.0, val runs: Int = 0) {
        val totalSec: Double get() = easySec + moderateSec + hardSec
        private fun pct(sec: Double): Int = if (totalSec > 0) (sec / totalSec * 100).roundToInt() else 0
        val easyPct: Int get() = pct(easySec)
        val hardPct: Int get() = pct(hardSec)
        val moderatePct: Int get() = if (totalSec > 0) 100 - easyPct - hardPct else 0
        operator fun plus(o: Mix) = Mix(easySec + o.easySec, moderateSec + o.moderateSec, hardSec + o.hardSec, runs + o.runs)
    }

    /** Temps par zone d'une sortie ; tours sans allure ou quasi à l'arrêt (moins de 20 m) ignorés. */
    fun of(laps: List<LapAnalysis.Lap>, thresholdSec: Int): Mix {
        var easy = 0.0
        var moderate = 0.0
        var hard = 0.0
        laps.filter { it.distanceM >= 20 }.forEach { lap ->
            val pace = lap.adjustedPaceSec ?: lap.paceSec ?: return@forEach
            val ratio = pace / thresholdSec
            when {
                ratio >= EASY_RATIO -> easy += lap.seconds
                ratio >= HARD_RATIO -> moderate += lap.seconds
                else -> hard += lap.seconds
            }
        }
        val mix = Mix(easy, moderate, hard)
        return if (mix.totalSec > 0) mix.copy(runs = 1) else mix
    }

    /** Allure au seuil COROS (s/km) en vigueur le [date] : la dernière connue ce jour-là, sinon la première ensuite. */
    fun threshold(predictions: List<RacePredictionEntity>, date: String): Int? {
        val known = predictions.mapNotNull { p ->
            p.thresholdPace?.let { PACE.find(it)?.value }?.let(FitnessParser::seconds)?.takeIf { it > 0 }?.let { p.date to it }
        }.sortedBy { it.first }
        return (known.lastOrNull { it.first <= date } ?: known.firstOrNull())?.second
    }

    private fun isRun(a: ActivityLogEntity) = DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN

    /** Répartition des courses du [from] au [to] inclus dont les tours sont gardés. */
    fun period(
        activities: List<ActivityLogEntity>,
        details: List<ActivityDetailEntity>,
        predictions: List<RacePredictionEntity>,
        from: String,
        to: String,
    ): Mix {
        val runs = activities.filter { isRun(it) && it.date >= from && it.date <= to }.associateBy { it.labelId }
        return details.filter { it.labelId in runs && it.laps != null }.fold(Mix()) { acc, d ->
            val threshold = threshold(predictions, d.date) ?: return@fold acc
            acc + of(LapAnalysis.decode(d.laps), threshold)
        }
    }

    /** Courses de la période dont les tours ne sont pas encore gardés (complétées à chaque synchro). */
    fun missing(activities: List<ActivityLogEntity>, details: List<ActivityDetailEntity>, from: String, to: String): Int {
        val withLaps = details.filter { it.laps != null }.map { it.labelId }.toSet()
        return activities.count { isRun(it) && it.date >= from && it.date <= to && it.labelId !in withLaps }
    }

    /** Répartition par semaine (lundi), sur les [weeks] dernières semaines. */
    fun weekly(
        activities: List<ActivityLogEntity>,
        details: List<ActivityDetailEntity>,
        predictions: List<RacePredictionEntity>,
        weeks: Int,
        today: LocalDate,
    ): List<Pair<LocalDate, Mix>> {
        val current = DashboardStats.weekStart(today)
        return (weeks - 1 downTo 0).map { current.minusWeeks(it.toLong()) }.map { start ->
            start to period(activities, details, predictions, start.toString(), start.plusDays(6).toString())
        }
    }

    fun verdict(mix: Mix): String {
        if (mix.totalSec < MIN_SECONDS) return "Pas encore assez de sorties avec leurs tours pour juger."
        val easy = mix.easyPct
        val head = "$easy % du temps en facile, ${mix.moderatePct} % en modéré, ${mix.hardPct} % en dur"
        return when {
            easy > 92 -> "$head : presque tout en facile (normal en reprise ; sinon, peu de séances de qualité)."
            easy >= TARGET_LOW -> "$head : dans le repère ($TARGET_LOW à $TARGET_HIGH % de facile, ou un peu plus)."
            easy >= 70 -> "$head : un peu sous le repère ($TARGET_LOW à $TARGET_HIGH %) ; footings parfois trop rapides ?"
            else -> "$head : nettement sous le repère ($TARGET_LOW à $TARGET_HIGH %) ; footings probablement trop rapides, ou beaucoup de tempo."
        }
    }

    /** Ligne pour le coach (Suivi, bilan de bloc). */
    fun describe(mix: Mix): String? =
        if (mix.totalSec < MIN_SECONDS) null else "${verdict(mix)} (${mix.runs} sorties, ${DashboardStats.hm(mix.totalSec / 60)} classées d'après les tours et l'allure au seuil COROS)"
}
