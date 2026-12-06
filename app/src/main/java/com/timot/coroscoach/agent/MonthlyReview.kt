package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.DashboardStats.SportCategory
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bilan mensuel ou de cycle : chiffres calculés sur le téléphone (volume par sport, charge, forme) pour la période
 * et la période précédente de même durée. Le coach (modèle principal) les commente sans relire l'historique COROS.
 * Du 1er au 3 du mois : le mois civil écoulé ; sinon les 4 dernières semaines.
 */
object MonthlyReview {
    /** Historique lu pour le bilan (période + période précédente) et la charge (7 semaines). */
    const val HISTORY_DAYS = 120L

    data class Period(val from: LocalDate, val to: LocalDate, val label: String, val title: String = label) {
        val days: Long get() = ChronoUnit.DAYS.between(from, to) + 1
        fun previous(): Period = Period(from.minusDays(days), from.minusDays(1), "période précédente")
        fun contains(date: String) = date >= from.toString() && date <= to.toString()
    }

    private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH)
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    fun periodFor(date: LocalDate): Period =
        if (date.dayOfMonth <= 3) {
            val first = date.withDayOfMonth(1).minusMonths(1)
            Period(first, first.plusMonths(1).minusDays(1), first.format(MONTH))
        } else {
            val from = date.minusDays(27)
            Period(from, date, "4 semaines du ${from.format(DAY)} au ${date.format(DAY)}", "cycle au ${date.format(DAY)}")
        }

    data class Totals(
        val hours: Map<SportCategory, Double>,
        val km: Map<SportCategory, Double>,
        val sessions: Int,
        val longestRunKm: Double?,
        val longestRideKm: Double?,
        val strengthSessions: Int,
        val tonnageKg: Double,
        val sessionLoad: Int,
        val hrv: Double?,
        val restingHr: Double?,
        val sleepMinutes: Double?,
        val rpe: Double?,
    ) {
        val totalHours: Double get() = hours.values.sum()
    }

    fun totals(
        period: Period,
        activities: List<ActivityLogEntity>,
        metrics: List<DailyMetricEntity>,
        debriefs: List<ActivityDebriefEntity>,
        strength: List<StrengthSessionEntity>,
    ): Totals {
        val inPeriod = activities.filter { period.contains(it.date) }
        val bySport = inPeriod.groupBy { DashboardStats.category(it.sport) }
        val days = metrics.filter { period.contains(it.date) }
        val rpe = debriefs.mapNotNull { d -> d.rpe?.let { d.labelId to it } }.toMap()
        val load = LoadMonitor.daily(activities, rpe, period.from, period.to, strength).sumOf { it.load }
        fun longest(c: SportCategory) = bySport[c]?.mapNotNull { it.distanceKm }?.maxOrNull()
        return Totals(
            hours = bySport.mapValues { (_, list) -> list.sumOf { (it.durationSeconds ?: 0) / 3600.0 } },
            km = bySport.mapValues { (_, list) -> list.sumOf { it.distanceKm ?: 0.0 } },
            sessions = inPeriod.size,
            longestRunKm = longest(SportCategory.RUN),
            longestRideKm = longest(SportCategory.BIKE),
            strengthSessions = bySport[SportCategory.STRENGTH]?.size ?: 0,
            tonnageKg = strength.filter { period.contains(it.date) }.sumOf { it.tonnageKg },
            sessionLoad = load.roundToInt(),
            hrv = days.mapNotNull { it.hrv }.takeIf { it.isNotEmpty() }?.average(),
            restingHr = days.mapNotNull { it.restingHr }.takeIf { it.isNotEmpty() }?.average(),
            sleepMinutes = days.mapNotNull { it.sleepMinutes }.takeIf { it.isNotEmpty() }?.average(),
            rpe = debriefs.filter { period.contains(it.date) }.mapNotNull { it.rpe }.takeIf { it.isNotEmpty() }?.average(),
        )
    }


    private fun vs(now: Double?, before: Double?, decimals: Int = 0, unit: String = ""): String? {
        now ?: return null
        return now.fr(decimals) + unit + (before?.let { " (avant : ${it.fr(decimals)}$unit)" } ?: "")
    }

    /** Bloc « Bilan chiffré » du contexte du coach. */
    fun facts(period: Period, now: Totals, before: Totals): String = buildString {
        appendLine("Période : ${period.label} (du ${period.from} au ${period.to}), comparée aux ${period.days} jours précédents.")
        appendLine("- Volume : ${vs(now.totalHours, before.totalHours, 1, " h")} ; ${now.sessions} séances (avant : ${before.sessions})")
        listOf(SportCategory.RUN, SportCategory.BIKE, SportCategory.SWIM).forEach { c ->
            val h = now.hours[c] ?: return@forEach
            val km = now.km[c] ?: 0.0
            appendLine("- ${c.label} : ${km.fr()} km, ${h.fr(1)} h (avant : ${(before.km[c] ?: 0.0).fr()} km, ${(before.hours[c] ?: 0.0).fr(1)} h)")
        }
        now.longestRunKm?.let { appendLine("- Plus longue course : ${it.fr(1)} km") }
        now.longestRideKm?.let { appendLine("- Plus longue sortie vélo : ${it.fr()} km") }
        if (now.strengthSessions > 0) {
            appendLine("- Muscu : ${now.strengthSessions} séances (avant : ${before.strengthSessions})" + if (now.tonnageKg > 0) ", tonnage ${(now.tonnageKg / 1000).fr(1)} t (avant : ${(before.tonnageKg / 1000).fr(1)} t)" else "")
        }
        (now.hours[SportCategory.OTHER])?.let { appendLine("- Autres sports : ${it.fr(1)} h") }
        appendLine("- Charge de séance (durée × RPE) : ${now.sessionLoad} (avant : ${before.sessionLoad})")
        vs(now.hrv, before.hrv, unit = " ms")?.let { appendLine("- VFC moyenne : $it") }
        vs(now.restingHr, before.restingHr, unit = " bpm")?.let { appendLine("- FC repos moyenne : $it") }
        now.sleepMinutes?.let { m -> appendLine("- Sommeil moyen : ${DashboardStats.hm(m)}" + (before.sleepMinutes?.let { " (avant : ${DashboardStats.hm(it)})" } ?: "")) }
        vs(now.rpe, before.rpe, 1)?.let { appendLine("- RPE moyen des séances débriefées : $it") }
    }.trim()
}
