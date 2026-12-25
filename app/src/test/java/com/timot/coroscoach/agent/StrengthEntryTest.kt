package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.testutil.FakeCoros
import com.timot.coroscoach.testutil.TestCoachApp
import com.timot.coroscoach.ui.SetForm
import com.timot.coroscoach.ui.forms
import com.timot.coroscoach.ui.toRows
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Saisie rapide de la muscu : séance de l'app sans séance COROS, ajout à la séance COROS, reprise à son arrivée. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrengthEntryTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val db get() = container.db
    private val day = LocalDate.of(2026, 11, 30)
    private val today = LocalDate.of(2026, 12, 1)
    private val free = StrengthTest().free

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    private fun squat(rpe: Double? = 9.0) = StrengthEntry.Entry(day, "Squat", sets = 5, reps = 5, weightKg = 100.0, rpe = rpe)

    @Test
    fun `sans seance COROS, seance de l'app, puis exercices ajoutes a la meme`() = runBlocking {
        val first = container.strengthEntry.save(squat(), today)
        assertTrue(first.text, first is StrengthEntry.Result.Saved)
        assertEquals("manual-2026-11-30-1", (first as StrengthEntry.Result.Saved).labelId)
        container.strengthEntry.save(StrengthEntry.Entry(day, "Soulevé de terre", 3, 5, 140.0, 8.5), today)
        val sessions = db.strength().on(day.toString())
        assertEquals(1, sessions.size)
        val exercises = StrengthParser.exercises(sessions.single()).associateBy { it.name }
        assertEquals(setOf("Squat", "Soulevé de terre"), exercises.keys)
        assertEquals(2500.0, exercises.getValue("Squat").tonnageKg, 0.01)
        assertEquals(9.0, exercises.getValue("Squat").rpe!!, 0.0)
        assertEquals(8, sessions.single().sets)
        // Fraîcheur : RPE 9, lourd dès la première séance ; le soulevé de terre charge les ischios.
        val states = MuscleFreshness.compute(sessions, emptyList(), day)
        assertEquals(day.plusDays(2), states.single { it.zone == MuscleFreshness.Zone.QUADS }.freeFrom)
        assertNotNull(states.single { it.zone == MuscleFreshness.Zone.POSTERIOR }.freeFrom)
        assertEquals(listOf("Squat", "Soulevé de terre"), container.strengthEntry.recentExercises(today))
    }

    @Test
    fun `ecran de seance sans seance COROS - seance de l'app remplacee a chaque enregistrement`() = runBlocking {
        val entry = container.strengthEntry
        val rows = List(3) { StrengthEntry.Row("Squat", 5, 100.0, 8.0) } + StrengthEntry.Row("Squat", 3, 110.0, 9.0) + StrengthEntry.Row("Fentes", 10, 20.0)
        val saved = entry.saveSession(day, rows, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        // Date du message en toutes lettres, comme dans le reste de l'app (pas « 2026-11-30 »).
        assertTrue(saved.text, saved.text.startsWith("Séance du lundi 30 novembre enregistrée : 5 séries"))
        val labels = StrengthParser.labels(db.strength().on(day.toString()).single())
        assertEquals(listOf(3 to 100.0, 1 to 110.0, 1 to 20.0), labels.map { it.sets to it.weightKg })
        // Brouillon relu tel quel, puis corrigé : remplacé, pas ajouté.
        val draft = entry.draft(day)
        assertEquals(null, draft.labelId)
        assertEquals(rows, draft.rows)
        entry.saveSession(day, rows.dropLast(1), today)
        assertEquals(listOf("Squat"), StrengthParser.exercises(db.strength().on(day.toString()).single()).map { it.name })
        // Série sans nom au milieu : refusée ; à la fin : ignorée.
        assertTrue(entry.saveSession(day, listOf(StrengthEntry.Row("", 5, 50.0), StrengthEntry.Row("Squat", 5, 100.0)), today) is StrengthEntry.Result.Error)
        assertTrue(entry.saveSession(day, listOf(StrengthEntry.Row("Squat", 0, 100.0)), today) is StrengthEntry.Result.Error)
    }

    @Test
    fun `ecran de seance avec seance COROS libre - series de la montre preremplies, a nommer`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4813", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        val entry = StrengthEntry(db, StrengthLabeler(db, { free }, { emptyList() }))
        val draft = entry.draft(day)
        assertEquals("4813", draft.labelId)
        assertTrue(draft.watch)
        assertEquals(20, draft.rows.size)
        assertEquals(StrengthEntry.Row("", 5, 70.0), draft.rows.first())
        // Les 4 premières nommées avec leur RPE, le reste laissé sans nom.
        val rows = draft.rows.mapIndexed { i, r -> if (i < 4) r.copy(exercise = "Développé couché", rpe = 8.0) else r }
        val saved = entry.saveSession(day, rows, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        assertEquals(listOf(StrengthLabel("Développé couché", 4, reps = 5, weightKg = 70.0, rpe = 8.0)), StrengthParser.labels(db.strength().get("4813")))
        val bench = StrengthParser.exercises(db.strength().get("4813")!!).single()
        assertEquals(List(4) { SetDone(5, 70.0, 8.0) }, bench.series)
        // Relue : les séries nommées puis les autres, toujours sans nom.
        assertEquals(rows, entry.draft(day).rows)
    }

    /** Séance libre numérotée par la montre : charges variables, puis deux exercices au poids du corps qui se suivent. */
    private val numbered = StrengthTest().numbered(
        "Chest" to listOf(10 to 40.0, 8 to 45.0, 6 to 50.0),
        "Back" to listOf(9 to 0.0, 7 to 0.0),
        null to listOf(25 to 0.0, 20 to 0.0),
    )

    private suspend fun numberedEntry(labelId: String): StrengthEntry {
        db.metrics().upsertActivities(listOf(ActivityLogEntity(labelId, day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        return StrengthEntry(db, StrengthLabeler(db, { numbered }, { emptyList() }))
    }

    @Test
    fun `seance libre numerotee par la montre, un seul nom par exercice`() = runBlocking {
        val entry = numberedEntry("4815")
        val opened = forms(entry.draft(day).rows)
        assertEquals(listOf(1 to "Chest", 2 to "Back", 3 to ""), opened.map { it.block to it.zone })
        assertEquals(listOf(3, 2, 2), opened.map { it.sets.size })
        assertEquals(listOf("", "", ""), opened.map { it.name })
        // Une série oubliée par la montre, ajoutée au premier exercice : les suivants glissent d'une série, pas de nom.
        val names = listOf("Développé couché", "Tractions", "Gainage")
        val named = opened.mapIndexed { i, f -> f.copy(name = names[i], sets = if (i == 0) f.sets + SetForm("4", "52,5", 9.0) else f.sets) }
        val saved = entry.saveSession(day, toRows(named).first!!, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        val reopened = forms(entry.draft(day).rows)
        assertEquals(named.map { it.name to it.sets }, reopened.map { it.name to it.sets })
        assertEquals(
            listOf("Développé couché" to listOf(10, 8, 6, 4), "Tractions" to listOf(9, 7), "Gainage" to listOf(25, 20)),
            StrengthParser.exercises(db.strength().get("4815")!!).map { e -> e.name to e.series.map { it.reps } },
        )
    }

    @Test
    fun `seance libre numerotee nommee en partie, la zone n'est jamais un nom`() = runBlocking {
        val entry = numberedEntry("4816")
        val opened = forms(entry.draft(day).rows)
        // Exercice sans nom au milieu : refusé, même avec une zone.
        val hole = entry.saveSession(day, toRows(listOf(opened[0], opened[1], opened[2].copy(name = "Gainage"))).first!!, today)
        assertTrue(hole.text, hole is StrengthEntry.Result.Error)
        assertNull(db.strength().get("4816"))
        val saved = entry.saveSession(day, toRows(listOf(opened[0].copy(name = "Développé couché")) + opened.drop(1)).first!!, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        assertEquals(listOf("Développé couché"), StrengthParser.exercises(db.strength().get("4816")!!).map { it.name })
        // Relue : les autres attendent toujours leur nom, un bloc chacun, avec leur zone.
        val reopened = forms(entry.draft(day).rows)
        assertEquals(listOf("Développé couché", "", ""), reopened.map { it.name })
        assertEquals(opened.drop(1), reopened.drop(1))
    }

    @Test
    fun `saisie invalide refusee`() = runBlocking {
        val entry = container.strengthEntry
        assertTrue(entry.save(squat().copy(exercise = " "), today) is StrengthEntry.Result.Error)
        assertTrue(entry.save(squat().copy(sets = 0), today) is StrengthEntry.Result.Error)
        assertTrue(entry.save(squat(rpe = 9.3), today) is StrengthEntry.Result.Error)
        assertTrue(entry.save(squat(rpe = 5.0), today) is StrengthEntry.Result.Error)
        assertTrue(entry.save(squat().copy(date = today.plusDays(1)), today) is StrengthEntry.Result.Error)
        assertTrue(db.strength().on(day.toString()).isEmpty())
    }

    @Test
    fun `seance COROS du jour deja la, exercice declare sur elle`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4809", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        val entry = StrengthEntry(db, StrengthLabeler(db, { free }, { emptyList() }))
        val saved = entry.save(StrengthEntry.Entry(day, "Développé couché", 4, 5, 70.0, 8.0), today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        assertEquals("4809", (saved as StrengthEntry.Result.Saved).labelId)
        val session = db.strength().get("4809")!!
        assertEquals(listOf(StrengthLabel("Développé couché", 4, reps = 5, weightKg = 70.0, rpe = 8.0)), StrengthParser.labels(session))
        // Deuxième exercice : à la suite du premier.
        entry.save(StrengthEntry.Entry(day, "Tractions", 4, 6, 0.0), today)
        assertEquals(listOf("Développé couché", "Tractions"), StrengthParser.labels(db.strength().get("4809")).map { it.exercise })
        assertTrue(db.strength().on(day.toString()).none { StrengthEntry.isManual(it.labelId) })
    }

    @Test
    fun `seance COROS dans l'historique mais pas encore detaillee, saisie suivante reprend la premiere`() = runBlocking {
        container.strengthEntry.save(squat(), today)
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4811", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        val entry = StrengthEntry(db, StrengthLabeler(db, { free }, { emptyList() }))
        val saved = entry.save(StrengthEntry.Entry(day, "Fentes", 3, 10, 20.0), today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        assertEquals(listOf("Squat", "Fentes"), StrengthParser.labels(db.strength().get("4811")).map { it.exercise })
        assertEquals(listOf("4811"), db.strength().on(day.toString()).map { it.labelId })
    }

    @Test
    fun `seance programmee sur la montre, le programme est garde et l'exercice ajoute a la suite`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4812", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        val programmed = StrengthTest().programmed
        val entry = StrengthEntry(db, StrengthLabeler(db, { programmed }, { emptyList() }))
        val saved = entry.save(StrengthEntry.Entry(day, "Hip Thrust", 3, 10, 60.0, 8.0), today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        val session = db.strength().get("4812")!!
        val labels = StrengthParser.labels(session)
        assertEquals("Hip Thrust", labels.last().exercise)
        val names = StrengthParser.exercises(session).map { it.name }
        assertTrue(names.toString(), "Single Leg Deadlift" in names && "Hip Thrust" in names)
        assertEquals(StrengthParser.sets(programmed).size + 3, session.sets)
    }

    @Test
    fun `RPE saisi garde quand le coach redeclare l'exercice sans RPE`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4809", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        val labeler = StrengthLabeler(db, { free }, { emptyList() })
        StrengthEntry(db, labeler).save(StrengthEntry.Entry(day, "Développé couché", 4, 5, 70.0, 8.0), today)
        labeler.label(day, "4809", listOf(StrengthLabel("Développé couché", 4, reps = 5, weightKg = 72.5), StrengthLabel("Tractions", 4)))
        val labels = StrengthParser.labels(db.strength().get("4809"))
        assertEquals(listOf(8.0, null), labels.map { it.rpe })
        assertTrue(labeler.describe(day, "4809").contains("RPE 8"))
    }

    @Test
    fun `seance COROS arrivee apres la saisie, exercices repris, seance de l'app supprimee`() = runBlocking {
        container.strengthEntry.save(squat(), today)
        app.connectCoros()
        app.coros.tools = app.coros.tools + StrengthSync.LAP_TOOL
        app.coros.onTool = { name, _ -> FakeCoros.Reply.Text(if (name == StrengthSync.LAP_TOOL) free else "{}") }
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4810", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        assertEquals(1, container.strengthSync.enrich(day.minusDays(1).toString()))
        val sessions = db.strength().on(day.toString())
        assertEquals(listOf("4810"), sessions.map { it.labelId })
        assertEquals(listOf(StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 9.0)), StrengthParser.labels(sessions.single()))
        assertEquals(9.0, StrengthParser.exercises(sessions.single()).single { it.name == "Squat" }.rpe!!, 0.0)
        assertNull(db.strength().get("manual-2026-11-30-1"))
    }

    @Test
    fun `exercices connus incluent tout l'historique et dedupliquent sans accents`() = runBlocking {
        val oldDay = today.minusDays(120)
        db.strength().upsert(
            listOf(
                StrengthParser.summarize(
                    StrengthEntry.placeholder("manual-old", oldDay),
                    emptyList(),
                    listOf(
                        StrengthLabel("MTS Row", 3, reps = 10, weightKg = 50.0),
                        StrengthLabel("Developpe couche", 3, reps = 8, weightKg = 60.0),
                    ),
                ),
                StrengthParser.summarize(
                    StrengthEntry.placeholder("manual-new", day),
                    emptyList(),
                    listOf(StrengthLabel("Développé couché", 4, reps = 8, weightKg = 65.0)),
                ),
            ),
        )
        assertEquals(listOf("Développé couché", "MTS Row", "Squat", "Soulevé de terre"), container.strengthEntry.knownExercises())
    }

    @Test
    fun `saveSession sur seance COROS passe le debrief en attente a local`() = runBlocking {
        db.metrics().upsertActivities(listOf(ActivityLogEntity("4814", day.toString(), "Strength", "Musculation", 3121, sportType = "402")))
        db.debriefs().upsert(
            com.timot.coroscoach.data.db.ActivityDebriefEntity(
                labelId = "4814",
                date = day.toString(),
                sport = "Strength",
                sportType = "402",
                title = "Musculation",
                stats = "52:01",
                details = "",
                keySession = false,
                status = com.timot.coroscoach.data.db.DebriefStatus.AWAITING,
            ),
        )
        val entry = StrengthEntry(db, StrengthLabeler(db, { free }, { emptyList() }))
        val draft = entry.draft(day)
        val rows = draft.rows.take(4).map { it.copy(exercise = "MTS Row", rpe = 8.0) }
        val saved = entry.saveSession(day, rows, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        assertEquals(com.timot.coroscoach.data.db.DebriefStatus.LOCAL, db.debriefs().get("4814")!!.status)
    }

    @Test
    fun `seance passee relue et modifiable hors ligne meme sans details dans labels`() = runBlocking {
        val past = LocalDate.of(2026, 8, 24)
        val stored = StrengthParser.summarize(
            ActivityLogEntity("4798", past.toString(), "Strength", "Musculation", 2400, sportType = "402"),
            listOf(
                StrengthSet("Bench Press", 5, 75.0, 30.0),
                StrengthSet("Bench Press", 5, 70.0, 30.0),
            ),
            labels = listOf(StrengthLabel("Bench Press", 2, muscles = listOf(MuscleGroup.CHEST))),
        )
        db.strength().upsert(listOf(stored))

        // COROS indisponible (laps = null) : draft() relit les séries enregistrées et saveSession() enregistre hors ligne en gardant muscles.
        val offline = StrengthEntry(db, StrengthLabeler(db, { null }, { emptyList() }))
        val draft = offline.draft(past)
        assertEquals("4798", draft.labelId)
        assertEquals(listOf(StrengthEntry.Row("Bench Press", 5, 75.0), StrengthEntry.Row("Bench Press", 5, 70.0)), draft.rows)

        val edited = listOf(
            StrengthEntry.Row("Bench Press", 5, 80.0, 8.5),
            StrengthEntry.Row("Bench Press", 5, 75.0, 8.0),
        )
        val saved = offline.saveSession(past, edited, today)
        assertTrue(saved.text, saved is StrengthEntry.Result.Saved)
        val updated = db.strength().get("4798")!!
        assertEquals(775.0, updated.tonnageKg, 0.01)
        assertEquals(listOf(MuscleGroup.CHEST), StrengthParser.exercises(updated).single().muscles)
    }

    @Test
    fun `recentSessions renvoie les seances de la plus recente a la plus ancienne`() = runBlocking {
        db.strength().upsert(
            listOf(
                StrengthParser.summarize(StrengthEntry.placeholder("m1", day.minusDays(10)), emptyList(), listOf(StrengthLabel("Squat", 3, reps = 5, weightKg = 100.0))),
                StrengthParser.summarize(StrengthEntry.placeholder("m2", day), emptyList(), listOf(StrengthLabel("Bench Press", 4, reps = 6, weightKg = 85.0))),
            ),
        )
        assertEquals(listOf(day.toString(), day.minusDays(10).toString()), container.strengthEntry.recentSessions().map { it.date })
    }
}
