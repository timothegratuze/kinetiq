package com.timot.coroscoach.ui

import com.timot.coroscoach.agent.MuscleGroup
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthRecords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StrengthSessionFormTest {
    @Test
    fun `series regroupees par exercice, series sans nom coupees aux changements de charge`() {
        val rows = listOf(
            StrengthEntry.Row("Squat", 5, 100.0, 8.0),
            StrengthEntry.Row("Squat", 5, 100.0, 8.5),
            StrengthEntry.Row("", 5, 70.0),
            StrengthEntry.Row("", 5, 70.0),
            StrengthEntry.Row("", 8, 0.0),
        )
        val forms = forms(rows)
        assertEquals(listOf("Squat", "", ""), forms.map { it.name })
        assertEquals(listOf(2, 2, 1), forms.map { it.sets.size })
        assertEquals(SetForm("5", "100", 8.5), forms[0].sets[1])
        assertEquals(SetForm("8", "", null), forms[2].sets[0])
        // Aller-retour sans perte.
        assertEquals(rows, toRows(forms).first)
    }

    @Test
    fun `saisie en cours gardee, aller-retour sans perte`() {
        val forms = listOf(
            ExerciseForm("Squat", listOf(SetForm("5", "100", 8.5), SetForm("", "102,5", null))),
            ExerciseForm("", emptyList()),
            ExerciseForm("Soulevé de terre", listOf(SetForm("3", "", 9.0))),
        )
        assertEquals(forms, unflatten(flatten(forms)))
        assertEquals(emptyList<ExerciseForm>(), unflatten(flatten(emptyList())))
        // Liste tronquée : on s'arrête au dernier exercice complet, sans exception.
        assertEquals(forms.take(1), unflatten(flatten(forms).take(9)))
        assertEquals(forms.take(2), unflatten(flatten(forms).take(13)))
    }

    @Test
    fun `valeurs illisibles signalees`() {
        val (rows, problem) = toRows(listOf(ExerciseForm("Squat", listOf(SetForm("5", "100,5", null), SetForm("", "100", null)))))
        assertNull(rows)
        assertEquals("Exercice 1, série 2 : répétitions à remplir.", problem)
        assertEquals(100.5, toRows(listOf(ExerciseForm("Squat", listOf(SetForm("5", "100,5", null))))).first!!.single().weightKg, 0.0)
    }

    @Test
    fun `suggestions d'exercices pendant la saisie, insensibles aux accents`() {
        val known = listOf("Rowing barre", "Développé couché", "MTS Row", "Presse à cuisses")
        assertEquals(listOf("MTS Row"), exerciseSuggestions("mts", known))
        assertEquals(listOf("Rowing barre", "MTS Row"), exerciseSuggestions("row", known))
        assertEquals(listOf("Développé couché"), exerciseSuggestions("dev", known))
        assertEquals(emptyList<String>(), exerciseSuggestions("MTS Row", known))
        assertEquals(emptyList<String>(), exerciseSuggestions("   ", known))
    }

    @Test
    fun `filtre des records insensible aux accents`() {
        fun ex(name: String) = StrengthRecords.Exercise(
            name = name,
            groups = listOf(MuscleGroup.OTHER),
            bestE1rm = null,
            heaviest = null,
            byReps = emptyList(),
            lastDate = LocalDate.of(2026, 12, 2),
            lastSets = emptyList(),
            sessions = 1,
            target = null,
        )
        val records = listOf(ex("Développé couché"), ex("Developpe couche"), ex("Élévations latérales"), ex("MTS Row"))
        assertEquals(listOf("Développé couché", "Developpe couche"), filterRecords(records, "developpe").map { it.name })
        assertEquals(listOf("Développé couché", "Developpe couche"), filterRecords(records, "développé").map { it.name })
        assertEquals(listOf("Élévations latérales"), filterRecords(records, "ele").map { it.name })
        assertEquals(records, filterRecords(records, " "))
    }
}
