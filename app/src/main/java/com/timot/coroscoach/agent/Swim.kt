package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.SwimSessionEntity
import com.timot.coroscoach.mcp.CorosMcpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.ceil

/**
 * Tours d'une séance de piscine (`queryActivityLapData`, sport 300) → résumé du suivi natation, sans IA.
 *
 * Réponse du MCP officiel : JSON avec `lapGroups`, distances en cm, temps en s, `strokes` et `avgSwolf` par longueur.
 * - Depuis la mise à jour du 17/12/2026 (constaté le 23/12/2026) : type 1 = tout dans l'ordre, chaque étape de la séance
 *   structurée après ses longueurs (`mode` 0 longueur, 2 travail, 3 repos, 4 échauffement, 5 retour au calme) ; bassin
 *   absent, c'est la distance d'une longueur.
 * - Avant (sondée le 24/11/2026) : type 1 = longueurs (et repos de fin), type 2 = étapes, type 3 = tout dans l'ordre
 *   (longueurs, éducatifs, repos) ; `lapDistance` 2000 = bassin de 20 m.
 *
 * **Pas de type de nage** : le SWOLF de référence est la médiane de la meilleure moitié des longueurs (le crawl tant
 * qu'il domine la séance), et une longueur compte comme du crawl quand son SWOLF reste à 20 % de cette référence (la
 * brasse est au-delà).
 */
object SwimParser {
    /** 2 : distance sans pause mesurée hors échauffement ; 3 : hors retour au calme aussi ; 4 : format du 17/12/2026. */
    const val VERSION = 4
    /** Sport COROS de la natation en piscine. */
    const val SPORT_TYPE = 300
    private const val MIN_LENGTHS = 4
    private const val CRAWL_MARGIN = 1.2

    /** [mode] : 0 pour une longueur, sinon étape de la séance (format du 17/12/2026). */
    data class Lap(val distanceCm: Double, val seconds: Double, val strokes: Int, val swolf: Int, val mode: Int = 0)

    private val json = Json { ignoreUnknownKeys = true }

    fun isPool(a: ActivityLogEntity): Boolean =
        a.sportType == SPORT_TYPE.toString() || (a.sportType == null && DashboardStats.category(a.sport) == DashboardStats.SportCategory.SWIM && "open" !in a.sport.lowercase())

    /** Groupes de tours par type, ou null si la réponse n'est pas le JSON attendu. */
    fun groups(text: String): Map<Int, Pair<Double?, List<Lap>>>? = runCatching {
        val root = json.parseToJsonElement(text.trim()).jsonObject
        root["lapGroups"]!!.jsonArray.associate { g ->
            val o = g.jsonObject
            val type = o["type"]!!.jsonPrimitive.intOrNull ?: -1
            val pool = o["lapDistance"]?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 }?.div(100)
            type to (pool to o["laps"]!!.jsonArray.map { lap(it.jsonObject) })
        }
    }.getOrNull()

    private fun lap(o: JsonObject): Lap {
        fun num(k: String) = o[k]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
        return Lap(num("distance"), num("time"), num("strokes").toInt(), num("avgSwolf").toInt(), num("mode").toInt())
    }

    private fun Lap.isLength() = distanceCm > 0 && strokes > 0 && swolf > 0

    /** Médiane du SWOLF de la meilleure moitié des longueurs ; null sous [MIN_LENGTHS] longueurs. */
    fun reference(lengths: List<Lap>): Double? {
        val sorted = lengths.filter { it.isLength() }.map { it.swolf.toDouble() }.sorted()
        if (sorted.size < MIN_LENGTHS) return null
        val half = sorted.take(ceil(sorted.size / 2.0).toInt())
        return if (half.size % 2 == 1) half[half.size / 2] else (half[half.size / 2 - 1] + half[half.size / 2]) / 2
    }

    /**
     * Plus longue distance (m) nagée sans pause en longueurs de crawl : suite de longueurs consécutives (type 3, dans
     * l'ordre), coupée par un repos, un éducatif (sans mouvements comptés) ou une longueur trop lente pour du crawl.
     */
    fun longestContinuous(all: List<Lap>, reference: Double?): Double {
        val limit = reference?.times(CRAWL_MARGIN) ?: Double.MAX_VALUE
        var best = 0.0
        var run = 0.0
        all.forEach { l ->
            if (l.isLength() && l.swolf <= limit) run += l.distanceCm else run = 0.0
            if (run > best) best = run
        }
        return best / 100
    }

    /**
     * Tours dans l'ordre sans l'échauffement ni le retour au calme, pour que la distance sans pause mesure la série
     * principale. Séance structurée (type 2, une ligne par étape nagée ou repos) : la première étape nagée est
     * l'échauffement (dès deux étapes nagées), la dernière le retour au calme (dès trois). Séance libre : tout compte.
     */
    fun mainSet(ordered: List<Lap>, steps: List<Lap>?): List<Lap> {
        val swum = steps.orEmpty().filter { it.distanceCm > 0 }
        if (swum.size < 2) return ordered
        val head = covering(ordered, swum.first().distanceCm)
        val tail = if (swum.size >= 3) covering(ordered.asReversed(), swum.last().distanceCm) else 0
        return ordered.drop(head).dropLast(tail)
    }

    /** Nombre de tours, pris depuis le début de [laps], qu'il faut pour couvrir [cm]. */
    private fun covering(laps: List<Lap>, cm: Double): Int {
        var covered = 0.0
        var n = 0
        while (n < laps.size && covered < cm) covered += laps[n++].distanceCm
        return n
    }

    fun summarize(activity: ActivityLogEntity, text: String): SwimSessionEntity? {
        val g = groups(text) ?: return null
        val (pool, laps) = g[1] ?: return null
        val steps = laps.filter { it.mode != 0 }
        val lengths = laps.filter { it.mode == 0 && it.isLength() }
        val ref = reference(lengths)
        // Étapes mêlées aux longueurs : une étape nagée récapitule ses longueurs, un repos ou un éducatif coupe la suite.
        val ordered = if (steps.isEmpty()) mainSet(g[3]?.second ?: laps, g[2]?.second) else mainSet(laps.filter { it.mode == 0 || it.distanceCm <= 0 }, steps)
        return SwimSessionEntity(
            labelId = activity.labelId,
            date = activity.date,
            poolLengthM = pool ?: lengths.groupingBy { it.distanceCm / 100 }.eachCount().maxByOrNull { it.value }?.key,
            lengths = lengths.size,
            crawlLengths = ref?.let { r -> lengths.count { it.swolf <= r * CRAWL_MARGIN } } ?: 0,
            swolfCrawl = ref,
            longestContinuousM = longestContinuous(ordered, ref),
            parser = VERSION,
        )
    }
}

