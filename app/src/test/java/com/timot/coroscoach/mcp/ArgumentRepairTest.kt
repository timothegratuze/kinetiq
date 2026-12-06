package com.timot.coroscoach.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArgumentRepairTest {
    @Test
    fun `sections encodees en chaines remises en objets (cas du 15-10-2026)`() {
        val args = Json.parseToJsonElement(
            """{"date":"20261030","course":{"courseName":"EF 40' facile + 4 lignes droites","courseDescription":"Footing très facile","sportType":1,
               "sections":["{\"sectionType\":2,\"targetType\":2,\"targetValue\":2400,\"intensityType\":1,\"intensityValueStart\":120,\"intensityValueEnd\":145}",
                           "{\"sectionType\":3,\"targetType\":2,\"targetValue\":300}"]}}""",
        ).jsonObject
        val fixed = ArgumentRepair.repair(args)
        val sections = fixed["course"]!!.jsonObject["sections"]!!.jsonArray
        assertTrue(sections.all { it is JsonObject })
        assertEquals(2400, sections[0].jsonObject["targetValue"]!!.jsonPrimitive.int)
        assertEquals("20261030", fixed["date"]!!.jsonPrimitive.content) // chaîne ordinaire inchangée
    }

    @Test
    fun `textes ordinaires et json invalide laisses tels quels`() {
        val args = Json.parseToJsonElement("""{"name":"[Récup] footing","note":"{pas du json","list":"[1, 2]","n":3}""").jsonObject
        val fixed = ArgumentRepair.repair(args)
        assertEquals("[Récup] footing", fixed["name"]!!.jsonPrimitive.content)
        assertEquals("{pas du json", fixed["note"]!!.jsonPrimitive.content)
        assertTrue(fixed["list"] is JsonArray) // un vrai tableau JSON encodé est décodé
        assertEquals(3, fixed["n"]!!.jsonPrimitive.int)
    }
}
