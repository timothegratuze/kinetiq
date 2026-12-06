package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import java.time.LocalDate
import java.util.Locale
import kotlin.math.sqrt

/**
 * Point à travailler pour la course visée (sans IA) : trois qualités mesurées sur les 8 dernières semaines, chacune
 * face à un repère déjà utilisé par l'app, puis la première sous son repère dans l'ordre qui compte pour la distance.
 * VO2max, seuil et économie déterminent la performance d'endurance (Joyner et Coyle 2008) ; plus la course est
 * longue, plus l'endurance aérobie pèse. Piste, pas un diagnostic : repères de terrain, et l'économie de course
 * n'est pas mesurée.
 */
object Limiter {
    const val WEEKS = 8L

    /** Régularité des répétitions (coefficient de variation de l'allure), repère de l'analyse des tours. */
    const val REGULAR_CV = 3.0

    /** Découplage FC / allure des sorties d'au moins 45 min, repère de l'analyse des tours. */
    const val DECOUPLING = 5.0

    private const val MIN_SESSIONS = 2

    /** Répétitions de même distance ou de même durée (à 5 % près) : un format pyramidal n'est pas jugé. */
    private const val UNIFORM_CV = 0.05

    enum class Axis(val label: String) {
        REPEATS("Tenue des répétitions"),
        AEROBIC("Endurance aérobie"),
        EASY("Répartition de l'intensité"),
    }

    enum class Level(val label: String) { GOOD("bon"), WORK("à travailler"), UNKNOWN("pas assez de données") }

    data class Factor(val axis: Axis, val level: Level, val text: String)

    data class Assessment(val race: RaceEntity, val standard: RaceResults.Standard, val factors: List<Factor>) {
        /** Première qualité sous son repère, dans l'ordre de la distance. */
        val main: Factor? get() = factors.firstOrNull { it.level == Level.WORK }

        /** Au moins une qualité mesurée : sinon rien à transmettre au coach. */
        val informative: Boolean get() = factors.any { it.level != Level.UNKNOWN }
    }

    /** Ordre d'importance selon la distance : qualité du travail rapide sur 5 et 10 km, endurance au-delà. */
    fun order(standard: RaceResults.Standard): List<Axis> = when (standard) {
        RaceResults.Standard.FIVE, RaceResults.Standard.TEN -> listOf(Axis.REPEATS, Axis.AEROBIC, Axis.EASY)
        RaceResults.Standard.HALF -> listOf(Axis.AEROBIC, Axis.REPEATS, Axis.EASY)
        RaceResults.Standard.MARATHON -> listOf(Axis.AEROBIC, Axis.EASY, Axis.REPEATS)
    }

