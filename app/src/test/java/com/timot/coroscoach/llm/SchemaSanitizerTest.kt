package com.timot.coroscoach.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaSanitizerTest {

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `resout les ref locales et supprime les mots-cles non supportes`() {
        val props = obj(
            """
            {
              "workout": {"${'$'}ref": "#/${'$'}defs/Workout", "description": "La séance"},
              "date": {"type": "string", "format": "date", "default": "2026-10-14"}
            }
            """,
        )
        val defs = obj(
            """
            {"Workout": {"type": "object", "additionalProperties": false,
              "properties": {"name": {"type": "string"}, "steps": {"type": "array", "items": {"${'$'}ref": "#/${'$'}defs/Step"}}},
              "required": ["name", "ghost"]},
             "Step": {"type": "object", "properties": {"duration": {"type": "integer", "exclusiveMinimum": 0}}}}
            """,
        )
        val result = SchemaSanitizer.forTool(props, listOf("workout", "date"), defs)
        val text = result.toString()

        assertFalse(text.contains("\$ref"))
        assertFalse(text.contains("additionalProperties"))
        assertFalse(text.contains("exclusiveMinimum"))
        val workout = result["properties"]!!.jsonObject["workout"]!!.jsonObject
        assertEquals("object", workout["type"]!!.jsonPrimitive.content)
        assertEquals("La séance", workout["description"]!!.jsonPrimitive.content)
        // « ghost » n'existe pas dans les propriétés : retiré de required
        assertEquals(listOf("name"), workout["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        val stepDuration = workout["properties"]!!.jsonObject["steps"]!!.jsonObject["items"]!!
            .jsonObject["properties"]!!.jsonObject["duration"]!!.jsonObject
        assertEquals("integer", stepDuration["type"]!!.jsonPrimitive.content)

        val date = result["properties"]!!.jsonObject["date"]!!.jsonObject
        assertNull(date["format"])
        assertNull(date["default"])
        assertTrue(date["description"]!!.jsonPrimitive.content.contains("Format : date"))
    }

    @Test
    fun `types multiples et oneOf nullable`() {
        val props = obj(
            """
            {
              "a": {"type": ["integer", "null"]},
              "b": {"oneOf": [{"type": "string"}, {"type": "null"}]},
              "c": {"anyOf": [{"type": "string"}, {"type": "integer"}]}
            }
            """,
        )
        val result = SchemaSanitizer.forTool(props, null, null)["properties"]!!.jsonObject
        val a = result["a"]!!.jsonObject
        assertEquals("integer", a["type"]!!.jsonPrimitive.content)
        assertEquals("true", a["nullable"]!!.jsonPrimitive.content)
        val b = result["b"]!!.jsonObject
        assertEquals("string", b["type"]!!.jsonPrimitive.content)
        assertEquals("true", b["nullable"]!!.jsonPrimitive.content)
        assertEquals(2, (result["c"]!!.jsonObject["anyOf"] as JsonArray).size)
    }

    @Test
    fun `enum entier converti en description`() {
        val props = obj("""{"sportType": {"type": "integer", "enum": [100, 200, 102]}}""")
        val sport = SchemaSanitizer.forTool(props, null, null)["properties"]!!.jsonObject["sportType"]!!.jsonObject
        assertNull(sport["enum"])
        assertTrue(sport["description"]!!.jsonPrimitive.content.contains("100, 200, 102"))
    }

    @Test
    fun `outil sans parametre`() {
        val result = SchemaSanitizer.forTool(null, null, null)
        assertEquals("object", result["type"]!!.jsonPrimitive.content)
        assertEquals(JsonObject(emptyMap()), result["properties"])
    }

    @Test
    fun `tableau sans items recoit un schema par defaut`() {
        val props = obj("""{"ids": {"type": "array"}}""")
        val ids = SchemaSanitizer.forTool(props, null, null)["properties"]!!.jsonObject["ids"]!!.jsonObject
        assertEquals("string", ids["items"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `definitions imbriquees dans une propriete resolues (pas de chaine)`() {
        val properties = Json.parseToJsonElement(
            """{"course": {"type": "object", "${'$'}defs": {"Section": {"type": "object", "properties": {"sectionType": {"type": "integer"}}}},
                "properties": {"sections": {"type": "array", "items": {"${'$'}ref": "#/${'$'}defs/Section"}}}}}""",
        ).jsonObject
        val schema = SchemaSanitizer.forTool(properties, listOf("course"), null)
        val items = schema["properties"]!!.jsonObject["course"]!!.jsonObject["properties"]!!.jsonObject["sections"]!!.jsonObject["items"]!!.jsonObject
        assertEquals("object", items["type"]!!.jsonPrimitive.content)
        assertTrue(items["properties"]!!.jsonObject.containsKey("sectionType"))
    }
}
