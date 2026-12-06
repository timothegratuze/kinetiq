package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Plan d'allure d'une course sur route (sans IA), d'après le temps visé (« 43:00 » ou une fourchette
 * « 43:00 - 43:30 ») : allure par km, passages, repère de départ, écart de la montre, météo prévue au départ.
 * Allure régulière : repère courant pour un 10 km ou plus, le départ trop rapide étant l'erreur la plus fréquente.
 * La montre mesure souvent environ 1 % de plus que la distance officielle (trajectoire réelle, GPS) : elle affiche
 * donc une allure un peu plus rapide que l'allure réelle.
 */
object RacePacing {
    /** Écart habituel de la distance GPS sur la distance officielle. */
    const val GPS_EXTRA = 0.01

    /** Allures plausibles (s/km) : au-delà, l'objectif n'est pas un temps de course à pied. */
    private const val MIN_PACE = 150
    private const val MAX_PACE = 600

    data class Plan(val distanceKm: Double, val fastSec: Int, val slowSec: Int) {
        val fastPace: Double get() = fastSec / distanceKm
        val slowPace: Double get() = slowSec / distanceKm
        val range: Boolean get() = slowSec != fastSec
    }

    private val TIME = Regex("""\d{1,2}:\d{2}:\d{2}|\d{1,2}\s*h\s*\d{0,2}|\d{1,3}:\d{2}""")

    /** Distance officielle des distances de référence (10 km, semi…), sinon celle de la course. */
    fun officialKm(km: Double): Double = RaceResults.Standard.of(km)?.km ?: km

    /** Temps visé (un seul, ou une fourchette), en secondes ; null si l'objectif n'est pas un temps. */
    fun goal(goal: String, km: Double): Pair<Int, Int>? {
        val plausible = { t: Int -> (t / km).roundToInt() in MIN_PACE..MAX_PACE }
        val times = TIME.findAll(goal).mapNotNull { RaceResults.goalSeconds(it.value, km) }.filter(plausible).take(2).toList()
        if (times.isEmpty()) return RaceResults.goalSeconds(goal, km)?.takeIf(plausible)?.let { it to it }
        return times.min() to times.max()
    }

    fun plan(race: RaceEntity): Plan? {
        if (!GoalSuggestion.isRoadRun(race) || GoalSuggestion.isCasual(race)) return null
        val km = race.distanceKm?.takeIf { it >= 3 } ?: return null
        val official = officialKm(km)
        val (fast, slow) = goal(race.goal, official) ?: return null
        return Plan(official, fast, slow)
    }

    private fun pace(sec: Double) = Pace.format(sec)

    private fun paces(p: Plan, factor: Double = 1.0): String =
        if (p.range) "${pace(p.fastPace * factor)} à ${pace(p.slowPace * factor)}/km" else "${pace(p.fastPace * factor)}/km"

    private fun time(p: Plan, km: Double): String {
        val fast = RaceResults.format((p.fastPace * km).roundToInt())
        return if (p.range) "$fast-${RaceResults.format((p.slowPace * km).roundToInt())}" else fast
    }

    /** Points de passage : chaque km jusqu'à 10 km, puis tous les 5 km, et l'arrivée. */
    fun marks(distanceKm: Double): List<Double> {
        val step = if (distanceKm <= 10.5) 1 else 5
        val whole = (step..ceil(distanceKm).toInt() step step).map { it.toDouble() }.filter { it < distanceKm - 0.05 }
        return whole + distanceKm
    }

    private fun km(value: Double): String =
        if (value % 1.0 == 0.0) "${value.toInt()} km" else "${String.format(Locale.FRENCH, "%.1f", value)} km"

    /** Conditions prévues au départ (heure habituelle des séances du week-end ou de la semaine). */
    data class Weather(val hour: Int, val temp: Double?, val feels: Double?, val wind: Double?, val gusts: Double?, val rainProb: Int?, val humidity: Int? = null)

    /**
     * Conditions et conseils au départ. Chaleur : correction de la table de Hadley ([HeatPace]) appliquée à l'allure
     * visée de [plan] ; sans humidité prévue, repère du ressenti (20 et 27 °C).
     */
    fun weather(w: Weather, plan: Plan? = null): String {
        val conditions = listOfNotNull(
            w.temp?.let { "${it.roundToInt()} °C" },
            w.wind?.let { "vent ${it.roundToInt()} km/h" + (w.gusts?.takeIf { g -> g >= it + 10 }?.let { g -> ", rafales ${g.roundToInt()}" } ?: "") },
            w.rainProb?.let { "pluie $it %" },
        ).joinToString(", ")
        val feels = w.feels ?: w.temp
        val heat = HeatPace.of(w.temp, w.humidity)
        val advice = buildList {
            when {
                heat?.tooHot == true -> add("trop chaud pour viser un temps (${heat.tempC.roundToInt()} °C, point de rosée ${heat.dewPointC.roundToInt()} °C ; table de Hadley) : cours aux sensations et à la FC")
                heat != null && heat.shown -> add(
                    "chaleur : allure à ralentir d'environ ${HeatPace.pctText(heat)} pour le même effort (point de rosée ${heat.dewPointC.roundToInt()} °C ; table de Hadley)" +
                        (plan?.let { ", soit ${paces(it, heat.factor)}" } ?: "") +
                        (if (feels != null && feels >= KeyWeather.HEAT_FEELS) " ; pilote aux sensations et à la FC plutôt qu'à l'allure" else ""),
                )
                heat != null -> {}
                feels == null -> {}
                feels >= KeyWeather.HEAT_FEELS -> add("chaleur : pars sur l'allure la plus lente de la fourchette et pilote aux sensations et à la FC plutôt qu'à l'allure")
                feels >= 20 -> add("un peu chaud : vise plutôt l'allure la plus lente de la fourchette")
            }
            if ((w.wind ?: 0.0) >= 25 || (w.gusts ?: 0.0) >= 40) add("vent : course à l'effort face au vent, abrite-toi dans un groupe, récupère le temps vent dans le dos")
            if ((w.rainProb ?: 0) >= KeyWeather.RAIN_PROB) add("pluie : prudence dans les virages et sur les marquages au sol")
        }
        val tail = if (advice.isEmpty()) "pas d'ajustement d'allure" else advice.joinToString(" ; ")
        return "Météo prévue vers ${w.hour} h : $conditions ; $tail (l'heure de départ réelle peut changer la donne)."
    }

    /** Texte du plan (écran Courses, briefing de course). */
    fun describe(p: Plan, weather: Weather? = null): String = buildString {
        appendLine("Allure visée : ${paces(p)} (${time(p, p.distanceKm)} sur ${km(p.distanceKm)}).")
        appendLine("Passages : " + marks(p.distanceKm).joinToString(" · ") { "${km(it)} ${time(p, it)}" } + ".")
        appendLine("Départ : le 1er km pas plus vite que l'allure visée (l'élan du départ fait souvent partir trop vite) ; allure régulière ensuite, accélère sur le dernier km si tu le peux.")
        appendLine("Sur la montre : vise ${paces(p, 1 - GPS_EXTRA)} à l'allure affichée, car elle mesure souvent environ 1 % de plus que la distance officielle (trajectoire, GPS) ; fie-toi aux passages aux panneaux kilométriques.")
        weather?.let { appendLine(weather(it, p)) }
    }.trim()
}
