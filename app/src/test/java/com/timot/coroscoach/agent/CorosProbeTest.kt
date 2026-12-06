package com.timot.coroscoach.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosProbeTest {
    private fun props(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `schemas des ecritures dans l'ordre du catalogue, outil absent signale`() {
        val schema = CorosProbe.rawSchema(props("""{"date":{"type":"string"}}"""), listOf("date"), null)
        val text = CorosProbe.writeSchemas(mapOf("scheduleWorkout" to ("Planifie une séance de la bibliothèque. " to schema)))
        val sections = text.split("### ").filter { it.isNotBlank() }.map { it.lineSequence().first() }
        assertEquals(
            listOf("createSingleWorkout", "scheduleWorkout", "createScheduledWorkout", "updateScheduledWorkout", "updateWorkoutDetails", "createTrainingPlan", "updateTrainingPlan"),
            sections,
        )
        assertTrue(text.startsWith("### createSingleWorkout\n(outil absent du serveur)"))
        assertTrue(text.contains("### scheduleWorkout\nPlanifie une séance de la bibliothèque.\n{\n    \"type\": \"object\","))
        assertTrue(text.contains("\"required\": [\n        \"date\"\n    ]"))
    }

    @Test
    fun `detail d'une seance prevue - date et idInPlan repris du calendrier`() {
        val row = PlanRow("EF 40'", "Mercredi 28 oct.", "", isoDate = "2026-10-28", idInPlan = 85)
        val asNumber = props("""{"date":{"type":"string","description":"yyyyMMdd"},"idInPlan":{"type":"integer"}}""")
        assertEquals("""{"date":"20261028","idInPlan":85}""", CorosProbe.scheduledArgs(asNumber, listOf("date", "idInPlan"), row).toString())
        val asText = props("""{"date":{"type":"string"},"idInPlan":{"type":"string"}}""")
        assertEquals("""{"date":"2026-10-28","idInPlan":"85"}""", CorosProbe.scheduledArgs(asText, null, row).toString())
    }
}
