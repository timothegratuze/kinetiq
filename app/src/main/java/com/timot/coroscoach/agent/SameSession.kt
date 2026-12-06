package com.timot.coroscoach.agent

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Fractionné comparé à la dernière séance de même structure (débrief, sans IA) : même nombre de répétitions,
 * chacune de distance ou de durée proche (± 10 %), à une allure moyenne proche (± 7 %, pour ne pas comparer un
 * seuil à une séance de VMA). Allure brute : celle de la ligne « Fractionné ».
 */
object SameSession {
    /** Recherche limitée aux 6 derniers mois. */
    const val LOOKBACK_DAYS = 180L
    private const val REP_TOLERANCE = 0.10
    private const val PACE_TOLERANCE = 0.07

    data class Previous(val date: String, val work: List<LapAnalysis.Lap>)

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    private fun close(a: Double, b: Double, tolerance: Double) = b > 0 && abs(a - b) / b <= tolerance

    private fun meanPace(work: List<LapAnalysis.Lap>): Double? = work.mapNotNull { it.paceSec }.takeIf { it.size == work.size }?.average()

    fun matches(current: List<LapAnalysis.Lap>, previous: List<LapAnalysis.Lap>): Boolean {
        if (current.isEmpty() || current.size != previous.size) return false
        val sameReps = current.zip(previous).all { (a, b) -> close(a.distanceM, b.distanceM, REP_TOLERANCE) || close(a.seconds, b.seconds, REP_TOLERANCE) }
        val pa = meanPace(current) ?: return false
        val pb = meanPace(previous) ?: return false
        return sameReps && close(pa, pb, PACE_TOLERANCE)
    }

    /** Séance de même structure la plus récente parmi [candidates] (antérieures à [date], dans les 6 mois). */
    fun find(current: List<LapAnalysis.Lap>, date: String, candidates: List<Previous>): Previous? {
        val from = runCatching { LocalDate.parse(date).minusDays(LOOKBACK_DAYS).toString() }.getOrNull() ?: return null
        return candidates.filter { it.date < date && it.date >= from && matches(current, it.work) }.maxByOrNull { it.date }
    }

    private fun cv(values: List<Double>): Double {
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size) / mean
    }

    /** « 6 × 1000 m », « 10 × 30 s » (la mesure la plus régulière des deux), sinon « 8 répétitions ». */
    fun structure(work: List<LapAnalysis.Lap>): String {
        val n = work.size
        val distances = work.map { it.distanceM }
        val durations = work.map { it.seconds }
        val byDistance = if (distances.all { it > 0 }) cv(distances) else Double.MAX_VALUE
        val byTime = cv(durations)
        return when {
            minOf(byDistance, byTime) >= 0.05 -> "$n répétitions"
            byDistance <= byTime -> {
                val mean = distances.average()
                val step = if (mean >= 1000) 100 else 50
                "$n × ${((mean / step).roundToInt() * step)} m"
            }
            else -> {
                val mean = durations.average()
                val rounded = if (mean < 120) (mean / 5).roundToInt() * 5 else (mean / 15).roundToInt() * 15
                val label = when {
                    rounded < 60 -> "$rounded s"
                    rounded % 60 == 0 -> "${rounded / 60} min"
                    else -> "${rounded / 60} min ${(rounded % 60).toString().padStart(2, '0')}"
                }
                "$n × $label"
            }
        }
    }

    private fun gap(now: Double, before: Double): String {
        val d = (now - before).roundToInt()
        return when {
            d < 0 -> "${-d} s/km plus rapide"
            d > 0 -> "$d s/km plus lent"
            else -> "même allure"
        }
    }

    /** Ligne du débrief ; null si une allure manque. */
    fun describe(current: List<LapAnalysis.Lap>, previous: Previous): String? {
        val now = meanPace(current) ?: return null
        val before = meanPace(previous.work) ?: return null
        val day = runCatching { LocalDate.parse(previous.date).format(DAY) }.getOrDefault(previous.date)
        val parts = mutableListOf("${Pace.format(before)} → ${Pace.format(now)}/km en moyenne (${gap(now, before)})")
        val hrNow = current.mapNotNull { it.hr }
        val hrBefore = previous.work.mapNotNull { it.hr }
        if (hrNow.size == current.size && hrBefore.size == previous.work.size) {
            parts += "FC moyenne ${hrBefore.average().roundToInt()} → ${hrNow.average().roundToInt()} bpm"
        }
        val lastNow = current.last().paceSec
        val lastBefore = previous.work.last().paceSec
        if (lastNow != null && lastBefore != null) parts += "dernière répétition ${Pace.format(lastBefore)} → ${Pace.format(lastNow)}/km"
        return "Même séance que le $day (${structure(current)}) : ${parts.joinToString(", ")}."
    }
}
