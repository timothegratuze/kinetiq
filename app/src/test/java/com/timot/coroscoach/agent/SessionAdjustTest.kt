package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.SessionAdjust.Decision
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAdjustTest {
    @Test
    fun `signal faible seul - seance cle allegee, footing garde, le reste au coach`() {
        val vfc = listOf("VFC sous la normale (60 ms < 75)")
        assertEquals(Decision.REDUCE, SessionAdjust.decide(vfc, subjective = false, key = true))
        assertEquals(Decision.KEEP, SessionAdjust.decide(vfc, subjective = false, key = false))
        assertEquals(Decision.ASK_COACH, SessionAdjust.decide(vfc, subjective = false, key = null))
        assertEquals(Decision.ASK_COACH, SessionAdjust.decide(vfc, subjective = true, key = true))
        assertEquals(Decision.ASK_COACH, SessionAdjust.decide(vfc + "Sommeil court (5 h 40)", subjective = false, key = true))
        assertEquals(Decision.ASK_COACH, SessionAdjust.decide(listOf("FC pendant le sommeil élevée (58 bpm, +6 vs nuits précédentes)"), subjective = false, key = true))
        assertTrue(SessionAdjust.isWeak("Récupération faible (52 %)"))
    }

    private fun args(sections: String): JsonObject = Json.parseToJsonElement(
        """{"date":"20261028","idInPlan":"168","course":{"courseName":"Seuil 4 x 6'","courseDescription":"Au seuil.","sportType":1,"sections":[$sections]}}""",
    ).jsonObject

    private val warmup = """{"sectionType":1,"targetType":2,"targetValue":900,"intensityType":2,"sectionIntensity":2}"""

    @Test
    fun `repetitions en moins, bloc raccourci, echauffement intact`() {
        val group = """{"intervalGroup":true,"repeats":6,"sets":[{"sectionType":2,"targetType":2,"targetValue":360},{"sectionType":3,"targetType":2,"targetValue":120}]}"""
        val reduced = WorkoutTransform.reduce(args("$warmup,$group"))!!
        val course = reduced["course"]!!.jsonObject
        val sections = course["sections"]!!.jsonArray
        assertEquals("900", sections[0].jsonObject["targetValue"]!!.jsonPrimitive.content)
        assertEquals("5", sections[1].jsonObject["repeats"]!!.jsonPrimitive.content)
        assertEquals("Seuil 4 x 6' (allégée)", course["courseName"]!!.jsonPrimitive.content)
        assertTrue(course["courseDescription"]!!.jsonPrimitive.content.startsWith("Allégée au check-in (travail −25 %"))
        assertFalse("nouvelle séance : pas d'idInPlan", reduced.containsKey("idInPlan"))
        // 4 répétitions → 3 ; 2 ou 3 répétitions gardées, chaque effort raccourci de 25 % (6 min → 4 min 30, récupération
        // intacte) : une de moins ferait −50 % ou −33 %. Bloc de 20 min → 15 ; 5 km → 3,8 km.
        fun group(n: Int) = WorkoutTransform.reduce(args(group.replace("\"repeats\":6", "\"repeats\":$n")))!!["course"]!!.jsonObject["sections"]!!.jsonArray[0].jsonObject
        assertEquals("3", group(4)["repeats"]!!.jsonPrimitive.content)
        listOf(2, 3).forEach { n ->
            val g = group(n)
            assertEquals("$n", g["repeats"]!!.jsonPrimitive.content)
            val sets = g["sets"]!!.jsonArray.map { it.jsonObject["targetValue"]!!.jsonPrimitive.content }
            assertEquals(listOf("270", "120"), sets)
        }
        val block = WorkoutTransform.reduce(args("""{"sectionType":2,"targetType":2,"targetValue":1200}"""))!!
        assertEquals("900", block["course"]!!.jsonObject["sections"]!!.jsonArray[0].jsonObject["targetValue"]!!.jsonPrimitive.content)
        val distance = WorkoutTransform.reduce(args("""{"sectionType":2,"targetType":1,"targetValue":5000}"""))!!
        assertEquals("3800", distance["course"]!!.jsonObject["sections"]!!.jsonArray[0].jsonObject["targetValue"]!!.jsonPrimitive.content)
        // Rien à alléger : échauffement seul, une seule répétition.
        assertNull(WorkoutTransform.reduce(args(warmup)))
        assertNull(WorkoutTransform.reduce(args(group.replace("\"repeats\":6", "\"repeats\":1"))))
    }
}
