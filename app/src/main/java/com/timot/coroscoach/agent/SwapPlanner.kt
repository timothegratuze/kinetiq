package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.PendingActionEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Échange de deux jours du calendrier, sans IA. Une séance n'est jamais modifiée : le contenu de chacune est recréé à
 * la date de l'autre (deux nouvelles séances), les anciennes sont à supprimer dans COROS. Seules les séances écrites
 * par l'app (coach ou Argon, muscu de la bibliothèque comprise) sont échangeables : leur contenu est connu.
 */
object SwapPlanner {
    data class Session(val row: PlanRow, val tool: String, val args: JsonObject)

    private val COROS_DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Séances du calendrier dont l'app connaît le contenu : écriture validée retrouvée par l'idInPlan de la réponse
     * COROS, sinon par la date et le nom ; séance de la bibliothèque (muscu, natation), par la date quand elle est seule
     * de son genre ce jour-là : natation et muscu du même jour se distinguent par le nom (titre de la proposition face
     * au nom du calendrier).
     */
    fun known(rows: List<PlanRow>, actions: List<PendingActionEntity>): Map<PlanRow, Session> {
        data class Written(val tool: String, val args: JsonObject, val id: String?, val date: String?, val name: String?, val label: String)
        val written = actions.mapNotNull { a ->
            val args = runCatching { json.parseToJsonElement(a.argumentsJson).jsonObject }.getOrNull() ?: return@mapNotNull null
            val date = (args["date"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { LocalDate.parse(it, COROS_DATE).toString() }.getOrNull() }
            val name = ((args["course"] as? JsonObject)?.get("courseName") as? JsonPrimitive)?.contentOrNull?.trim()
            Written(a.toolName, args, SessionWhy.idInPlan(a.resultText), date, name, a.title)
        }
        return rows.mapNotNull { row ->
            val swimRow = PlanView.category(row) == DashboardStats.SportCategory.SWIM
            val match = written.firstOrNull { it.id != null && it.id == row.idInPlan?.toString() }
                ?: written.firstOrNull { it.date == row.isoDate && it.name == row.title.trim() }
                ?: written.filter { it.date == row.isoDate && it.tool == "scheduleWorkout" && PlanRules.swim(it.label) == swimRow }.singleOrNull()
            match?.let { row to Session(row, it.tool, it.args) }
        }.toMap()
    }

    /** Arguments déplacés à [date] : nouvelle séance (idInPlan retiré). */
    fun move(args: JsonObject, date: LocalDate): JsonObject = JsonObject(args - "idInPlan" + ("date" to JsonPrimitive(date.format(COROS_DATE))))

    /** Les deux écritures de l'échange : [a] à la date de [b], [b] à la date de [a]. */
    fun swap(a: Session, b: Session): List<Pair<Session, JsonObject>> {
        val dateA = LocalDate.parse(a.row.isoDate)
        val dateB = LocalDate.parse(b.row.isoDate)
        return listOf(a to move(a.args, dateB), b to move(b.args, dateA))
    }
}
