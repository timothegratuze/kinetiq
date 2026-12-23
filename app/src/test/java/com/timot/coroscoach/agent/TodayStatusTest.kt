package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TodayStatusTest {
    private val today = LocalDate.of(2026, 10, 15)
    private fun day(d: Long) = today.minusDays(d).toString()

    private val metrics = (0L..7L).map { d ->
        DailyMetricEntity(
            day(d), hrv = 98, hrvLow = 73, hrvHigh = 99, restingHr = if (d == 0L) 48 else 49,
            sleepMinutes = 520, sleepScore = 91, loadRatio = 1.01, loadComment = "Optimized",
        )
    }
    private val check = DailyCheckEntity(
        date = today.toString(),
        summary = "Récup 100 % · VFC 98 ms (73-99) · Sommeil 8h40 (91) · FC repos 48",
        alerts = "",
        todayWorkouts = "EF 30'",
        status = DailyCheckStatus.LOCAL,
    )

    @Test
    fun `anneaux et contributeurs d'une bonne journee`() {
        val t = TodayStatus.build(check, WellnessEntity(date = today.toString(), feeling = Feeling.GOOD), metrics, LoadMonitor.compute(metrics, emptyList(), emptyList(), today), today)
        assertEquals(listOf("100", "91", "1,01"), t.rings.map { it.display })
        assertEquals(listOf(1f, 0.91f), t.rings.take(2).map { it.fraction })
        assertEquals(listOf("élevée", "8 h 40", "optimale"), t.rings.map { it.caption })
        assertEquals("Récup : 100, élevée", t.rings[0].spoken)
        assertEquals("Prêt pour ta séance", t.headline)
        assertEquals(listOf("EF 30'"), t.workouts)
        assertEquals(
            listOf(
                "VFC (nuit)" to TodayStatus.Status.OPTIMAL,
                "FC repos" to TodayStatus.Status.OPTIMAL,
                "Sommeil" to TodayStatus.Status.OPTIMAL,
                "Charge" to TodayStatus.Status.OPTIMAL,
                "Ressenti" to TodayStatus.Status.OPTIMAL,
            ),
            t.contributors.map { it.label to it.status },
        )
    }

    @Test
    fun `recup relue apres la seance`() {
        val load = LoadMonitor.compute(metrics, emptyList(), emptyList(), today)
        val after = TodayStatus.build(check, null, metrics, load, today, latestRecovery = 58)
        assertEquals("58", after.rings[0].display)
        assertEquals("moyenne", after.rings[0].caption)
        // Rien de relu aujourd'hui : la valeur du check-in du matin.
        assertEquals("100", TodayStatus.build(check, null, metrics, load, today).rings[0].display)
    }

    @Test
    fun `ressenti deduit du detail du journal sans choix global`() {
        val load = LoadMonitor.compute(metrics, emptyList(), emptyList(), today)
        fun ressenti(w: WellnessEntity) = TodayStatus.build(check, w, metrics, load, today).contributors.last()
        val details = WellnessEntity(date = today.toString(), fatigue = 2, soreness = 2)
        assertEquals("en forme" to TodayStatus.Status.OPTIMAL, ressenti(details).let { it.value to it.status })
        assertEquals("moyen", ressenti(details.copy(stress = 3)).value)
        assertEquals("Feu vert, reste à l'écoute", TodayStatus.build(check, details.copy(stress = 3), metrics, load, today).headline)
        assertEquals("fatigué", ressenti(details.copy(fatigue = 4)).value)
        assertEquals("à renseigner", ressenti(WellnessEntity(date = today.toString())).value)
    }

    @Test
    fun `phrase d'etat selon la situation`() {
        val load = LoadMonitor.compute(metrics, emptyList(), emptyList(), today)
        assertEquals("Check-in à venir", TodayStatus.build(null, null, metrics, load, today).headline)
        assertEquals("Comment te sens-tu ?", TodayStatus.build(check.copy(status = DailyCheckStatus.AWAITING), null, metrics, load, today).headline)
        assertEquals("Jour de repos", TodayStatus.build(check.copy(todayWorkouts = ""), null, metrics, load, today).headline)
        assertEquals("Récupération à surveiller", TodayStatus.build(check.copy(alerts = "Sommeil court (5h40)"), null, metrics, load, today).headline)
        val bad = TodayStatus.build(check, WellnessEntity(date = today.toString(), feeling = Feeling.BAD), metrics, load, today)
        assertEquals("Fatigue ou douleur signalée", bad.headline)
        assertEquals("fatigué" to TodayStatus.Status.ATTENTION, bad.contributors.last().let { it.value to it.status })
        // Nuit absente : pas d'anneau de sommeil.
        val noNight = TodayStatus.build(check, null, metrics.drop(1), load, today)
        assertNull(noNight.rings[1].fraction)
        assertEquals("—", noNight.rings[1].display)
        assertTrue(noNight.rings[1].spoken, noNight.rings[1].spoken.startsWith("Sommeil : pas de donnée"))
        assertEquals(TodayStatus.Status.UNKNOWN, noNight.contributors.first().status)
    }

    @Test
    fun `statuts des contributeurs`() {
        val tired = metrics.map { if (it.date == today.toString()) it.copy(hrv = 60, restingHr = 56, sleepMinutes = 370, sleepScore = 55) else it }
        val t = TodayStatus.build(check, null, tired, LoadMonitor.compute(tired, emptyList(), emptyList(), today), today)
        assertEquals(
            listOf(TodayStatus.Status.ATTENTION, TodayStatus.Status.ATTENTION, TodayStatus.Status.ATTENTION),
            t.contributors.take(3).map { it.status },
        )
        assertEquals("plage 73–99", t.contributors[0].note)
        assertEquals("moyenne 49", t.contributors[1].note)
    }
}
