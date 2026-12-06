package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * « Pourquoi cette séance » : partie calculée par l'app (semaine de la charpente, but du type de séance, allure de
 * référence) et raison donnée par le coach ou Argon dans sa proposition. La raison est retrouvée par la séance écrite :
 * idInPlan de la réponse COROS, sinon date et nom.
 */
object SessionWhy {
    private val ID_IN_PLAN = Regex("""idInPlan\D{0,3}(\d+)""", RegexOption.IGNORE_CASE)
    private val LONG = Regex("""\b(SL|sortie longue|long run)\b""", RegexOption.IGNORE_CASE)
    private val VO2 = Regex("""\b(vma|vo2|fractionn|30/30|45/45)""", RegexOption.IGNORE_CASE)
    private val THRESHOLD = Regex("""\b(seuil|tempo|threshold)""", RegexOption.IGNORE_CASE)
    private val RACE_PACE = Regex("""allure (de )?(course|10 ?km|semi|marathon|spécifique)""", RegexOption.IGNORE_CASE)
    private val SPEED = Regex("""\b(vitesse|côtes|cotes|sprints?)\b""", RegexOption.IGNORE_CASE)
    private val COROS_DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val json = Json { ignoreUnknownKeys = true }

    /** idInPlan donné par COROS dans la réponse d'une écriture. */
    fun idInPlan(text: String?): String? = text?.let { ID_IN_PLAN.find(it)?.groupValues?.get(1) }

    /** Type de séance d'après son nom ; null : footing. */
    fun slot(title: String): Slot? {
        val quality = when {
            VO2.containsMatchIn(title) -> Slot.VO2
            THRESHOLD.containsMatchIn(title) -> Slot.THRESHOLD
            RACE_PACE.containsMatchIn(title) -> Slot.RACE_PACE
            SPEED.containsMatchIn(title) -> Slot.SPEED
            else -> null
        }
        return when {
            LONG.containsMatchIn(title) -> if (quality != null) Slot.LONG_PACE else Slot.LONG
            else -> quality
        }
    }

    fun purpose(slot: Slot?): String = when (slot) {
        Slot.VO2 -> "Développer la VO2max : fractions de 2 à 5 min proches de la VMA, récupération courte."
        Slot.THRESHOLD -> "Repousser le seuil : effort soutenu, tenable environ une heure, découpé en fractions."
        Slot.RACE_PACE -> "S'habituer à l'allure visée le jour de la course."
        Slot.SPEED -> "Vitesse et coordination : efforts courts et rapides, récupération complète."
        Slot.LONG -> "Endurance et économie de course : la plus longue de la semaine, en facile, sous le plafond de la charpente."
        Slot.LONG_PACE -> "Endurance spécifique : sortie longue avec des blocs à allure, sous le plafond de la charpente."
        Slot.LONG_DOUBLE -> "Apprendre à courir fatigué : sorties longues enchaînées samedi et dimanche, en endurance, sous le plafond de la charpente."
        Slot.RACE -> "Course."
        null -> "Endurance fondamentale et récupération active : 80 % du temps en facile (Seiler)."
    }

    /** Raisons des séances écrites dans COROS, par idInPlan (réponse COROS) et par date et nom. */
    class Reasons(private val byId: Map<String, String> = emptyMap(), private val byDayName: Map<Pair<String, String>, String> = emptyMap()) {
        fun of(row: PlanRow): String? = row.idInPlan?.toString()?.let(byId::get) ?: row.isoDate?.let { byDayName[it to row.title.trim()] }
    }

    fun reasons(actions: List<PendingActionEntity>): Reasons {
        val byId = mutableMapOf<String, String>()
        val byDayName = mutableMapOf<Pair<String, String>, String>()
        actions.forEach { a ->
            val reason = a.reason?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            idInPlan(a.resultText)?.let { byId.putIfAbsent(it, reason) }
            val args = runCatching { json.parseToJsonElement(a.argumentsJson).jsonObject }.getOrNull() ?: return@forEach
            val date = (args["date"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { LocalDate.parse(it, COROS_DATE) }.getOrNull() }
            val name = ((args["course"] as? JsonObject)?.get("courseName") as? JsonPrimitive)?.contentOrNull?.trim()
            if (date != null && name != null) byDayName.putIfAbsent(date.toString() to name, reason)
        }
        return Reasons(byId, byDayName)
    }

    /** Texte de la séance [row] ; null hors charpente et sans raison connue. */
    fun text(row: PlanRow, weeks: List<FrameWeekEntity>, thresholdSec: Int?, reason: String?): String? {
        val date = row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val week = date?.let { d -> weeks.firstOrNull { w -> LocalDate.parse(w.weekStart).let { !it.isAfter(d) && it.plusDays(7).isAfter(d) } } }
        if (week == null && reason == null) return null
        val run = PlanView.category(row) == DashboardStats.SportCategory.RUN
        val slot = slot(row.title)
        return buildString {
            week?.let { w ->
                appendLine("Semaine ${weeks.indexOf(w) + 1}/${weeks.size} de la charpente : ${FrameText.phase(w)}, ${w.effectiveKm.fr(1).removeSuffix(",0")} km de course visés.")
            }
            if (run) appendLine(purpose(slot))
            val threshold = week?.adjustedThresholdSec ?: thresholdSec
            if (run && threshold != null && slot in setOf(Slot.VO2, Slot.THRESHOLD, Slot.RACE_PACE, Slot.LONG_PACE)) {
                appendLine("Allure au seuil de référence : ${Pace.format(threshold)}/km.")
            }
            reason?.let { append("Raison du coach : $it") }
        }.trim()
    }
}
