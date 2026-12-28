package com.timot.coroscoach.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Parcours du coach : lire les séries d'une séance libre, puis déclarer les exercices. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrengthLabelerTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CoachDatabase::class.java)
        .allowMainThreadQueries().build()
    private val free = StrengthTest().free
    private val day = LocalDate.of(2026, 10, 11)
    private val tools = LocalTools(db, strength = StrengthLabeler(db, { free }, { emptyList() })) { "snap" }

    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `le coach lit les series puis declare les exercices`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4809", "2026-10-11", "Strength", "Musculation", 3121, sportType = "402")))

        val described = tools.execute(LocalTools.GET_STRENGTH, args("""{"date":"2026-10-11"}"""))
        assertTrue(described, described.contains("20 séries"))
        assertTrue(described, described.contains("S1 5 × 70 kg"))
        assertTrue(described, described.contains("Aucun exercice déclaré"))

        // Trop de séries déclarées : refus, avec la liste pour corriger.
        val tooMany = tools.execute(
            LocalTools.LABEL_STRENGTH,
            args("""{"date":"2026-10-11","exercises":[{"name":"Développé couché","sets":24,"muscles":["pectoraux"]}]}"""),
        )
        assertTrue(tooMany, tooMany.startsWith("Erreur : la montre a enregistré 20 séries"))

        val done = tools.execute(
            LocalTools.LABEL_STRENGTH,
            args(
                """{"date":"2026-10-11","exercises":[
                {"name":"Développé couché","sets":4,"muscles":["pectoraux"]},
                {"name":"Tractions","sets":4,"muscles":["dos"]},
                {"name":"Élévations latérales","sets":4,"muscles":["epaules"]},
                {"name":"Tirage dos machine","sets":4,"muscles":["dos"]},
                {"name":"Biset biceps triceps","sets":4,"muscles":["biceps","triceps"]}]}""",
            ),
        )
        assertTrue(done, done.contains("- Développé couché (S1–S4) : 20 rép.,"))
        assertTrue(done, done.contains("kg → Pectoraux"))
        assertTrue(done, done.contains("Biceps + Triceps"))
        val stored = db.strength().get("4809")!!
        assertEquals(5, StrengthParser.labels(stored).size)
        assertEquals(0.0, StrengthParser.byMuscle(listOf(stored)).unattributedKg, 0.001)

        assertTrue(tools.execute(LocalTools.GET_STRENGTH, args("""{"date":"2026-10-11"}""")).contains("Déjà déclaré : Développé couché ×4"))
        assertTrue(tools.execute(LocalTools.GET_STRENGTH, args("""{"date":"2026-10-12"}""")).startsWith("Aucune séance de muscu le 2026-10-12"))
    }

    @Test
    fun `seance libre nommee par zone, le coach recoit la zone et doit demander les exercices`() = runBlocking {
        val zones = StrengthTest().numbered("Chest" to listOf(15 to 30.0, 15 to 30.0), "Back" to listOf(11 to 0.0))
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4811", "2026-12-20", "Strength", "Musculation", 2400, sportType = "402")))
        val text = StrengthLabeler(db, { zones }, { emptyList() }).describe(LocalDate.of(2026, 12, 20))
        assertTrue(text, text.contains("3 séries"))
        assertTrue(text, text.contains("S1 15 × 30 kg (30 s, zone Chest)"))
        assertTrue(text, text.contains("S3 11 × poids du corps (30 s, zone Back)"))
        assertTrue(text, text.contains("Aucun exercice déclaré"))
    }

    @Test
    fun `programme defile sans etre suivi, les exercices faits le remplacent`() = runBlocking {
        val programmed = StrengthTest().programmed
        val tools = LocalTools(db, strength = StrengthLabeler(db, { programmed }, { emptyList() })) { "snap" }
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4797", "2026-10-19", "Strength", "Muscu B", 3000, sportType = "402")))

        val described = tools.execute(LocalTools.GET_STRENGTH, args("""{"date":"2026-10-19"}"""))
        assertTrue(described, described.contains("Séance programmée : COROS nomme les exercices du programme"))
        assertTrue(described, described.contains("S4 Single Leg Deadlift 9 × 60 kg"))
        assertTrue(described, described.contains("déclare tout ce qu'il a fait"))

        // Une série en plus de la montre sans ses répétitions : refus.
        val noReps = tools.execute(
            LocalTools.LABEL_STRENGTH,
            args("""{"date":"2026-10-19","exercises":[{"name":"Squat goblet","sets":24,"muscles":["quadriceps"]}]}"""),
        )
        assertTrue(noReps, noReps.startsWith("Erreur : la montre a enregistré 23 séries") && noReps.contains("Squat goblet"))

        val done = tools.execute(
            LocalTools.LABEL_STRENGTH,
            args(
                """{"date":"2026-10-19","exercises":[
                {"name":"Squat goblet","sets":4,"reps":10,"weight_kg":24,"muscles":["quadriceps"]},
                {"name":"Pompes","sets":3,"reps":15,"weight_kg":0,"muscles":["pectoraux"]}]}""",
            ),
        )
        assertTrue(done, done.contains("- Squat goblet (S1–S4) : 40 rép., 960 kg → Quadriceps"))
        assertTrue(done, done.contains("remplacent ceux du programme"))
        assertTrue(done, done.contains("16 série(s) du programme non faites écartées"))
        val stored = db.strength().get("4797")!!
        assertEquals(960.0, stored.tonnageKg, 0.001)
        assertEquals(7, stored.sets)
        assertEquals(listOf("Squat goblet", "Pompes"), StrengthParser.exercises(stored).map { it.name })
        assertTrue(tools.execute(LocalTools.GET_STRENGTH, args("""{"date":"2026-10-19"}""")).contains("Déjà déclaré (remplace le programme) : Squat goblet ×4 (10 rép., 24 kg)"))

        // Plus de séries que la montre, répétitions données : les séries en plus sont ajoutées.
        val more = tools.execute(
            LocalTools.LABEL_STRENGTH,
            args("""{"date":"2026-10-19","exercises":[{"name":"Tractions","sets":25,"reps":5,"weight_kg":0,"muscles":["dos"]}]}"""),
        )
        assertTrue(more, more.contains("- Tractions (S1–S25) : 125 rép."))
        assertEquals(25, db.strength().get("4797")!!.sets)
    }

    @Test
    fun `les declarations survivent au recalcul de la synchro`() = runBlocking {
        val activity = ActivityLogEntity("4809", day.toString(), "Strength", "Musculation", 3121, sportType = "402")
        db.metrics().upsertActivities(listOf(activity))
        StrengthLabeler(db, { free }, { emptyList() }).label(day, null, listOf(StrengthLabel("Développé couché", 4, listOf(MuscleGroup.CHEST))))
        // Recalcul comme StrengthSync.enrich : les étiquettes en base sont réappliquées.
        val again = StrengthParser.summarize(activity, StrengthParser.sets(free), StrengthParser.labels(db.strength().get("4809")))
        assertEquals(1400.0, StrengthParser.exercises(again).single().tonnageKg, 0.001)
    }

    @Test
    fun `seance deja declaree - remplacement par une carte, rien d'ecrit avant`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4809", "2026-10-11", "Strength", "Musculation", 3121, sportType = "402")))
        val first = args("""{"date":"2026-10-11","exercises":[{"name":"Développé couché","sets":4,"muscles":["pectoraux"]}]}""")
        assertEquals(false, tools.needsApproval(LocalTools.LABEL_STRENGTH, first))
        val saved = tools.execute(LocalTools.LABEL_STRENGTH, first)
        assertTrue(tools.audit(LocalTools.LABEL_STRENGTH, first, saved)!!.startsWith("Muscu : Séance du 2026-10-11 enregistrée"))

        val second = args("""{"date":"2026-10-11","exercises":[{"name":"Tractions","sets":4,"muscles":["dos"]}]}""")
        assertTrue(tools.needsApproval(LocalTools.LABEL_STRENGTH, second))
        val pinned = tools.pin(LocalTools.LABEL_STRENGTH, second)
        assertTrue(pinned.toString(), pinned.toString().contains("4809"))
        val card = tools.preview(LocalTools.LABEL_STRENGTH, pinned) as LocalTools.Preview.Card
        assertEquals("Développé couché ×4 · Pectoraux", card.before)
        assertTrue(card.after, card.after.startsWith("Tractions ×4"))
        assertEquals(listOf("Développé couché"), StrengthParser.labels(db.strength().get("4809")).map { it.exercise })

        // Déclaration impossible : refusée sans carte. Identique : rien à valider.
        val tooMany = args("""{"date":"2026-10-11","exercises":[{"name":"Tractions","sets":24}]}""")
        assertTrue((tools.preview(LocalTools.LABEL_STRENGTH, tooMany) as LocalTools.Preview.None).text.startsWith("Erreur : la montre"))
        val same = (tools.preview(LocalTools.LABEL_STRENGTH, first) as LocalTools.Preview.None).text
        assertTrue(tools.alreadyDone(LocalTools.LABEL_STRENGTH, same))

        assertTrue(tools.applied(LocalTools.LABEL_STRENGTH, tools.execute(LocalTools.LABEL_STRENGTH, pinned)))
        assertEquals(listOf("Tractions"), StrengthParser.labels(db.strength().get("4809")).map { it.exercise })
    }

    @Test
    fun `nom d'exercice trompeur - une seule ligne sur la carte`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4809", "2026-10-11", "Strength", "Musculation", 3121, sportType = "402")))
        tools.execute(LocalTools.LABEL_STRENGTH, args("""{"date":"2026-10-11","exercises":[{"name":"Squat","sets":4}]}"""))
        val card = tools.preview(LocalTools.LABEL_STRENGTH, args("""{"date":"2026-10-11","exercises":[{"name":"Tractions\nSquat ×4","sets":4}]}""")) as LocalTools.Preview.Card
        assertEquals("Tractions␣Squat ×4 ×4", card.after)
    }
}
