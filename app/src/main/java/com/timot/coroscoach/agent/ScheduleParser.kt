package com.timot.coroscoach.agent

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Séance du calendrier COROS telle qu'affichée dans l'onglet Plan ; [idInPlan] désigne la séance pour la lire ou la modifier. */
data class PlanRow(val title: String, val date: String?, val details: String, val isoDate: String? = null, val idInPlan: Int? = null)

/**
 * Lit la réponse texte de `queryTrainingSchedule` :
 * ```
 * 2026-10-14
 * EF 40' + 4 lignes droites
 * idInPlan: 85
 * Distance: 7.43 km
 * ```
 * Blocs séparés par des lignes vides, date en tête de bloc (un bloc sans date hérite de la précédente).
 */
object ScheduleParser {
    private val DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val ID_IN_PLAN = Regex("""^idInPlan:\s*(\d+)""")
    private val NOISE = listOf("To view or modify", "To reschedule", "Standalone workout", "idInPlan", "=====")
    private val DISPLAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)

    fun parse(text: String): List<PlanRow> {
        val blocks = text.lines().map { it.trim() }
            .fold(mutableListOf(mutableListOf<String>())) { acc, line ->
                when {
                    line.isEmpty() -> acc.add(mutableListOf())
                    // Une ligne de date ouvre toujours un nouveau bloc, même sans ligne vide avant.
                    DATE.matches(line) -> acc.add(mutableListOf(line))
                    else -> acc.last().add(line)
                }
                acc
            }
            .filter { it.isNotEmpty() }

        val rows = mutableListOf<PlanRow>()
        var currentDate: String? = null
        for (block in blocks) {
            var lines: List<String> = block
            if (DATE.matches(lines.first())) {
                currentDate = lines.first()
                lines = lines.drop(1)
            }
            if (currentDate == null || lines.isEmpty()) continue
            val title = lines.first()
            val details = lines.drop(1).filterNot { line -> NOISE.any { line.startsWith(it) } }.joinToString(" · ")
            val idInPlan = lines.firstNotNullOfOrNull { ID_IN_PLAN.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            rows += PlanRow(title = title, date = display(currentDate), details = details, isoDate = currentDate, idInPlan = idInPlan)
        }
        return rows
    }

    private fun display(iso: String): String =
        runCatching { LocalDate.parse(iso).format(DISPLAY).replaceFirstChar { it.uppercase() } }.getOrDefault(iso)
}
