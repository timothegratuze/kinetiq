package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Séance clé course ou vélo prévue aujourd'hui et absente de COROS le soir (tâche du soir, sans IA). La notification
 * propose de l'adapter avec le coach : le serveur COROS ne permet ni de déplacer ni de supprimer une séance, le coach
 * transforme donc une séance des jours suivants. Faite : une activité du même sport le jour même, ou une séance clé
 * de ce sport la veille (faite en avance). Le jour d'une course, rien n'est signalé (le débrief de course s'en charge).
 */
object MissedSession {
    data class Missed(val row: PlanRow, val date: LocalDate) {
        val key: String get() = "missed:$date:${row.title}"
    }

    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)

    fun find(plan: List<PlanRow>, activities: List<ActivityLogEntity>, races: List<RaceEntity>, date: LocalDate): List<Missed> {
        if (races.any { !it.dismissed && it.date == date.toString() }) return emptyList()
        val sameDay = activities.filter { it.date == date.toString() }.map { DashboardStats.category(it.sport) }.toSet()
        val early = activities.filter { it.date == date.minusDays(1).toString() && KeySession.matches(it.title, it.durationSeconds, runOrBike = true) }
            .map { DashboardStats.category(it.sport) }.toSet()
        return KeyWeather.keySessions(plan, date).mapNotNull { p ->
            val category = PlanView.category(p.row)
            if (category in sameDay || category in early) null else Missed(p.row, date)
        }
    }

    fun describe(m: Missed, today: LocalDate): String =
        "« ${m.row.title} », prévue ${KeyWeather.dayLabel(m.date, today)}, n'apparaît pas dans COROS."

    /** Message prérempli pour le coach (modifiable ; rien n'est envoyé sans validation). */
    fun draft(missed: List<Missed>, today: LocalDate): String = buildString {
        appendLine("Je n'ai pas fait ma séance clé :")
        missed.forEach { appendLine("- ${KeyWeather.dayLabel(it.date, today)} (${it.date.format(DAY)}) : « ${it.row.title} »") }
        appendLine("Raison : à préciser.")
        append(
            "Dis-moi s'il vaut mieux la rattraper ou la laisser tomber, d'après la semaine prévue et ma forme. Pour la rattraper, " +
                "transforme une séance des prochains jours (COROS ne permet pas de la déplacer), sans enchaîner deux séances dures.",
        )
    }
}
