package com.timot.coroscoach.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ArgFillerTest {
    private val today = LocalDate.of(2026, 10, 14)

    private fun props(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `decoupe les noms en tokens`() {
        assertEquals(listOf("start", "day"), ArgFiller.tokens("startDay"))
        assertEquals(listOf("page", "size"), ArgFiller.tokens("page_size"))
        assertEquals(listOf("time", "zone"), ArgFiller.tokens("timeZone"))
    }

    @Test
    fun `dates entieres yyyyMMdd sur une fenetre passee`() {
        val args = ArgFiller.fill(
            props("""{"startDay": {"type": "integer"}, "endDay": {"type": "integer"}, "size": {"type": "integer"}}"""),
            null,
            DateWindow(-13, 0),
            today,
            ZoneOffset.UTC,
        )
        assertEquals(20261001L, args["startDay"]!!.jsonPrimitive.long)
        assertEquals(20261014L, args["endDay"]!!.jsonPrimitive.long)
        assertEquals(30L, args["size"]!!.jsonPrimitive.long)
    }

    @Test
    fun `dates ISO et timestamps selon la description`() {
        val args = ArgFiller.fill(
            props(
                """
                {"from": {"type": "string", "description": "Start date (YYYY-MM-DD)"},
                 "to": {"type": "string", "description": "format yyyyMMdd"},
                 "beginTime": {"type": "integer", "description": "Unix timestamp in seconds"},
                 "timeZone": {"type": "string"}}
                """,
            ),
            null,
            DateWindow(0, 14),
            today,
            ZoneOffset.UTC,
        )
        assertEquals("2026-10-14", args["from"]!!.jsonPrimitive.content)
        assertEquals("20261028", args["to"]!!.jsonPrimitive.content)
        assertEquals(today.atStartOfDay().toEpochSecond(ZoneOffset.UTC), args["beginTime"]!!.jsonPrimitive.long)
        assertFalse(args.containsKey("timeZone"))
    }

    @Test
    fun `parametre requis enumere prend la premiere valeur`() {
        val args = ArgFiller.fill(
            props("""{"sportType": {"type": "string", "enum": ["run", "bike"]}, "optional": {"type": "string"}}"""),
            listOf("sportType"),
            DateWindow(0, 0),
            today,
        )
        assertEquals("run", args["sportType"]!!.jsonPrimitive.content)
        assertFalse(args.containsKey("optional"))
    }
}