    private fun cv(values: List<Double>): Double {
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size) / mean
    }

    private fun median(values: List<Double>): Double = values.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

    private fun pct(v: Double) = String.format(Locale.FRENCH, "%.1f", v) + " %"

    private fun signed(v: Double) = (if (v > 0) "+" else "") + pct(v)

    /** Régularité (CV %) et perte d'allure de la 2e moitié (%) d'un fractionné ; null s'il n'est pas jugeable. */
    fun repeats(laps: List<LapAnalysis.Lap>): Pair<Double, Double>? {
        val work = LapAnalysis.workLaps(laps)
        val paces = work.mapNotNull { it.paceSec }
        if (work.size < 4 || paces.size != work.size) return null
        val uniform = (work.all { it.distanceM > 0 } && cv(work.map { it.distanceM }) < UNIFORM_CV) || cv(work.map { it.seconds }) < UNIFORM_CV
        if (!uniform) return null
        val half = paces.size / 2
        val fade = (paces.takeLast(half).average() / paces.take(half).average() - 1) * 100
        return cv(paces) * 100 to fade
    }

    private fun isRun(a: ActivityLogEntity) = DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN

    fun assess(
        races: List<RaceEntity>,
        activities: List<ActivityLogEntity>,
        details: List<ActivityDetailEntity>,
        predictions: List<RacePredictionEntity>,
        today: LocalDate,
    ): Assessment? {
        val race = Trajectory.target(races, today) ?: return null
        val standard = RaceResults.Standard.of(race.distanceKm) ?: return null
        val from = today.minusWeeks(WEEKS).toString()
        val to = today.toString()
        val runs = activities.filter { isRun(it) && it.date >= from && it.date <= to }.map { it.labelId }.toSet()
        val recent = details.filter { it.labelId in runs }

        val reps = recent.mapNotNull { d -> d.laps?.let { repeats(LapAnalysis.decode(it)) } }
        val repeatsFactor = if (reps.size < MIN_SESSIONS) {
            Factor(Axis.REPEATS, Level.UNKNOWN, "moins de $MIN_SESSIONS fractionnés à répétitions égales avec leurs tours")
        } else {
            val regularity = median(reps.map { it.first })
            val fade = median(reps.map { it.second })
            // Irrégulier parce qu'il ralentit : une accélération voulue (progressif) n'est pas un défaut.
            val level = if (regularity >= REGULAR_CV && fade > 0) Level.WORK else Level.GOOD
            Factor(Axis.REPEATS, level, "régularité médiane ${pct(regularity)} (repère < ${REGULAR_CV.toInt()} %), 2e moitié ${signed(fade)} d'allure, sur ${reps.size} fractionnés")
        }

        val decoupling = recent.mapNotNull { it.decouplingPct }
        val aerobicFactor = if (decoupling.size < MIN_SESSIONS) {
            Factor(Axis.AEROBIC, Level.UNKNOWN, "moins de $MIN_SESSIONS sorties continues d'au moins 45 min avec leurs tours")
        } else {
            val m = median(decoupling)
            Factor(Axis.AEROBIC, if (m < DECOUPLING) Level.GOOD else Level.WORK, "découplage FC / allure médian ${pct(m)} sur ${decoupling.size} sorties d'au moins 45 min (repère < ${DECOUPLING.toInt()} %)")
        }

        val mix = IntensityMix.period(activities, details, predictions, from, to)
        val easyFactor = if (mix.totalSec < 3600) {
            Factor(Axis.EASY, Level.UNKNOWN, "moins d'une heure de course classée d'après les tours")
        } else {
            Factor(
                Axis.EASY,
                if (mix.easyPct >= IntensityMix.TARGET_LOW) Level.GOOD else Level.WORK,
                "${mix.easyPct} % du temps de course en facile (repère ${IntensityMix.TARGET_LOW} à ${IntensityMix.TARGET_HIGH} %)",
            )
        }
        val byAxis = listOf(repeatsFactor, aerobicFactor, easyFactor).associateBy { it.axis }
        return Assessment(race, standard, order(standard).map { byAxis.getValue(it) })
    }

    /** Titre court de la carte Suivi. */
    fun headline(a: Assessment): String =
        a.main?.let { "À travailler pour ${a.race.name} : ${it.axis.label.lowercase(Locale.FRENCH)}." }
            ?: if (a.factors.all { it.level == Level.UNKNOWN }) "Pas encore assez de séances avec leurs tours pour juger."
            else "Aucune qualité mesurée sous son repère pour ${a.race.name}."

    fun lines(a: Assessment): List<String> = a.factors.map { "${it.axis.label} : ${it.text} — ${it.level.label}." }

    /** Texte pour le coach. */
    fun describe(a: Assessment): String = buildString {
        appendLine("${a.race.name} (${a.race.date}, ${a.standard.label}), 8 dernières semaines, qualités dans l'ordre d'importance pour la distance :")
        lines(a).forEach { appendLine("- $it") }
        append(
            a.main?.let { "Point à travailler : ${it.axis.label.lowercase(Locale.FRENCH)} (première qualité sous son repère)." }
                ?: "Aucune qualité mesurée sous son repère.",
        )
    }
}
