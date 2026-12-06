package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Lecture d'une activité COROS : arguments des outils d'activité, séances de muscu d'un jour donné. */
object StrengthInspector {
    /** Arguments d'un outil d'activité : identifiant et type de sport, au type attendu par le schéma. */
    fun activityArgs(properties: JsonObject?, required: List<String>?, activity: ActivityLogEntity): JsonObject {
        val base = ArgFiller.fill(properties, required, DateWindow(0, 0))
        val out = base.toMutableMap()
        properties?.forEach { (name, schema) ->
            val type = (schema as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull
            val lower = name.lowercase()
            val value: JsonElement? = when {
                "label" in lower -> if (type == "integer" || type == "number") JsonPrimitive(activity.labelId.toLong()) else JsonPrimitive(activity.labelId)
                "sport" in lower -> {
                    val code = activity.sportType ?: StrengthParser.SPORT_TYPE
                    if (type == "integer" || type == "number") JsonPrimitive(code.toInt()) else JsonPrimitive(code)
                }
                else -> null
            }
            if (value != null) out[name] = value
        }
        return JsonObject(out)
    }

    /** Séances de muscu d'un jour donné, cherchées dans COROS (hors historique local au besoin). */
    suspend fun findOn(snapshot: ContextSnapshot, date: LocalDate, today: LocalDate = LocalDate.now()): List<ActivityLogEntity> {
        val offset = ChronoUnit.DAYS.between(today, date).toInt()
        val text = snapshot.fetch(SnapshotSection.ACTIVITIES, DateWindow(offset - 1, minOf(offset + 1, 0))) ?: return emptyList()
        return MetricsParser.activities(text).filter { it.date == date.toString() && StrengthParser.isStrength(it) }
    }
}