/** Récupère les tours des séances de piscine absentes du cache local ou calculées par une version antérieure. */
class SwimSync(
    private val mcp: CorosMcpClient,
    private val db: CoachDatabase,
) {
    suspend fun enrich(since: String, max: Int = 20): Int {
        val known = db.swim().ids(SwimParser.VERSION).toSet()
        val pending = db.metrics().activitiesSince(since)
            .filter { it.labelId !in known && SwimParser.isPool(it) }
            .sortedByDescending { it.date }
            .take(max)
        if (pending.isEmpty()) return 0
        val sessions = pending.mapInParallel { a ->
            mcp.callForActivity(StrengthSync.LAP_TOOL, a)?.takeUnless(LiveActivity::inProgress)?.let { SwimParser.summarize(a, it) }
        }.filterNotNull()
        if (sessions.isNotEmpty()) db.swim().upsert(sessions)
        return sessions.size
    }
}

/** Suivi natation (Suivi › Volume › Natation, contexte du coach), sans IA. */
object SwimStats {
    /** Bassin le plus fréquent : le SWOLF ne se compare que dans un même bassin. */
    fun mainPool(sessions: List<SwimSessionEntity>): Double? =
        sessions.mapNotNull { it.poolLengthM }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    /** Séances avec un SWOLF de référence, dans le bassin le plus fréquent, de la plus ancienne à la plus récente. */
    fun swolfSessions(sessions: List<SwimSessionEntity>): List<SwimSessionEntity> {
        val pool = mainPool(sessions)
        return sessions.filter { it.swolfCrawl != null && (pool == null || it.poolLengthM == pool) }.sortedBy { it.date }
    }

    /** Une ligne par séance pour le coach : distance, SWOLF de référence, distance sans pause. */
    fun line(s: SwimSessionEntity, distanceM: Double?): String = buildString {
        append("${s.date} natation")
        distanceM?.let { append(" ${it.fr(0)} m") }
        s.poolLengthM?.let { append(" (bassin ${it.fr(0)} m)") }
        append(", ${s.lengths} longueurs")
        s.swolfCrawl?.let { append(", SWOLF de référence ${it.fr(0)} (médiane de la meilleure moitié des longueurs)") }
        append(", ${s.longestContinuousM.fr(0)} m de crawl sans pause")
    }
}
