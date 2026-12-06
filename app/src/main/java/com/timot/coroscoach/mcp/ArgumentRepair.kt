package com.timot.coroscoach.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Remet en objets les fragments JSON qu'un LLM a encodés en chaîne (constaté le 15/10/2026 :
 * `"sections": ["{\"sectionType\":2,…}"]`), refusés par COROS (« Tool call anomalies detected »).
 * Seule une chaîne commençant par `{` ou `[` et qui se lit entièrement comme un objet ou un tableau JSON
 * est convertie ; un texte ordinaire (« [Récup] footing ») reste tel quel.
 */
object ArgumentRepair {
    private val json = Json { isLenient = false }

    fun repair(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (_, v) -> repair(v) })
        is JsonArray -> JsonArray(element.map { repair(it) })
        is JsonPrimitive -> decodeIfJson(element) ?: element
    }

    fun repair(arguments: JsonObject): JsonObject = repair(arguments as JsonElement) as JsonObject

    private fun decodeIfJson(value: JsonPrimitive): JsonElement? {
        if (!value.isString) return null
        val text = value.content.trim()
        if (!(text.startsWith("{") && text.endsWith("}")) && !(text.startsWith("[") && text.endsWith("]"))) return null
        val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
        return if (parsed is JsonObject || parsed is JsonArray) repair(parsed) else null
    }
}
