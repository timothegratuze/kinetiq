package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
import com.timot.coroscoach.work.SundayFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class UnderLoadFlowTest {
    private lateinit var db: CoachDatabase

    /** Dimanche 22/11 : le lundi 23/11 est la semaine à relire ; les 3 semaines finies commencent le 26/10, celle du 16/11 est en cours. */
    private val today = LocalDate.of(2026, 11, 22)
    private val start = LocalDate.of(2026, 11, 23)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /**
     * Charpente active : cibles de 36, 38 et 40 km les 3 semaines finies, 42 km la semaine en cours, 44 km la semaine à
     * relire ; [done] km courus en 2 sorties par semaine (mardi et vendredi), à partir du 26/10.
     */
    private suspend fun scenario(done: List<Double>) {
        val id = db.frames().insert(PlanFrameEntity(startDate = start.minusWeeks(4).toString(), runDays = 4, baseKm = 34.0, peakKm = 44.0))
        db.frames().insertWeeks(
            listOf(36.0, 38.0, 40.0, 42.0, 44.0).mapIndexed { k, km ->
                FrameWeekEntity(id, start.minusWeeks(4L - k).toString(), "BASE", targetKm = km, longRunMaxMin = 80, keys = "THRESHOLD,LONG", why = "Base")
            },
        )
        db.metrics().upsertActivities(
            done.flatMapIndexed { k, km ->
                listOf(1L, 4L).map { offset ->
                    val date = start.minusWeeks(4L - k).plusDays(offset).toString()
                    ActivityLogEntity(labelId = date, date = date, sport = "Run", title = "Footing", durationSeconds = (km / 2 * 330).toInt(), distanceKm = km / 2)
                }
            },
        )
    }

    @Test
    fun `trois semaines sous 85 pour cent - alerte dans le brief et la notification, rien sous un statut`() = runBlocking {
        scenario(listOf(28.0, 29.0, 27.0, 20.0))
        val signal = WeekBrief.underLoad(db, start, today)!!
        assertEquals(84.0, signal.doneKm, 0.01)
        assertEquals(114.0, signal.targetKm, 0.01)
        val brief = WeekBrief.build(db, start, today, planned = null)!!
        assertTrue(brief, brief.contains("Alerte volume (calculée par l'app) : Volume sous la cible depuis 3 semaines : 84 km faits pour 114 km visés (74 %)."))
        assertEquals(signal.notice(), SundayFlow.alert(db, start, today))

        // Un voyage déclaré recouvre l'une des semaines : la baisse est voulue, plus d'alerte.
        db.status().insert(AthleteStatusEntity(kind = AthleteStatus.Kind.TRAVEL.key, startDate = "2026-11-10", endDate = "2026-11-12"))
        assertNull(WeekBrief.underLoad(db, start, today))
        assertNull(SundayFlow.alert(db, start, today))
        assertFalse(WeekBrief.build(db, start, today, planned = null)!!.contains("Alerte volume"))
    }

    @Test
    fun `une semaine atteinte - pas d'alerte`() = runBlocking {
        scenario(listOf(28.0, 36.0, 27.0, 20.0))
        assertNull(WeekBrief.underLoad(db, start, today))
        assertFalse(WeekBrief.build(db, start, today, planned = null)!!.contains("Alerte volume"))
    }

    @Test
    fun `semaine notee vacances par l'athlete - pas d'alerte`() = runBlocking {
        scenario(listOf(28.0, 29.0, 27.0, 20.0))
        val week = db.frames().weeks(db.frames().active()!!.id).single { it.weekStart == start.minusWeeks(2).toString() }
        db.frames().updateWeek(week.copy(weekKind = WeekKind.HOLIDAY))
        assertNull(WeekBrief.underLoad(db, start, today))
        assertFalse(WeekBrief.build(db, start, today, planned = null)!!.contains("Alerte volume"))
    }

    @Test
    fun `carte d'adaptation du bilan en attente - rappelee avant l'envoi, plus apres validation`() = runBlocking {
        scenario(listOf(36.0, 38.0, 40.0, 42.0))
        val week = db.frames().weeks(db.frames().active()!!.id).single { it.weekStart == start.toString() }
        db.frames().updateWeek(week.copy(reviewConversationId = 7))
        assertNull(SundayFlow.alert(db, start, today))
        val card = com.timot.coroscoach.data.db.PendingActionEntity(conversationId = 7, toolCallId = "c", toolName = LocalTools.ADAPT_FRAME, argumentsJson = "{}", title = "t")
        val id = db.actions().insert(card)
        assertTrue(SundayFlow.alert(db, start, today)!!.startsWith("Charpente à adapter à ton volume : valide la carte"))
        db.actions().claim(id)
        assertNull(SundayFlow.alert(db, start, today))
    }

    @Test
    fun `sans charpente active - pas d'alerte`() = runBlocking {
        assertNull(WeekBrief.underLoad(db, start, today))
        assertNull(SundayFlow.alert(db, start, today))
    }
}
