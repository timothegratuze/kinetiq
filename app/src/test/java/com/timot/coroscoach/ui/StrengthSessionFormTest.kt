package com.timot.coroscoach.ui

import com.timot.coroscoach.agent.MuscleGroup
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthParser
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
    fun `seance numerotee par la montre, un bloc par exercice quelles que soient les charges`() {
        val rows = listOf(
            StrengthEntry.Row("", 10, 40.0, block = 1, zone = "Chest"),
            StrengthEntry.Row("", 8, 45.0, block = 1, zone = "Chest"),
            StrengthEntry.Row("", 6, 50.0, block = 1, zone = "Chest"),
            // Deux exercices au poids du corps qui se suivent.
            StrengthEntry.Row("", 9, 0.0, block = 2, zone = "Back"),
            StrengthEntry.Row("", 25, 0.0, block = 3),
            StrengthEntry.Row("", 20, 0.0, block = 3),
        )
        val forms = forms(rows)
        assertEquals(listOf(listOf("40", "45", "50"), listOf(""), listOf("", "")), forms.map { f -> f.sets.map { it.kg } })
        assertEquals(listOf(1 to "Chest", 2 to "Back", 3 to ""), forms.map { it.block to it.zone })
        // La zone n'est qu'une indication : ni le nom à l'écran, ni rien dans ce qui s'enregistre.
        assertEquals(listOf("", "", ""), forms.map { it.name })
        assertEquals(rows.map { it.copy(block = 0, zone = "") }, toRows(forms).first)
    }

    @Test
    fun `exercice nomme en partie, le reste de ses series a part de l'exercice suivant`() {
        val rows = List(2) { StrengthEntry.Row("Développé couché", 8, 45.0) } +
            StrengthEntry.Row("", 8, 45.0, block = 1, zone = "Chest") +
            List(2) { StrengthEntry.Row("", 8, 45.0, block = 2, zone = "Shoulders") }
        val forms = forms(rows)
        assertEquals(listOf("Développé couché" to 2, "" to 1, "" to 2), forms.map { it.name to it.sets.size })
        assertEquals(listOf("", "Chest", "Shoulders"), forms.map { it.zone })
    }

    @Test
    fun `zones COROS en francais`() {
        assertEquals(
            listOf("Bras", "Dos", "Pectoraux", "Abdos / gainage", "Jambes / hanches", "Épaules"),
            listOf("Arms", "Back", "Chest", "Core", "Legs/Hips", "Shoulders").map(StrengthParser::zoneLabel),
        )
    }

    @Test
    fun `saisie en cours gardee, aller-retour sans perte`() {
        val forms = listOf(
            ExerciseForm("Squat", listOf(SetForm("5", "100", 8.5), SetForm("", "102,5", null))),
            ExerciseForm("", emptyList()),
            ExerciseForm("", listOf(SetForm("3", "", 9.0)), block = 2, zone = "Legs/Hips"),
        )
        assertEquals(forms, unflatten(flatten(forms)))
        assertEquals(emptyList<ExerciseForm>(), unflatten(flatten(emptyList())))
        // Liste tronquée : on s'arrête au dernier exercice complet, sans exception.
        assertEquals(forms.take(1), unflatten(flatten(forms).take(9)))
        assertEquals(forms.take(2), unflatten(flatten(forms).take(13)))
    }

    @Test
    fun `saisie gardee avant la mise a jour de l'app, reprise sans perte`() {
        val old = listOf("Squat", "2", "5", "100", "8.5", "", "102,5", "", "", "1", "12", "", "")
        val forms = listOf(
            ExerciseForm("Squat", listOf(SetForm("5", "100", 8.5), SetForm("", "102,5", null))),
            ExerciseForm("", listOf(SetForm("12", "", null))),
        )
        assertEquals(forms, unflatten(old))
        assertEquals(forms.take(1), unflatten(old.dropLast(1)))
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
