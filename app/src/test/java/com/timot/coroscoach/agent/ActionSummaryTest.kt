package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionSummaryTest {
    @Test
    fun `les lignes viennent des vrais arguments, pas du resume du coach`() {
        val args = """{"scheduleId":"42","coach_proposal":{"titre":"Footing léger","apres":"Footing 40 min"},
            "workout":{"name":"Seuil 3 x 10","sportType":1,"sections":[{"name":"Échauffement","duration":600},{"name":"Seuil","duration":1800,"steps":[{"duration":600}]}]}}"""
        val lines = ActionSummary.lines("updateScheduledWorkout", args)
        assertEquals("Remplacer le contenu d'une séance planifiée", lines[0])
        assertTrue(lines.toString(), "Séance visée : scheduleId 42" in lines)
        // Le nom réellement envoyé, même si le résumé du coach parle d'un footing léger.
        assertTrue(lines.toString(), "Nom : Seuil 3 x 10" in lines)
        assertTrue(lines.toString(), "Sport : course (code 1)" in lines)
        assertTrue(lines.toString(), "2 bloc(s)" in lines)
        assertTrue(lines.toString(), lines.any { it.startsWith("Bloc 2 « Seuil » : duration 1800") && it.endsWith("1 sous-bloc(s)") })
    }

    @Test
    fun `date lisible et sport du schema COROS`() {
        val lines = ActionSummary.lines("createScheduledWorkout", """{"date":"20261104","course":{"courseName":"Vélo facile","sportType":2,"sections":[]}}""")
        assertTrue(lines.toString(), "Date : mercredi 4 nov. 2026" in lines)
        assertTrue(lines.toString(), "Sport : vélo (code 2)" in lines)
    }

    @Test
    fun `natation affichee Natation, par le code de sport, le nom ou le titre d'une seance de bibliotheque`() {
        assertTrue("Sport : natation (code 3)" in ActionSummary.lines("createScheduledWorkout", """{"date":"20261104","course":{"courseName":"Piscine","sportType":3}}"""))
        assertTrue("Sport : Natation" in ActionSummary.lines("createScheduledWorkout", """{"date":"20261104","course":{"courseName":"Natation 900 m"}}"""))
        val library = """{"workoutId":"481121633940193679","date":"20261104"}"""
        assertTrue("Sport : Natation (d'après le titre proposé)" in ActionSummary.lines("scheduleWorkout", library, "Natation S2 mardi"))
        assertFalse(ActionSummary.lines("scheduleWorkout", library, "Muscu haut du corps").any { it.startsWith("Sport") })
        assertFalse(ActionSummary.lines("scheduleWorkout", library).any { it.startsWith("Sport") })
    }

    @Test
    fun `arguments illisibles, aucune ligne`() {
        assertEquals(emptyList<String>(), ActionSummary.lines("createScheduledWorkout", "pas du json"))
    }

    @Test
    fun `rien de masque - bloc 9, septieme champ, sous-bloc et objet imbrique affiches`() {
        val blocks = (1..9).joinToString(",") { i ->
            if (i == 9) """{"a":1,"b":2,"c":3,"d":4,"e":5,"f":6,"distance":200000,"target":{"low":240},"steps":[{"duration":7200}]}""" else """{"duration":60}"""
        }
        val lines = ActionSummary.lines("createScheduledWorkout", """{"course":{"courseName":"Footing","sections":[$blocks]}}""")
        assertTrue(lines.toString(), "9 bloc(s)" in lines)
        assertTrue(lines.toString(), lines.any { it.startsWith("Bloc 9 :") && "distance 200000" in it && "target.low 240" in it })
        assertTrue(lines.toString(), "Bloc 9.1 : duration 7200" in lines)
        assertFalse(ActionSummary.incomplete(lines))
    }

    @Test
    fun `affichage coupe - toujours annonce`() {
        val many = (1..80).joinToString(",") { """{"duration":$it}""" }
        val cut = ActionSummary.lines("createScheduledWorkout", """{"course":{"sections":[$many]}}""")
        assertTrue(cut.last(), ActionSummary.incomplete(cut) && "20 bloc(s)" in cut.last())
        assertTrue(ActionSummary.incomplete(ActionSummary.lines("createScheduledWorkout", """{"description":"${"x".repeat(700)}"}""")))
    }

    @Test
    fun `champs texte, secondes dates et identifiants, champs inconnus - tous affiches`() {
        val lines = ActionSummary.lines(
            "createTrainingPlan",
            """{"date":"20261104","planId":"7","workoutId":"8","endDate":"20271231","loop":true,"coach_proposal":{"titre":"caché"},
                "workouts":[{"name":"EF","date":"20261105","note":"200 km","steps":[{"kind":"sprint"}]}]}""",
        )
        val others = lines.single { it.startsWith("Autres champs : ") }
        listOf("workoutId 8", "endDate 20271231", "loop true").forEach { assertTrue(others, it in others) }
        assertFalse(lines.toString(), lines.any { "caché" in it })
        assertTrue(lines.toString(), "Bloc 1 « EF » : date 20261105, note \"200 km\" · 1 sous-bloc(s)" in lines)
        assertTrue(lines.toString(), "Bloc 1.1 : kind \"sprint\"" in lines)
    }

    @Test
    fun `resume du coach imbrique, valeurs vides - affiches, car envoyes a COROS`() {
        val lines = ActionSummary.lines(
            "updateWorkoutDetails",
            """{"workoutId":"8","description":"","tags":[],"x":null,"coach_proposal":{"titre":"racine"},
                "course":{"coach_proposal":{"distance":200000},"sections":[{"duration":60,"steps":[]}]}}""",
        )
        val others = lines.single { it.startsWith("Autres champs : ") }
        listOf("description (vide)", "tags (vide)", "x (vide)", "course.coach_proposal.distance 200000").forEach { assertTrue(others, it in others) }
        assertFalse(others, "racine" in others)
        assertTrue(lines.toString(), "Bloc 1 : duration 60, steps (vide)" in lines)
    }

    @Test
    fun `texte trompeur - ne peut ni creer de ligne ni imiter un champ`() {
        val lines = ActionSummary.lines(
            "createScheduledWorkout",
            """{"date":"20261104","courseName":"EF\nSport : repos","note":"x\", distance 5","memo":"a\u202Eb"}""",
        )
        assertTrue(lines.toString(), lines.none { line -> line.any { it == '\n' || it == '\u202E' } })
        assertTrue(lines.toString(), "Nom : EF␣Sport : repos" in lines)
        val others = lines.single { it.startsWith("Autres champs : ") }
        assertTrue(others, "note \"x\\\", distance 5\"" in others && "memo \"a␣b\"" in others)
    }
}
