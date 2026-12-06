package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.PlanFrameEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Recalage des allures, sans IA : l'allure moyenne des fractions de chaque séance clé (tours de travail de la montre)
 * face à l'allure prévue, lue dans le nom de la séance (« @ 4:20-4:28 ») ou dans la séance écrite par l'app. À 2 % près
 * la séance est dans la cible ; trois séances clés de suite dans le même sens proposent de décaler le seuil de 3 s/km
 * (6 au plus), à accepter dans l'app. Le recalage accepté est gardé dans la charpente et repris par les allures de
 * référence, le correcteur et le brief d'Argon. Séance par forte chaleur écartée (table de Hadley, météo relue à
 * l'heure habituelle, seulement les semaines où le brief du dimanche a prévu de la chaleur). Le froid, sans effet
 * comparable hors extrêmes, n'est pas traité.
 */
object PaceDrift {
    const val TOLERANCE = 0.02
    const val STREAK = 3
    const val STEP_SEC = 3
    const val MAX_SEC = 6
    const val DAYS = 56L

    enum class Direction(val label: String) {
        FASTER("plus rapides que prévu"),
        SLOWER("plus lentes que prévu"),
        ON_TARGET("dans la cible"),
    }

    data class Check(val date: LocalDate, val title: String, val lowSec: Int, val highSec: Int, val actualSec: Int, val direction: Direction)

    data class Proposal(val direction: Direction, val offsetSec: Int, val checks: List<Check>) {
        val signature: String get() = checks.joinToString(",") { it.date.toString() }
    }

    private const val STRIDE_SECONDS = 30
    private const val STRIDE_METERS = 200
    private val COROS_DATE = DateTimeFormatter.BASIC_ISO_DATE

