package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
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

/** Charpente adaptée au volume réalisé sur plusieurs semaines : constat, calcul, carte. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FrameAdaptTest {
    private lateinit var db: CoachDatabase

    /** Lundi de la première semaine ; « aujourd'hui » est le mercredi de la 4e. */
    private val first = LocalDate.of(2026, 10, 26)
    private val today = first.plusWeeks(3).plusDays(2)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun frame(start: LocalDate = first) = PlanFrameEntity(id = 1, startDate = start.toString(), runDays = 4, baseKm = 30.0, peakKm = 40.0, distance = "TEN_K", notes = "Préparation courte.")

    /** 30, 32, 34 faites ; 36 en cours ; puis allégée, 38, 40, affûtage à 80 et 55 % du pic. */
    private fun weeks(start: LocalDate = first) = listOf(
        Triple("BASE", 30.0, false), Triple("BASE", 32.0, false), Triple("BASE", 34.0, false), Triple("SPECIFIC", 36.0, false),
        Triple("SPECIFIC", 27.0, true), Triple("SPECIFIC", 38.0, false), Triple("SPECIFIC", 40.0, false),
        Triple("TAPER", 32.0, false), Triple("TAPER", 22.0, false),
    ).mapIndexed { k, (phase, km, deload) ->
        FrameWeekEntity(1, start.plusWeeks(k.toLong()).toString(), phase, deload, km, 90, if (k == 8) "RACE" else "THRESHOLD,LONG", "Pourquoi")
    }

    private fun done(vararg km: Double) = km.mapIndexed { k, v -> first.plusWeeks(k.toLong()) to v }.toMap()
    private fun trend(done: Map<LocalDate, Double>, weeks: List<FrameWeekEntity> = weeks(), frame: PlanFrameEntity = frame(), statuses: List<AthleteStatusEntity> = emptyList()) =
        FrameAdapt.trend(frame, weeks, done, statuses, today)

    @Test
    fun `constat - deux semaines au-dessus, trois en dessous, une seule ne suffit pas`() {
        val above = trend(done(30.0, 38.0, 41.0))!!
        assertEquals("2 semaines de suite au-dessus de la charpente (+20 %) : 38 km pour 32, 41 km pour 34", FrameAdapt.describe(above))
        assertNull(trend(done(30.0, 32.0, 41.0)))
        assertNull(trend(done(30.0, 38.0, 34.0)))
        assertNull(trend(done(30.0, 25.0, 26.0)))
        assertEquals("3 semaines de suite en dessous de la charpente (−22 %) : 24 km pour 30, 25 km pour 32, 26 km pour 34", FrameAdapt.describe(trend(done(24.0, 25.0, 26.0))!!))
        // La semaine en cours compte dès qu'elle dépasse la cible, jamais comme semaine en dessous.
        assertEquals(2, trend(done(30.0, 32.0, 41.0, 42.0))!!.weeks.size)
        assertEquals(3, trend(done(24.0, 25.0, 26.0, 5.0))!!.weeks.size)
    }

    @Test
    fun `constat - semaines qui ne disent rien de la tendance`() {
        val over = done(30.0, 38.0, 41.0)
        assertNull(trend(over, weeks().mapIndexed { k, w -> if (k == 2) w.copy(weekKind = WeekKind.BUSY) else w }))
        assertNull(trend(over, weeks().mapIndexed { k, w -> if (k == 2) w.copy(deload = true) else w }))
        assertNull(trend(done(24.0, 25.0, 0.0)))
        val sick = AthleteStatusEntity(kind = AthleteStatus.Kind.SICK_HEAD.key, startDate = "2026-11-03", endDate = "2026-11-05")
        assertNull(trend(done(24.0, 25.0, 26.0), statuses = listOf(sick)))
        // Déjà adaptée la semaine du 9/11 : ces semaines ont servi.
        assertNull(trend(over, frame = frame().copy(adaptedOn = "2026-11-11")))
    }

    @Test
    fun `hausse - montee de 10 pour cent, pic borne, allegee et affutage recales`() {
        val done = done(36.0, 38.0, 41.0)
        val t = trend(done)!!
        val after = FrameAdapt.recompute(frame(), weeks(), done, t, emptyList(), today)
        // Semaine en cours 36 km. Allégée 27, déjà à 75 % de 36. Puis +10 % sur (38 + 41 + 36) / 3, et sur (41 + 36 + 42,2) / 3. Affûtage : 80 et 55 % du nouveau pic (43,7).
        assertEquals(listOf("2026-11-30" to 42.0, "2026-12-07" to 43.5, "2026-12-14" to 35.0, "2026-12-21" to 24.0), after.map { it.weekStart to it.targetKm })
        assertTrue(after.all { new -> weeks().single { it.weekStart == new.weekStart }.let { it.longRunMaxMin == new.longRunMaxMin && it.keys == new.keys && it.phase == new.phase } })
        // Écart énorme : le pic ne dépasse pas +20 %.
        val huge = done(70.0, 75.0, 80.0)
        assertEquals(48.0, FrameAdapt.recompute(frame(), weeks(), huge, trend(huge)!!, emptyList(), today).maxOf { it.targetKm }, 0.0)
    }

    @Test
    fun `baisse - repart du realise sans jamais monter une semaine`() {
        val done = done(24.0, 25.0, 26.0)
        val after = FrameAdapt.recompute(frame(), weeks(), done, trend(done)!!, emptyList(), today)
        assertTrue(after.isNotEmpty())
        after.forEach { new -> assertTrue(new.targetKm < weeks().single { it.weekStart == new.weekStart }.targetKm) }
        // +10 % au plus sur 24, 25, 26 et la semaine en cours ramenée à 27,5.
        assertEquals(29.0, after.single { it.weekStart == "2026-11-30" }.targetKm, 0.0)
    }

    @Test
    fun `semaine deja envoyee gardee, ajustement de volume remplace, seuil garde`() {
        val done = done(36.0, 38.0, 41.0)
        val weeks = weeks().mapIndexed { k, w ->
            when (k) {
                5 -> w.copy(briefSentAt = 1L)
                6 -> w.copy(adjustedKm = 41.0, adjustedThresholdSec = 250, adjustmentReason = "forme")
                else -> w
            }
        }
        val after = FrameAdapt.recompute(frame(), weeks, done, trend(done, weeks)!!, emptyList(), today)
        assertTrue(after.none { it.weekStart == "2026-11-30" })
        val adjusted = after.single { it.weekStart == "2026-12-07" }
        assertEquals(listOf(null, 250, "forme"), listOf(adjusted.adjustedKm, adjusted.adjustedThresholdSec, adjusted.adjustmentReason))
    }

    @Test
    fun `constat - une semaine sans course coupe la serie`() {
        assertNull(trend(done(38.0, 41.0, 0.0)))
        assertNull(trend(done(38.0, 0.0, 41.0)))
    }

    @Test
    fun `semaine de voyage dans l'historique - la reprise repart de ce qui etait tenu`() {
        // 24, 25, 26 km puis une semaine de voyage à 5 km : elle ne tire pas la suite vers le bas.
        val shifted = weeks().toMutableList().also { it[3] = it[3].copy(phase = "BASE") }
        val later = today.plusWeeks(1)
        val done = done(24.0, 25.0, 26.0, 5.0)
        val travel = listOf(AthleteStatusEntity(kind = AthleteStatus.Kind.TRAVEL.key, startDate = "2026-11-16", endDate = "2026-11-22"))
        val t = FrameAdapt.trend(frame(), shifted, done, travel, later)!!
        assertEquals(27.5, FrameAdapt.recompute(frame(), shifted, done, t, travel, later).first().targetKm, 0.0)
    }

    @Test
    fun `volume deja ajuste - une hausse ne le baisse pas, une baisse ne le monte pas`() {
        fun adapted(km: Double, done: Map<LocalDate, Double>): Double {
            val weeks = weeks().mapIndexed { k, w -> if (k == 5) w.copy(adjustedKm = km, adjustmentReason = "x") else w }
            val after = FrameAdapt.recompute(frame(), weeks, done, trend(done, weeks)!!, emptyList(), today)
            return (after.firstOrNull { it.weekStart == "2026-11-30" } ?: weeks[5]).effectiveKm
        }
        assertEquals(43.5, adapted(43.5, done(36.0, 38.0, 41.0)), 0.0)
        assertEquals(27.0, adapted(27.0, done(24.0, 25.0, 26.0)), 0.0)
    }

    @Test
    fun `affutage - part du pic du modele, meme apres une premiere baisse`() {
        val done = done(24.0, 25.0, 26.0)
        // Pic déjà abaissé à 32 km, affûtage à l'échelle ; les semaines passées gardent leurs anciennes cibles.
        val lowered = weeks().map { w -> if (w.weekStart >= "2026-11-30") w.copy(targetKm = w.targetKm * 0.8) else w }
        val after = FrameAdapt.recompute(frame().copy(peakKm = 32.0), lowered, done, trend(done, lowered)!!, emptyList(), today)
        val peak = after.filter { it.phase == "SPECIFIC" }.maxOf { it.targetKm }
        assertEquals(peak * 0.8, after.single { it.weekStart == "2026-12-14" }.targetKm, 0.5)
    }

    /** Même scénario autour de la vraie date du jour (l'outil lit l'horloge). */
    private suspend fun store(vararg km: Double): LocalDate {
        val now = LocalDate.now()
        val start = PlanRules.monday(now).minusWeeks(3)
        db.frames().insert(frame(start))
        db.frames().insertWeeks(weeks(start))
        db.metrics().upsertActivities(
            km.mapIndexed { k, v ->
                val date = start.plusWeeks(k.toLong()).toString()
                ActivityLogEntity(labelId = date, date = date, sport = "Run", title = "Footing", durationSeconds = (v * 330).toInt(), distanceKm = v)
            },
        )
        return now
    }

    @Test
    fun `outil - carte avant apres, rien d'ecrit avant validation, une seule fois`() = runBlocking {
        val now = store(36.0, 38.0, 41.0)
        val tools = LocalTools(db) { "snap" }
        val none = JsonObject(emptyMap())
        val original = db.frames().weeks(1)
        val card = tools.preview(LocalTools.ADAPT_FRAME, none) as LocalTools.Preview.Card
        assertTrue(card.title, card.title.startsWith("Charpente adaptée à ton volume : 3 semaines de suite au-dessus"))
        assertEquals(card.before.lines().size, card.after.lines().size)
        assertEquals(original, db.frames().weeks(1))

        val result = tools.execute(LocalTools.ADAPT_FRAME, none)
        assertTrue(result, tools.applied(LocalTools.ADAPT_FRAME, result))
        val frame = db.frames().active()!!
        assertEquals(now.toString(), frame.adaptedOn)
        assertEquals(db.frames().weeks(1).maxOf { it.targetKm }, frame.peakKm, 0.0)
        assertTrue(frame.notes, frame.notes.startsWith("Volume adapté le ") && frame.notes.endsWith("\nPréparation courte."))
        assertEquals(original.take(3), db.frames().weeks(1).take(3))
        val again = tools.preview(LocalTools.ADAPT_FRAME, none) as LocalTools.Preview.None
        assertTrue(again.text, again.text.startsWith("Aucun écart répété"))
    }

    @Test
    fun `outil - pas de hausse pendant un statut en cours, ni sans charpente`() = runBlocking {
        val tools = LocalTools(db) { "snap" }
        val none = JsonObject(emptyMap())
        assertTrue((tools.preview(LocalTools.ADAPT_FRAME, none) as LocalTools.Preview.None).text.startsWith("Erreur : aucune charpente active"))
        val now = store(36.0, 38.0, 41.0)
        db.status().insert(AthleteStatusEntity(kind = AthleteStatus.Kind.SICK_HEAD.key, startDate = now.toString()))
        assertTrue((tools.preview(LocalTools.ADAPT_FRAME, none) as LocalTools.Preview.None).text.startsWith("Statut en cours"))
        assertTrue(tools.execute(LocalTools.ADAPT_FRAME, none).startsWith("Statut en cours"))
        assertEquals(weeks(PlanRules.monday(now).minusWeeks(3)), db.frames().weeks(1))
    }
}
