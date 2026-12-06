package com.timot.coroscoach.llm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Ramène un JSON Schema MCP au sous-ensemble accepté par les déclarations de fonctions Gemini
 * (dialecte OpenAPI 3.0 restreint) : `$ref` résolus, `oneOf`→`anyOf`, types multiples
 * → `nullable`, mots-clés non supportés supprimés (repris dans la description quand utile).
 */
object SchemaSanitizer {

    private const val MAX_DEPTH = 12

    private val STRING_FORMATS = setOf("date-time", "enum")
    private val INTEGER_FORMATS = setOf("int32", "int64")
    private val NUMBER_FORMATS = setOf("float", "double")

    /** Schéma racine d'un outil MCP (toujours `type: object`). */
    fun forTool(properties: JsonObject?, required: List<String>?, defs: JsonObject?): JsonObject {
        val root = buildJsonObject {
            put("type", "object")
            put("properties", properties ?: JsonObject(emptyMap()))
            if (!required.isNullOrEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
        }
        return sanitizeRoot(root, defs)
    }

    fun sanitizeRoot(schema: JsonObject, defs: JsonObject? = null): JsonObject {
        // Définitions de la racine et de tout niveau inférieur (certains schémas les placent dans une propriété) :
        // une `$ref` non résolue deviendrait une chaîne, et le LLM y encoderait l'objet en texte.
        val allDefs = buildMap {
            defs?.let { putAll(it) }
            collectDefs(schema, this, 0)
        }
        val cleaned = sanitize(schema, JsonObject(allDefs), 0)
        // La racine doit rester un objet avec des propriétés (même vides).
        if (cleaned["type"]?.jsonPrimitive?.contentOrNull != "object") {
            return buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("value", cleaned) })
            }
        }
        if (cleaned["properties"] == null) {
            return JsonObject(cleaned + ("properties" to JsonObject(emptyMap())))
        }
        return cleaned
    }

    private fun sanitize(element: JsonElement, defs: JsonObject, depth: Int): JsonObject {
        val node = element as? JsonObject ?: return stringSchema(null)
        if (depth > MAX_DEPTH) return stringSchema("Objet JSON (profondeur max atteinte)")

        // $ref local
        node["\$ref"]?.jsonPrimitive?.contentOrNull?.let { ref ->
            val name = ref.substringAfterLast('/')
            val target = defs[name] as? JsonObject ?: return stringSchema(node.description())
            val resolved = sanitize(target, defs, depth + 1)
            val description = node.description()
            return if (description != null) JsonObject(resolved + ("description" to JsonPrimitive(description))) else resolved
        }

        // allOf : fusion superficielle des sous-schémas
        (node["allOf"] as? JsonArray)?.let { parts ->
            val merged = mergeAllOf(node, parts, defs, depth)
            return sanitize(merged, defs, depth + 1)
        }

        val notes = mutableListOf<String>()
        val out = linkedMapOf<String, JsonElement>()

        // Type(s)
        var type: String? = null
        var nullable = node["nullable"]?.jsonPrimitive?.contentOrNull == "true"
        when (val t = node["type"]) {
            is JsonPrimitive -> type = t.contentOrNull
            is JsonArray -> {
                val types = t.mapNotNull { it.jsonPrimitive.contentOrNull }
                if ("null" in types) nullable = true
                val nonNull = types.filter { it != "null" }
                if (nonNull.size == 1) {
                    type = nonNull.first()
                } else if (nonNull.size > 1) {
                    out["anyOf"] = JsonArray(nonNull.map { typeName -> sanitize(JsonObject(node - "type" + ("type" to JsonPrimitive(typeName))), defs, depth + 1) })
                }
            }
            else -> Unit
        }

        // oneOf / anyOf
        val alternatives = (node["anyOf"] as? JsonArray) ?: (node["oneOf"] as? JsonArray)
        if (alternatives != null) {
            val options = alternatives.filterNot { it.isNullSchema() }
            if (alternatives.size != options.size) nullable = true
            if (options.size == 1 && type == null) {
                val single = sanitize(options.first(), defs, depth + 1)
                out.putAll(single)
                type = single["type"]?.jsonPrimitive?.contentOrNull
            } else if (options.isNotEmpty()) {
                out["anyOf"] = JsonArray(options.map { sanitize(it, defs, depth + 1) })
            }
        }

        if (type == null && out["anyOf"] == null && out["type"] == null) {
            type = when {
                node["properties"] != null -> "object"
                node["items"] != null -> "array"
                node["enum"] != null -> "string"
                else -> null
            }
        }
        if (type == "null") {
            type = "string"
            nullable = true
        }
        type?.let { out["type"] = JsonPrimitive(it) }

        // const → enum
        node["const"]?.let { c ->
            if (c is JsonPrimitive && c.isString) {
                out["enum"] = JsonArray(listOf(c))
                if (type == null) out["type"] = JsonPrimitive("string")
            } else {
                notes += "Valeur imposée : $c"
            }
        }

        // enum : Gemini n'accepte que des chaînes
        (node["enum"] as? JsonArray)?.let { values ->
            val nonNull = values.filter { it !is JsonNull }
            if (nonNull.all { it is JsonPrimitive && it.isString } && (type == null || type == "string")) {
                out["enum"] = JsonArray(nonNull)
                if (type == null) out["type"] = JsonPrimitive("string")
            } else {
                notes += "Valeurs autorisées : " + nonNull.joinToString(", ") { it.jsonPrimitive.content }
            }
        }

        // format
        node["format"]?.jsonPrimitive?.contentOrNull?.let { format ->
            val ok = when (type) {
                "string" -> format in STRING_FORMATS
                "integer" -> format in INTEGER_FORMATS
                "number" -> format in NUMBER_FORMATS
                else -> false
            }
            if (ok) out["format"] = JsonPrimitive(format) else notes += "Format : $format"
        }

        // default / examples → description
        node["default"]?.let { if (it !is JsonNull) notes += "Défaut : $it" }
        (node["examples"] as? JsonArray)?.firstOrNull()?.let { notes += "Exemple : $it" }
        node["example"]?.let { notes += "Exemple : $it" }

        // Contraintes numériques / textuelles supportées
        for (key in listOf("minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems", "pattern", "title")) {
            node[key]?.let { if (it is JsonPrimitive) out[key] = it }
        }
        (node["exclusiveMinimum"] as? JsonPrimitive)?.let { notes += "Strictement > ${it.content}" }
        (node["exclusiveMaximum"] as? JsonPrimitive)?.let { notes += "Strictement < ${it.content}" }

        // Objet
        (node["properties"] as? JsonObject)?.let { props ->
            val cleanedProps = props.mapValues { (_, schema) -> sanitize(schema, defs, depth + 1) }
            out["properties"] = JsonObject(cleanedProps)
            (node["required"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.filter { it in cleanedProps }
                ?.takeIf { it.isNotEmpty() }
                ?.let { req -> out["required"] = JsonArray(req.map(::JsonPrimitive)) }
        }
        if (out["type"]?.jsonPrimitive?.contentOrNull == "object" && node["properties"] == null) {
            notes += "Objet JSON libre"
        }

        // Tableau
        if (out["type"]?.jsonPrimitive?.contentOrNull == "array") {
            val items = node["items"]
            out["items"] = when (items) {
                is JsonObject -> sanitize(items, defs, depth + 1)
                is JsonArray -> items.firstOrNull()?.let { sanitize(it, defs, depth + 1) } ?: stringSchema(null)
                else -> stringSchema(null)
            }
        }

        if (nullable) out["nullable"] = JsonPrimitive(true)

        val description = listOfNotNull(node.description()).plus(notes).joinToString(" — ")
        if (description.isNotBlank()) out["description"] = JsonPrimitive(description)

        if (out["type"] == null && out["anyOf"] == null) out["type"] = JsonPrimitive("string")
        return JsonObject(out)
    }

    private fun mergeAllOf(node: JsonObject, parts: JsonArray, defs: JsonObject, depth: Int): JsonObject {
        val properties = linkedMapOf<String, JsonElement>()
        val required = linkedSetOf<String>()
        var other: Map<String, JsonElement> = node - "allOf"
        parts.forEach { part ->
            val resolved = (part as? JsonObject)?.let { p ->
                p["\$ref"]?.jsonPrimitive?.contentOrNull?.let { ref -> defs[ref.substringAfterLast('/')] as? JsonObject } ?: p
            } ?: return@forEach
            (resolved["properties"] as? JsonObject)?.let { properties.putAll(it) }
            (resolved["required"] as? JsonArray)?.forEach { r -> r.jsonPrimitive.contentOrNull?.let(required::add) }
            other = resolved - "properties" - "required" + other
        }
        (node["properties"] as? JsonObject)?.let { properties.putAll(it) }
        (node["required"] as? JsonArray)?.forEach { r -> r.jsonPrimitive.contentOrNull?.let(required::add) }
        return JsonObject(
            other + buildMap {
                if (properties.isNotEmpty()) {
                    put("type", JsonPrimitive("object"))
                    put("properties", JsonObject(properties))
                }
                if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
            },
        )
    }

    private fun collectDefs(element: JsonElement, into: MutableMap<String, JsonElement>, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                if ((key == "\$defs" || key == "definitions") && value is JsonObject) {
                    value.forEach { (name, def) -> into.putIfAbsent(name, def) }
                }
                collectDefs(value, into, depth + 1)
            }
            is JsonArray -> element.forEach { collectDefs(it, into, depth + 1) }
            else -> Unit
        }
    }

    private fun JsonElement.isNullSchema(): Boolean =
        (this as? JsonObject)?.get("type")?.let { it is JsonPrimitive && it.contentOrNull == "null" } == true

    private fun JsonObject.description(): String? = this["description"]?.jsonPrimitive?.contentOrNull

    private fun stringSchema(description: String?) = buildJsonObject {
        put("type", "string")
        description?.let { put("description", it) }
    }
}
