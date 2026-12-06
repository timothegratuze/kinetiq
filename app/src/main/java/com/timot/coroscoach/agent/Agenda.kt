package com.timot.coroscoach.agent

import java.text.Normalizer
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Événement de l'agenda du téléphone (lecture seule). [end] exclusif. */
data class AgendaEvent(
    val id: Long,
    val title: String,
    val calendar: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean,
    /** Marqué « occupé » dans l'agenda. */
    val busy: Boolean,
)

/** Jour où l'agenda rend l'entraînement difficile, avec les raisons lisibles. */
data class Unavailability(val date: LocalDate, val reasons: List<String>)

/** Jour indisponible où une séance est prévue dans COROS. */
data class AgendaConflict(val date: LocalDate, val reasons: List<String>, val workouts: List<String>) {
    /** Clé de déduplication : on ne renotifie pas le même conflit. */
    val key: String get() = "$date|${reasons.joinToString("|")}|${workouts.joinToString("|")}"

    /**
     * Clé de l'événement seul (date et motifs, sans les séances) : un événement déjà signalé ne revient pas, même si
     * la séance prévue ce jour-là change.
     */
    val eventKey: String get() = "$date|${reasons.joinToString("|")}"

    /** Déjà signalé : clé d'événement connue, ou ancienne clé complète (avant la clé d'événement). */
    fun seenIn(known: Set<String>): Boolean = eventKey in known || known.any { it.startsWith("$eventKey|") }
}

/**
 * Règles locales (sans IA) : journées entières et événements de plusieurs jours (vacances, voyage),
 * mots-clés de déplacement ou d'événement, journées occupées plus de [BUSY_HOURS] h. Les calendriers
 * d'anniversaires et de jours fériés sont ignorés.
 */
object AgendaRules {
    const val BUSY_HOURS = 9L
    const val HORIZON_DAYS = 21L

    private val IGNORED_CALENDARS = listOf("anniversaire", "birthday", "contacts", "ferie", "holiday", "festivo")
    /** Mots entiers (« train » ne doit pas reconnaître « entraînement »), comparés sans accents. */
    private val KEYWORDS = Regex(
        """\b(vacances|conges?|voyages?|deplacements?|trains?|tgv|avions?|vols?|aeroports?|flights?|trips?|travel|seminaires?|""" +
            """conferences?|salons?|mariages?|anniversaires?|fetes?|soirees?|week-?ends?|demenagement)\b""",
    )
    private val DAY = DateTimeFormatter.ofPattern("EEE d/MM", Locale.FRENCH)

    private fun plain(text: String) = plainText(text)

    private fun ignored(e: AgendaEvent) = IGNORED_CALENDARS.any { it in plain(e.calendar) }

    private fun keyword(e: AgendaEvent) = KEYWORDS.containsMatchIn(plain(e.title))

    /** Titre transmis au coach : une ligne, borné ; une invitation reçue ne peut pas y glisser un long texte. */
    internal fun label(e: AgendaEvent): String =
        e.title.lines().joinToString(" ").trim().let { if (it.length > TITLE_MAX) it.take(TITLE_MAX).trimEnd() + "…" else it }

    /** Longueur d'un titre d'agenda transmis au coach (choix de l'app). */
    const val TITLE_MAX = 60

    /** Dates couvertes par un événement (fin exclusive ; un événement qui finit à minuit n'occupe pas le lendemain). */
    private fun days(e: AgendaEvent): List<LocalDate> {
        val first = e.start.toLocalDate()
        val lastInstant = if (e.end.isAfter(e.start)) e.end.minusNanos(1) else e.start
        val last = lastInstant.toLocalDate()
        return generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    }

    fun unavailability(events: List<AgendaEvent>, from: LocalDate, days: Long = HORIZON_DAYS): List<Unavailability> {
        val until = from.plusDays(days)
        val reasons = sortedMapOf<LocalDate, MutableList<String>>()
        fun add(date: LocalDate, reason: String) {
            if (date.isBefore(from) || !date.isBefore(until)) return
            reasons.getOrPut(date) { mutableListOf() }.let { if (reason !in it) it += reason }
        }
        val kept = events.filterNot { ignored(it) || it.title.isBlank() }
        kept.forEach { e ->
            val covered = days(e)
            val long = Duration.between(e.start, e.end).toHours() >= 20
            when {
                e.allDay || long -> covered.forEach { add(it, "${label(e)} (journée entière)") }
                keyword(e) -> covered.forEach { add(it, "${label(e)} (${e.start.toLocalTime()}–${e.end.toLocalTime()})") }
            }
        }
        // Journées très chargées : cumul des événements « occupé » à heure fixe.
        kept.filter { !it.allDay && it.busy && Duration.between(it.start, it.end).toHours() < 20 }
            .groupBy { it.start.toLocalDate() }
            .forEach { (date, list) ->
                val minutes = list.sumOf { Duration.between(it.start, it.end).toMinutes() }
                if (minutes >= BUSY_HOURS * 60) add(date, "journée chargée (${minutes / 60} h d'agenda)")
            }
        return reasons.map { (date, r) -> Unavailability(date, r) }
    }

    fun conflicts(unavailable: List<Unavailability>, plan: List<PlanRow>): List<AgendaConflict> {
        val byDate = plan.filter { it.isoDate != null }.groupBy { it.isoDate!! }
        return unavailable.mapNotNull { u ->
            val workouts = byDate[u.date.toString()].orEmpty().map { it.title }
            if (workouts.isEmpty()) null else AgendaConflict(u.date, u.reasons, workouts)
        }
    }

    fun label(date: LocalDate): String = date.format(DAY)

    /** Contexte du coach : indisponibilités des prochains jours (titres d'événements retenus seulement). */
    fun summary(unavailable: List<Unavailability>): String? =
        unavailable.takeIf { it.isNotEmpty() }?.joinToString("\n") { "- ${label(it.date)} : ${it.reasons.joinToString(" ; ")}" }

    /** Message prérempli de la discussion d'adaptation (modifiable avant l'envoi). */
    fun draft(conflicts: List<AgendaConflict>): String = buildString {
        appendLine("Mon agenda indique des indisponibilités sur des jours où une séance est prévue :")
        conflicts.forEach { c -> appendLine("- ${label(c.date)} : ${c.reasons.joinToString(" ; ")} — prévu : ${c.workouts.joinToString(" + ")}") }
        append("Adapte mon plan sur ces jours en préservant l'essentiel.")
    }
}
