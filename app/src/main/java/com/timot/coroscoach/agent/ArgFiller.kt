package com.timot.coroscoach.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Fenêtre de dates relative à aujourd'hui (offsets en jours). */
data class DateWindow(val startOffset: Int, val endOffset: Int)

/**
 * Déduit les arguments d'un outil COROS à partir de son JSON Schema, pour construire
 * l'instantané sans passer par le LLM. Heuristique : noms de paramètres (start/end/date/size…)
 * et indices de format dans la description (yyyyMMdd, timestamp…).
 */
object ArgFiller {
    private val DATE_TOKENS = setOf("date", "day", "start", "end", "begin", "from", "to", "since", "until", "time", "timestamp")
    private val NOT_DATE_TOKENS = setOf("zone", "type", "size", "count", "page", "limit", "num", "number", "id", "mode", "unit")
    private val START_TOKENS = setOf("start", "begin", "from", "since")
    private val END_TOKENS = setOf("end", "to", "until")
    private val SIZE_TOKENS = setOf("size", "limit", "count")

    fun fill(
        properties: JsonObject?,
        required: List<String>?,
        window: DateWindow,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): JsonObject {
        val props = properties ?: return JsonObject(emptyMap())
        val req = required.orEmpty().toSet()
        val start = today.plusDays(window.startOffset.toLong())
        val end = today.plusDays(window.endOffset.toLong())
        val out = linkedMapOf<String, JsonElement>()

        for ((name, schemaElement) in props) {
            val schema = schemaElement as? JsonObject ?: continue
            val tokens = tokens(name)
            val type = schema.type()
            val description = schema["description"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val isDate = tokens.any { it in DATE_TOKENS } && tokens.none { it in NOT_DATE_TOKENS }

            val value: JsonElement? = when {
                isDate -> {
                    val date = when {
                        tokens.any { it in START_TOKENS } -> start
                        tokens.any { it in END_TOKENS } -> end
                        else -> if (window.endOffset > 0) today else end
                    }
                    formatDate(date, type, description, schema["format"]?.jsonPrimitive?.contentOrNull, zone)
                }
                tokens.any { it in SIZE_TOKENS } && (type == "integer" || type == "number") -> JsonPrimitive(30)
                tokens.contains("page") && (type == "integer" || type == "number") -> JsonPrimitive(1)
                name in req -> requiredDefault(schema, type)
                else -> null
            }
            if (value != null) out[name] = value
        }
        return JsonObject(out)
    }

    private fun requiredDefault(schema: JsonObject, type: String?): JsonElement? {
        (schema["enum"] as? JsonArray)?.firstOrNull()?.let { return it }
        schema["default"]?.let { return it }
        return when (type) {
            "boolean" -> JsonPrimitive(false)
            else -> null
        }
    }

    private fun formatDate(
        date: LocalDate,
        type: String?,
        description: String,
        format: String?,
        zone: ZoneId,
    ): JsonElement {
        val compact = date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val iso = date.toString()
        val epochSeconds = date.atStartOfDay(zone).toEpochSecond()
        return if (type == "integer" || type == "number") {
            when {
                "yyyymmdd" in description -> JsonPrimitive(compact.toLong())
                "millis" in description || "milli" in description || " ms" in description -> JsonPrimitive(epochSeconds * 1000)
                "second" in description || "unix" in description || "timestamp" in description -> JsonPrimitive(epochSeconds)
                else -> JsonPrimitive(compact.toLong())
            }
        } else {
            when {
                format == "date-time" || "date-time" in description || "datetime" in description ->
                    JsonPrimitive(date.atStartOfDay(zone).toOffsetDateTime().toString())
                "yyyymmdd" in description -> JsonPrimitive(compact)
                else -> JsonPrimitive(iso)
            }
        }
    }

    private fun JsonObject.type(): String? = when (val t = this["type"]) {
        is JsonPrimitive -> t.contentOrNull
        is JsonArray -> t.mapNotNull { it.jsonPrimitive.contentOrNull }.firstOrNull { it != "null" }
        else -> null
    }

    /** `startDay` → [start, day] ; `page_size` → [page, size]. */
    internal fun tokens(name: String): List<String> =
        name.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .split(' ', '_', '-')
            .filter { it.isNotBlank() }
            .map { it.lowercase() }
}
