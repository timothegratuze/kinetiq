package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.SessionLabelEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionLabelsTest {
    private lateinit var db: CoachDatabase
    private val day = LocalDate.of(2026, 10, 14)
    private val free = ActivityLogEntity("481", "2026-10-14", "Outdoor Run", "Barcelone Course", 2700, 8.0, sportType = "100")

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `nom COROS par defaut, pas une competition`() {
        assertFalse(KeySession.matches("Barcelone Course", 2700, runOrBike = true))
        assertFalse(KeySession.matches("Footing · Barcelone Course", 2700, runOrBike = true))
        assertTrue(KeySession.matches("Fractionné 10 x 400 m · Barcelone Course", 2700, runOrBike = true))
        assertTrue(KeySession.matches("Course · Sant Cugat Course", 2700, runOrBike = true))
        assertTrue(KeySession.matches("CROS DE SANTS 10 km — course B : pacing imposé", 2700, runOrBike = true))
        assertTrue(KeySession.matches("Barcelone Course", 100 * 60, runOrBike = true)) // 90 min et plus : séance clé
        assertEquals("VMA 30/30 · Barcelone Course", SessionLabels.title("Barcelone Course", SessionLabels.Kind.VO2, " 30/30 "))
        val label = SessionLabelEntity("481", "2026-10-14", "footing", "", "Barcelone Course")
        assertEquals("Footing · Barcelone Course", SessionLabels.apply(free, label).title)
        assertEquals(free, SessionLabels.apply(free, null))
    }

    private fun lap(m: Double, pace: Double) = LapAnalysis.Lap(m, m / 1000 * pace, pace, null, 160, null, null, null, null, null)

    @Test
    fun `seance libre etiquetee, renommee, debrief en seance cle, tours relus`() = runBlocking {
        db.metrics().upsertActivities(listOf(free))
        db.debriefs().upsert(ActivityDebriefEntity(labelId = "481", date = "2026-10-14", sport = "Outdoor Run", title = "Barcelone Course", stats = "8 km", details = "", keySession = false, status = DebriefStatus.BASELINE))
        val reps = (1..10).flatMap { listOf(lap(400.0, 220.0), lap(200.0, 420.0)) }
        val laps = listOf(lap(2000.0, 330.0)) + reps + lap(1500.0, 330.0)
        var reread: ActivityLogEntity? = null
        val labeler = SessionLabeler(db) { a -> reread = a; ActivityDetailEntity(a.labelId, a.date, laps = LapAnalysis.encode(laps)) }
        val tools = LocalTools(db, sessions = labeler) { null }
        val args = buildJsonObject {
            put("date", JsonPrimitive("2026-10-14"))
            put("kind", JsonPrimitive("fractionne"))
            put("structure", JsonPrimitive("10 x 400 m r 200 m"))
        }
        val result = tools.execute(LocalTools.LABEL_SESSION, args)
        assertEquals(
            "Séance du 14 oct. étiquetée : « Fractionné 10 x 400 m r 200 m · Barcelone Course ». Séance clé. Tours relus : 10 répétitions repérées (10 × 400 m).",
            result,
        )
        assertEquals("Séance du 14 oct. étiquetée : « Fractionné 10 x 400 m r 200 m · Barcelone Course »", tools.audit(LocalTools.LABEL_SESSION, args, result))
        assertEquals("Fractionné 10 x 400 m r 200 m · Barcelone Course", reread!!.title)
        assertEquals(reread!!.title, db.metrics().activitiesBetween("2026-10-14", "2026-10-14").single().title)
        assertTrue(db.debriefs().get("481")!!.keySession)
        // Nouvelle étiquette : pas d'empilement des noms ; retrait : nom COROS rendu.
        labeler.label(day, null, "footing")
        assertEquals("Footing · Barcelone Course", db.metrics().activitiesBetween("2026-10-14", "2026-10-14").single().title)
        assertFalse(db.debriefs().get("481")!!.keySession)
        assertTrue(labeler.label(day, null, SessionLabels.NONE).startsWith("Étiquette retirée : « Barcelone Course »."))
        assertEquals(emptyList<SessionLabelEntity>(), db.sessionLabels().all())
    }

    @Test
    fun `repetitions invisibles, kind inconnu, plusieurs seances`() = runBlocking {
        db.metrics().upsertActivities(listOf(free))
        val km = (1..8).map { lap(1000.0, 300.0) }
        val labeler = SessionLabeler(db) { a -> ActivityDetailEntity(a.labelId, a.date, laps = LapAnalysis.encode(km)) }
        assertTrue(labeler.label(day, null, "vma", "10 x 400 m").contains("les répétitions ne s'y voient pas"))
        assertTrue(labeler.label(day, null, "sprint").startsWith("Erreur : kind inconnu"))
        db.metrics().upsertActivities(listOf(free.copy(labelId = "482", title = "Vélo")))
        assertTrue(labeler.label(day, null, "footing").startsWith("Plusieurs séances le 2026-10-14 : précise label_id"))
        assertTrue(SessionLabeler(db) { null }.label(day, "481", "footing").endsWith("Tours non relus (COROS indisponible) : l'analyse garde l'ancien nom."))
    }
}
