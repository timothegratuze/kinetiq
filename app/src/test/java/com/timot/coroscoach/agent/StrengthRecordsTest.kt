package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.StrengthSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StrengthRecordsTest {
    private val monday = LocalDate.of(2026, 11, 23)

    private fun session(id: String, date: LocalDate, vararg labels: StrengthLabel): StrengthSessionEntity =
        StrengthParser.summarize(StrengthEntry.placeholder(id, date), emptyList(), labels.toList())

    @Test
    fun `records par exercice - 1RM estime, plus lourd, meilleure charge par repetitions, derniere seance`() {
        val sessions = listOf(
            session("a", monday, StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 8.0), StrengthLabel("Squat", 1, reps = 3, weightKg = 110.0, rpe = 9.0)),
            session("b", monday.plusDays(4), StrengthLabel("Squat", 3, reps = 5, weightKg = 102.5, rpe = 8.0), StrengthLabel("Tractions", 3, reps = 8, weightKg = 0.0)),
        )
        val records = StrengthRecords.compute(sessions).associateBy { it.name }
        val squat = records.getValue("Squat")
        assertEquals(2, squat.sessions)
        // 3 × 110 : 121 kg estimés ; 5 × 102,5 : 119,6 kg.
        assertEquals(110.0, squat.bestE1rm!!.kg, 0.0)
        assertEquals(monday, squat.bestE1rm!!.date)
        assertEquals(110.0, squat.heaviest!!.kg, 0.0)
        assertEquals(listOf(3 to 110.0, 5 to 102.5), squat.byReps.map { it.reps to it.kg })
        assertEquals(monday.plusDays(4), squat.lastDate)
        assertEquals(3, squat.lastSets.size)
        assertEquals("5 × 105 kg (dernière fois 5 × 102,5 kg à RPE 8)", squat.target)
        // Au poids du corps : une répétition de plus.
        val pullUps = records.getValue("Tractions")
        assertNull(pullUps.bestE1rm)
        assertEquals("9 rép. au poids du corps (dernière fois 8)", pullUps.target)
        // Plus récent en tête.
        assertEquals(listOf("Squat", "Tractions"), StrengthRecords.compute(sessions).map { it.name })
    }

    @Test
    fun `cible du jour selon le RPE de la meilleure serie`() {
        assertEquals("6 × 100 kg (dernière fois 5 × 100 kg à RPE 9)", StrengthRecords.target(listOf(SetDone(5, 100.0, 9.0))))
        assertEquals("5 × 100 kg à refaire plus facilement (RPE 10 la dernière fois)", StrengthRecords.target(listOf(SetDone(5, 100.0, 10.0))))
        assertEquals("6 × 100 kg (dernière fois 5 × 100 kg)", StrengthRecords.target(listOf(SetDone(5, 100.0))))
        assertNull(StrengthRecords.target(emptyList()))
    }

    @Test
    fun `seance calculee avant la version 4 - meilleure serie seule`() {
        val old = StrengthSessionEntity(
            "c", monday.toString(), 2500.0, 5, 25, 0,
            exercises = """[{"name":"Soulevé de terre","sets":5,"reps":25,"tonnageKg":3500.0,"bestKg":140.0,"bestReps":5,"e1rmKg":163.3}]""",
        )
        val ex = StrengthRecords.compute(listOf(old)).single()
        assertEquals(listOf(5 to 140.0), ex.byReps.map { it.reps to it.kg })
        assertTrue(ex.groups.containsAll(listOf(MuscleGroup.POSTERIOR, MuscleGroup.BACK)))
    }

    @Test
    fun `exercices avec et sans accents regroupes dans les records`() {
        val sessions = listOf(
            session("a", monday, StrengthLabel("Developpe couche", 3, reps = 8, weightKg = 60.0)),
            session("b", monday.plusDays(3), StrengthLabel("Développé couché", 3, reps = 8, weightKg = 65.0)),
        )
        val records = StrengthRecords.compute(sessions)
        assertEquals(1, records.size)
        assertEquals("Développé couché", records.single().name)
        assertEquals(2, records.single().sessions)
    }
}
