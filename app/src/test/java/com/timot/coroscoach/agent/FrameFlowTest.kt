package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FrameFlowTest {
    private lateinit var db: CoachDatabase
    private val today = LocalDate.of(2026, 10, 26)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /** 3 semaines de 32 km (8 + 10 + 14) avant la semaine en cours. */
    private suspend fun history() {
        db.metrics().upsertActivities(
            listOf(5, 12, 19).flatMap { d ->
                listOf(1 to 8.0, 3 to 10.0, 6 to 14.0).map { (offset, km) ->
                    val date = LocalDate.of(2026, 10, d).plusDays(offset.toLong()).toString()
                    ActivityLogEntity(labelId = "$date", date = date, sport = "Run", title = "Footing", durationSeconds = (km * 330).toInt(), distanceKm = km)
                }
            },
        )
    }

    @Test
    fun `faits de l'historique, charpente active enregistree puis remplacee`() = runBlocking {
        history()
        val facts = FrameFlow.facts(db, today)
        assertEquals(32.0, facts.baseKm, 0.01)
        assertEquals(14.0, facts.longestKm!!, 0.0)
        assertEquals(330.0, facts.easyPaceSec, 0.5)
        assertEquals(3, facts.runDays)

        val race = RaceEntity(id = 1, name = "Cursa", date = "2027-01-17", distanceKm = 10.0, priority = RacePriority.A).also { db.races().insert(it) }
        val (first, weeks) = FrameFlow.create(db, race, 4, today)
        assertEquals(listOf(FrameStatus.ACTIVE, "TEN_K", "Cursa"), listOf(first.status, first.distance, first.raceName))
        assertEquals(12, db.frames().weeks(first.id).size)
        assertEquals(weeks, db.frames().weeks(first.id))
        val (second, _) = FrameFlow.create(db, null, 4, today)
        assertEquals(second.id, db.frames().active()!!.id)
        assertEquals(FrameStatus.ARCHIVED, db.frames().all().first { it.id == first.id }.status)
    }

    @Test
    fun `apres une course, un brouillon une seule fois, adopte depuis Plan`() = runBlocking {
        history()
        val closing = RaceEntity(id = 1, name = "Cros de Vaise", date = "2026-10-25", distanceKm = 10.0, priority = RacePriority.A)
        val next = RaceEntity(id = 2, name = "Semi", date = "2027-02-14", distanceKm = 21.0975, priority = RacePriority.A)
        db.races().insert(closing)
        db.races().insert(next)
        val draft = FrameFlow.afterRace(db, closing, today)!!
        assertEquals(listOf(FrameStatus.DRAFT, "Semi", 1L), listOf(draft.status, draft.raceName, draft.sourceRaceId))
        // Récupération du 10 km (7 jours, jusqu'au 1/11) : première semaine sans séance clé.
        assertEquals("RECOVERY", db.frames().weeks(draft.id).first().phase)
        assertNull(FrameFlow.afterRace(db, closing, today))
        FrameFlow.adopt(db, draft.id)
        assertEquals(draft.id, db.frames().active()!!.id)
        assertNull(db.frames().draft())
    }

    @Test
    fun `outil build_frame - prochaine course A, ou message sans course`() = runBlocking {
        history()
        val tools = LocalTools(db) { "snap" }
        val none = tools.execute(LocalTools.BUILD_FRAME, Json.parseToJsonElement("""{"run_days":4}""").jsonObject)
        assertTrue(none, none.startsWith("Aucune course A à venir"))
        db.races().insert(RaceEntity(name = "Cursa Saint André", date = LocalDate.now().plusWeeks(12).toString(), distanceKm = 10.0, priority = RacePriority.A))
        // Aperçu de la carte à valider : la charpente est calculée, rien n'est enregistré.
        val card = tools.preview(LocalTools.BUILD_FRAME, Json.parseToJsonElement("""{"run_days":4}""").jsonObject) as LocalTools.Preview.Card
        assertTrue(card.title, card.title.startsWith("Nouvelle charpente : Modèle 10 km : Cursa Saint André"))
        assertEquals("Aucune charpente active", card.before)
        assertTrue(card.detail.lines().count { it.startsWith("- ") } >= 12)
        assertEquals(null, db.frames().active())
        assertTrue(db.frames().all().isEmpty())
        val result = tools.execute(LocalTools.BUILD_FRAME, Json.parseToJsonElement("""{"run_days":4}""").jsonObject)
        assertTrue(result, result.startsWith("Charpente enregistrée et active (onglet Plan) : Modèle 10 km : Cursa Saint André"))
        assertTrue(result.lines().count { it.startsWith("- ") } >= 12)
        // L'aperçu annonçait ce qui a été enregistré, et une nouvelle carte dirait quelle charpente elle archive.
        assertEquals(card.detail, result.removePrefix("Charpente enregistrée et active (onglet Plan) : "))
        val again = tools.preview(LocalTools.BUILD_FRAME, Json.parseToJsonElement("""{"run_days":5}""").jsonObject) as LocalTools.Preview.Card
        assertTrue(again.before, again.before.startsWith("Charpente active : Modèle 10 km : Cursa Saint André") && again.before.endsWith("(archivée si tu valides)"))
        assertEquals("Charpente enregistrée et active : Modèle 10 km : Cursa Saint André le ${LocalDate.now().plusWeeks(12).format(java.time.format.DateTimeFormatter.ofPattern("d/MM"))}, 4 jours de course, volume de départ ${db.frames().active()!!.baseKm.fr(1)} km, pic ${db.frames().active()!!.peakKm.fr(1)} km.", tools.audit(LocalTools.BUILD_FRAME, Json.parseToJsonElement("{}").jsonObject, result))
    }

    @Test
    fun `outil adjust_week_targets - refus hors bornes, semaine mise a jour sinon`() = runBlocking {
        history()
        val tools = LocalTools(db) { "snap" }
        assertEquals("Erreur : aucune charpente active (build_frame d'abord).", tools.execute(LocalTools.ADJUST_WEEK, Json.parseToJsonElement("""{"volume_km":30,"reason":"x"}""").jsonObject))
        db.races().insert(RaceEntity(name = "Cursa", date = LocalDate.now().plusWeeks(12).toString(), distanceKm = 10.0, priority = RacePriority.A))
        tools.execute(LocalTools.BUILD_FRAME, Json.parseToJsonElement("""{"run_days":4}""").jsonObject)
        val frame = db.frames().active()!!
        val start = WeekBrief.targetStart(LocalDate.now()).toString()
        val before = db.frames().weeks(frame.id).single { it.weekStart == start }
        val refused = tools.execute(LocalTools.ADJUST_WEEK, Json.parseToJsonElement("""{"volume_km":${before.targetKm * 2},"reason":"forme"}""").jsonObject)
        assertTrue(refused, refused.startsWith("Ajustement refusé : volume"))
        val ok = tools.execute(LocalTools.ADJUST_WEEK, Json.parseToJsonElement("""{"volume_km":${before.targetKm * 0.9},"reason":"séance clé manquée jeudi"}""").jsonObject)
        assertTrue(ok, ok.startsWith("Cibles ajustées pour la semaine du $start"))
        val after = db.frames().weeks(frame.id).single { it.weekStart == start }
        assertEquals(before.targetKm * 0.9, after.effectiveKm, 0.01)
        assertEquals("séance clé manquée jeudi", after.adjustmentReason)
        assertTrue(tools.audit(LocalTools.ADJUST_WEEK, Json.parseToJsonElement("{}").jsonObject, ok)!!.endsWith("ajusté par Argon : séance clé manquée jeudi."))
    }

    @Test
    fun `recalage - seances chaudes ecartees, meteo lue seulement si la chaleur n'est pas exclue`() = runBlocking {
        val monday = PlanRules.monday(today)
        val frameId = db.frames().insert(PlanFrameEntity(startDate = monday.minusWeeks(2).toString(), runDays = 4, baseKm = 30.0, peakKm = 36.0))
        // Semaine d'il y a 2 semaines : chaleur exclue au brief ; semaine dernière : chaleur prévue.
        db.frames().insertWeeks(
            listOf(
                FrameWeekEntity(frameId, monday.minusWeeks(2).toString(), "BASE", targetKm = 30.0, longRunMaxMin = 80, keys = "THRESHOLD,LONG", why = "Base", heatExpected = false),
                FrameWeekEntity(frameId, monday.minusWeeks(1).toString(), "BASE", targetKm = 33.0, longRunMaxMin = 80, keys = "THRESHOLD,LONG", why = "Base", heatExpected = true),
            ),
        )
        val laps = LapAnalysis.encode(List(2) { LapAnalysis.Lap(1000.0, 330.0, 330.0, null, null, null, null, null, null, null) } + List(5) { LapAnalysis.Lap(1000.0, 245.0, 245.0, null, null, null, null, null, null, null) } + List(4) { LapAnalysis.Lap(200.0, 80.0, 400.0, null, null, null, null, null, null, null) })
        val days = listOf(monday.minusWeeks(2).plusDays(1), monday.minusWeeks(1).plusDays(1))
        db.metrics().upsertActivities(days.map { ActivityLogEntity(labelId = "$it", date = it.toString(), sport = "Run", title = "5 x 1000 m @ 4:18-4:22", durationSeconds = 2800, distanceKm = 8.0) })
        days.forEach { db.details().upsert(com.timot.coroscoach.data.db.ActivityDetailEntity(labelId = "$it", date = it.toString(), laps = laps)) }
        val asked = mutableListOf<LocalDate>()
        val checks = PaceDrift.checks(db, today) { d -> asked += d; true }
        // Semaine sans chaleur prévue : pas de météo lue, séance gardée ; semaine chaude : séance écartée.
        assertEquals(listOf(days[1]), asked)
        assertEquals(listOf(days[0]), checks.map { it.date })
    }

    @Test
    fun `texte de la charpente - semaine en cours, suite bornee, points signales`() {
        val frame = PlanFrameEntity(id = 1, raceName = "Cursa", raceDate = "2027-01-17", distance = "TEN_K", startDate = "2026-10-26", runDays = 4, baseKm = 30.0, peakKm = 39.0, notes = "Préparation courte : 3 semaine(s) pour 10 à 14 conseillées.")
        val weeks = (0 until 12).map { k ->
            FrameWeekEntity(1, today.plusWeeks(k.toLong()).toString(), if (k < 10) "SPECIFIC" else "TAPER", deload = k == 3, targetKm = 30.0 + k, longRunMaxMin = 80, keys = "VO2,THRESHOLD,LONG", why = "Spécifique : VO2max et seuil.")
        }
        assertEquals("Spécifique · 31 km · sortie longue ≤ 1 h 20 · VMA, seuil, sortie longue", FrameText.line(weeks[1]))
        assertEquals("Spécifique (allégée) · 33 km · sortie longue ≤ 1 h 20 · VMA, seuil, sortie longue", FrameText.line(weeks[3]))
        val text = FrameText.describe(frame, weeks, today.plusDays(8))
        assertTrue(text.length <= FrameText.MAX_CHARS)
        assertTrue(text, text.startsWith("Modèle 10 km : Cursa le 17/01 ; 4 jours de course par semaine ; pic 39 km.\nSemaine en cours (du 2/11, 2/12) : Spécifique · 31 km"))
        assertTrue(text.contains("\nEnsuite : 9/11 Spécifique · 32 km"))
        assertTrue(text.endsWith("\nÀ signaler : Préparation courte : 3 semaine(s) pour 10 à 14 conseillées."))
    }

    @Test
    fun `volume de reference lu sur 26 semaines, charpente qui remonte apres une baisse`() = runBlocking {
        // 4 semaines à 50 km il y a 10 à 7 semaines, puis 3 semaines à 20 km.
        val monday = PlanRules.monday(today)
        fun week(ago: Int, km: Double): ActivityLogEntity {
            val date = monday.minusWeeks(ago.toLong()).plusDays(1).toString()
            return ActivityLogEntity(labelId = "w$ago", date = date, sport = "Run", title = "Footing", durationSeconds = (km * 330).toInt(), distanceKm = km)
        }
        db.metrics().upsertActivities(listOf(10, 9, 8, 7).map { week(it, 50.0) } + listOf(3, 2, 1).map { week(it, 20.0) })
        val facts = FrameFlow.facts(db, today)
        assertEquals(20.0, facts.baseKm, 0.01)
        assertEquals(50.0, facts.referenceKm!!, 0.01)

        val race = RaceEntity(id = 1, name = "Cursa", date = "2027-01-17", distanceKm = 10.0, priority = RacePriority.A).also { db.races().insert(it) }
        val (frame, weeks) = FrameFlow.create(db, race, 4, today)
        // Départ 20 km, pic du modèle 26 km ; référence 50 km, plafonnée au double du départ (40 km).
        assertTrue("pic ${frame.peakKm}", frame.peakKm > 26.0)
        assertTrue(frame.notes, frame.notes.contains("Volume de référence 50 km par semaine"))
        assertTrue(weeks.first().why, weeks.first().why.contains("reconstruction"))
    }
}