    /** « @ 4:18-4:22 », « à 4:05 », « 4:10-4:15/km » : allure ou fourchette écrite dans le nom. */
    private val TITLE_PACE = Regex(
        """(?:@|(?<!\p{L})à)\s*(\d:[0-5]\d)(?:\s*[-–]\s*(\d:[0-5]\d))?(?![\d:])|(?<![\d:])(\d:[0-5]\d)(?:\s*[-–]\s*(\d:[0-5]\d))?\s*/\s*km""",
        RegexOption.IGNORE_CASE,
    )
    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }

    /** Allure prévue des fractions (s/km, la plus rapide puis la plus lente) : nom de la séance, sinon ses sections. */
    fun range(title: String, args: JsonObject?): Pair<Int, Int>? {
        TITLE_PACE.find(title)?.let { m ->
            val from = m.groupValues[1].ifEmpty { m.groupValues[3] }
            val to = m.groupValues[2].ifEmpty { m.groupValues[4] }
            val paces = listOfNotNull(FitnessParser.seconds(from), to.takeIf { it.isNotEmpty() }?.let(FitnessParser::seconds))
                .filter { it in 150..600 }
            if (paces.isNotEmpty()) return paces.min() to paces.max()
        }
        val course = args?.get("course") as? JsonObject ?: return null
        val paces = mutableListOf<Int>()
        fun walk(sections: JsonArray?) {
            sections.orEmpty().forEach { e ->
                val s = e as? JsonObject ?: return@forEach
                if (s["sets"] is JsonArray || (s["intervalGroup"] as? JsonPrimitive)?.booleanOrNull == true) return@forEach walk(s["sets"] as? JsonArray)
                val value = s.int("targetValue") ?: return@forEach
                val stride = (s.int("targetType") == 2 && value <= STRIDE_SECONDS) || (s.int("targetType") == 1 && value <= STRIDE_METERS)
                if (s.int("sectionType") != 2 || stride || s.int("intensityType") != 2) return@forEach
                paces += listOfNotNull(s.int("intensityValueStart"), s.int("intensityValueEnd")).filter { it > 0 }
            }
        }
        walk(course["sections"] as? JsonArray)
        return paces.takeIf { it.isNotEmpty() }?.let { it.min() to it.max() }
    }

    /** Écart d'allure entre deux groupes de tours pour séparer le travail du reste (bloc continu, tours au km). */
    const val BLOCK_GAP = 0.08
    const val BLOCK_MIN_SECONDS = 600.0

    /**
     * Tours de travail : fractions courtes ([LapAnalysis.workLaps]), sinon le groupe de tours le plus rapide quand un
     * écart d'au moins 8 % le sépare des autres et qu'il dure 10 min ou plus. Couvre les blocs continus (2 x 20 min en
     * étapes de la montre) et les séances courues en tours au km.
     */
    fun work(laps: List<LapAnalysis.Lap>): List<LapAnalysis.Lap> {
        LapAnalysis.workLaps(laps).takeIf { it.isNotEmpty() }?.let { return it }
        val timed = laps.filter { (it.paceSec ?: 0.0) > 0 && it.distanceM >= 150 && it.seconds >= 25 }
        val paces = timed.mapNotNull { it.paceSec }.sorted()
        if (paces.size < 2) return emptyList()
        val (gap, cut) = paces.zipWithNext().map { (a, b) -> b / a - 1 to a }.maxBy { it.first }
        if (gap < BLOCK_GAP) return emptyList()
        val fast = timed.filter { it.paceSec!! <= cut }
        return fast.takeIf { f -> f.sumOf { it.seconds } >= BLOCK_MIN_SECONDS && f.size < timed.size } ?: emptyList()
    }

    /** Fractions de la séance face à l'allure prévue ; null sans fractions repérées dans les tours. */
    fun check(date: LocalDate, title: String, range: Pair<Int, Int>, laps: List<LapAnalysis.Lap>): Check? {
        val work = work(laps).filter { it.distanceM > 0 }.ifEmpty { return null }
        val actual = (work.sumOf { it.seconds } / (work.sumOf { it.distanceM } / 1000)).toInt()
        val (low, high) = range
        val direction = when {
            actual < low * (1 - TOLERANCE) -> Direction.FASTER
            actual > high * (1 + TOLERANCE) -> Direction.SLOWER
            else -> Direction.ON_TARGET
        }
        return Check(date, title, low, high, actual, direction)
    }

    /**
     * Les [STREAK] dernières séances vérifiées depuis le dernier recalage vont dans le même sens : nouveau décalage du
     * seuil ([currentOffset] ± 3 s/km, borné à ±6). Null sinon, ou si l'athlète l'a déjà écarté.
     */
    fun propose(checks: List<Check>, currentOffset: Int, since: LocalDate?, dismissed: String?): Proposal? {
        val last = checks.filter { since == null || it.date.isAfter(since) }.sortedBy { it.date }.takeLast(STREAK)
        if (last.size < STREAK) return null
        val direction = last.first().direction
        if (direction == Direction.ON_TARGET || last.any { it.direction != direction }) return null
        val next = (currentOffset + if (direction == Direction.FASTER) -STEP_SEC else STEP_SEC).coerceIn(-MAX_SEC, MAX_SEC)
        if (next == currentOffset) return null
        return Proposal(direction, next, last).takeIf { it.signature != dismissed }
    }

    /**
     * Séances de course des 8 dernières semaines avec leurs tours, face à leur allure prévue. [hot] : chaleur à l'heure
     * de la séance (séance écartée) ; consultée seulement les semaines où la charpente n'a pas exclu la chaleur.
     */
    suspend fun checks(db: CoachDatabase, today: LocalDate, hot: suspend (LocalDate) -> Boolean = { false }): List<Check> {
        val weeks = db.frames().active()?.let { db.frames().weeks(it.id) }.orEmpty().associateBy { it.weekStart }
        val since = today.minusDays(DAYS).toString()
        val details = db.details().between(since, today.toString()).associateBy { it.labelId }
        val written = db.actions().executedWrites().mapNotNull { a ->
            val args = runCatching { json.parseToJsonElement(a.argumentsJson).jsonObject }.getOrNull() ?: return@mapNotNull null
            val date = (args["date"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { LocalDate.parse(it, COROS_DATE) }.getOrNull() } ?: return@mapNotNull null
            date.toString() to args
        }.groupBy({ it.first }, { it.second })
        return db.metrics().activitiesBetween(since, today.toString())
            .filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN }
            .mapNotNull { a ->
                val laps = LapAnalysis.decode(details[a.labelId]?.laps).ifEmpty { return@mapNotNull null }
                val range = range(a.title, null) ?: written[a.date]?.firstNotNullOfOrNull { range("", it) } ?: return@mapNotNull null
                val date = LocalDate.parse(a.date)
                val check = check(date, a.title, range, laps) ?: return@mapNotNull null
                // Brief du dimanche sans chaleur prévue : pas de météo à relire.
                val heatPossible = weeks[PlanRules.monday(date).toString()]?.heatExpected != false
                check.takeUnless { heatPossible && runCatching { hot(date) }.getOrDefault(false) }
            }
    }

    /** Proposition de recalage pour la charpente active ; null sans charpente ou sans tendance. */
    suspend fun proposal(db: CoachDatabase, frame: PlanFrameEntity?, today: LocalDate, hot: suspend (LocalDate) -> Boolean = { false }): Proposal? {
        frame ?: return null
        return propose(checks(db, today, hot), frame.paceOffsetSec ?: 0, frame.paceOffsetDate?.let(LocalDate::parse), frame.paceDriftDismissed)
    }
}
