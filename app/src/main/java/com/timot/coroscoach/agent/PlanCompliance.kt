package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Prévu face à réalisé du bilan hebdo, sans IA : chaque séance du calendrier COROS des 7 derniers jours est rapprochée
 * d'une activité du même sport (d'après son nom, comme l'onglet Plan), le même jour, puis à un jour près (séance
 * décalée). Comparaison sur la durée estimée par COROS, à défaut la distance : à ±20 % la séance est faite comme
 * prévu, en dessous raccourcie, au-dessus allongée. L'intensité n'est pas jugée ici : le coach a les tours de chaque
 * séance. Natation : la distance d'abord (en km ou en mètres, « 900 m »), le temps passé à la piscine comptant les
 * pauses ; à défaut la durée.
 */
object PlanCompliance {
    const val DAYS = 7

    enum class Status { DONE, SHORTER, LONGER, MOVED, MISSED, TODAY }

    data class Item(val planned: PlanRow, val date: LocalDate, val status: Status, val done: ActivityLogEntity? = null)

    data class Report(val from: LocalDate, val to: LocalDate, val items: List<Item>, val unplanned: List<ActivityLogEntity>)

    private const val SHORT = 0.8
    private const val LONG = 1.2
    private val DISTANCE = Regex("""Distance:\s*([\d.]+)\s*km""")
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)

    private fun date(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** Distance en mètres (« 900 m », « 1200m ») ; « min » exclu. */
    private val METERS = Regex("""(\d+(?:[.,]\d+)?)\s*m\b""")

    /** Plus courte distance de natation lue : en deçà, c'est la longueur du bassin (« bassin 20 m »). */
    private const val SWIM_MIN_M = 100.0

    private fun swim(row: PlanRow) = PlanView.category(row) == DashboardStats.SportCategory.SWIM

    private fun plannedKm(row: PlanRow): Double? {
        DISTANCE.find(row.details)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0 }?.let { return it }
        if (!swim(row)) return null
        // Natation : distance en mètres, dans les détails du calendrier puis dans le nom.
        return listOf(row.details, row.title).firstNotNullOfOrNull { text ->
            METERS.findAll(text).mapNotNull { it.groupValues[1].replace(',', '.').toDoubleOrNull() }.filter { it >= SWIM_MIN_M }.maxOrNull()
        }?.let { it / 1000 }
    }

    private fun distanceRatio(row: PlanRow, a: ActivityLogEntity): Double? {
        val km = plannedKm(row) ?: return null
        return a.distanceKm?.takeIf { it > 0 }?.let { it / km }
    }

    /** Réalisé / prévu, sur la durée estimée, sinon la distance (natation : la distance d'abord) ; null si rien n'est comparable. */
    private fun ratio(row: PlanRow, a: ActivityLogEntity): Double? {
        if (swim(row)) distanceRatio(row, a)?.let { return it }
        val planned = KeyWeather.estimatedSeconds(row)?.takeIf { it > 0 }
        val done = a.durationSeconds?.takeIf { it > 0 }
        if (planned != null && done != null) return done.toDouble() / planned
        return distanceRatio(row, a)
    }

    fun compute(planned: List<PlanRow>, activities: List<ActivityLogEntity>, today: LocalDate): Report? {
        val from = today.minusDays(DAYS - 1L)
        fun inWindow(d: LocalDate?) = d != null && !d.isBefore(from) && !d.isAfter(today)
        val rows = planned.mapNotNull { r -> date(r.isoDate)?.takeIf(::inWindow)?.let { r to it } }.sortedBy { it.second }
        if (rows.isEmpty()) return null
        val pool = activities.filter { inWindow(date(it.date)) }.distinctBy { it.labelId }.toMutableList()

        fun take(row: PlanRow, day: LocalDate): ActivityLogEntity? {
            val best = pool.filter { it.date == day.toString() && PlanView.category(row) == DashboardStats.category(it.sport) }
                .minByOrNull { a -> ratio(row, a)?.let { abs(1 - it) } ?: 1.0 } ?: return null
            pool.remove(best)
            return best
        }

        // Le même jour pour toutes les séances d'abord ; une activité restante à un jour près = séance décalée.
        val sameDay = rows.map { (row, day) -> take(row, day) }
        val items = rows.mapIndexed { i, (row, day) ->
            val same = sameDay[i]
            val moved = if (same == null) take(row, day.plusDays(1)) ?: take(row, day.minusDays(1)) else null
            val done = same ?: moved
            val status = when {
                moved != null -> Status.MOVED
                done == null -> if (day == today) Status.TODAY else Status.MISSED
                else -> ratio(row, done).let { r ->
                    when {
                        r == null -> Status.DONE
                        r < SHORT -> Status.SHORTER
                        r > LONG -> Status.LONGER
                        else -> Status.DONE
                    }
                }
            }
            Item(row, day, status, done)
        }
        return Report(from, today, items, pool.sortedBy { it.date })
    }

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n > 1) many else one}"

    private fun compared(row: PlanRow, a: ActivityLogEntity): String? {
        if (swim(row)) {
            val km = plannedKm(row)
            val doneKm = a.distanceKm?.takeIf { it > 0 }
            if (km != null && doneKm != null) return "réalisé ${(doneKm * 1000).roundToInt()} m, prévu ${(km * 1000).roundToInt()} m"
        }
        val planned = KeyWeather.estimatedSeconds(row)?.takeIf { it > 0 }
        val done = a.durationSeconds?.takeIf { it > 0 }
        if (planned != null && done != null) return "réalisé ${PlanView.duration(done)}, prévu ${PlanView.duration(planned)}"
        val km = plannedKm(row) ?: return null
        val doneKm = a.distanceKm?.takeIf { it > 0 } ?: return null
        fun fr(v: Double) = String.format(Locale.FRENCH, "%.1f", v).removeSuffix(",0")
        return "réalisé ${fr(doneKm)} km, prévu ${fr(km)} km"
    }

    fun describe(report: Report): String = buildString {
        val counts = report.items.groupingBy { it.status }.eachCount()
        fun n(s: Status) = counts[s] ?: 0
        val parts = listOfNotNull(
            n(Status.DONE).takeIf { it > 0 }?.let { "${plural(it, "faite")} comme prévu" },
            n(Status.SHORTER).takeIf { it > 0 }?.let { plural(it, "raccourcie") },
            n(Status.LONGER).takeIf { it > 0 }?.let { plural(it, "allongée") },
            n(Status.MOVED).takeIf { it > 0 }?.let { plural(it, "décalée") },
            n(Status.MISSED).takeIf { it > 0 }?.let { plural(it, "non faite", "non faites") },
            n(Status.TODAY).takeIf { it > 0 }?.let { "${plural(it, "prévue", "prévues")} aujourd'hui" },
        )
        val extra = report.unplanned.size.takeIf { it > 0 }?.let { " ; ${plural(it, "activité")} hors plan" }.orEmpty()
        appendLine("Du ${report.from.format(DAY)} au ${report.to.format(DAY)} : ${plural(report.items.size, "séance prévue", "séances prévues")} (${parts.joinToString(", ")})$extra.")
        report.items.forEach { item ->
            val key = if (PlanView.isKey(item.planned)) " (séance clé)" else ""
            val status = when (item.status) {
                Status.DONE -> "faite"
                Status.SHORTER -> "raccourcie"
                Status.LONGER -> "allongée"
                Status.MOVED -> "décalée au ${LocalDate.parse(item.done!!.date).format(DAY)}"
                Status.MISSED -> "non faite"
                Status.TODAY -> "prévue aujourd'hui, pas encore faite"
            }
            val detail = item.done?.let { a -> compared(item.planned, a) }?.let { " ($it)" }.orEmpty()
            appendLine("- ${item.date.format(DAY)} « ${item.planned.title} »$key : $status$detail")
        }
        report.unplanned.forEach { a ->
            val length = a.durationSeconds?.takeIf { it > 0 }?.let { ", ${PlanView.duration(it)}" }.orEmpty()
            appendLine("- ${LocalDate.parse(a.date).format(DAY)} hors plan : « ${a.title} » (${a.sport}$length)")
        }
    }.trim()
}
