package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

/** Tâche du soir lancée en retard (mode avion la nuit, Doze) : elle couvre la veille, jamais le jour qui commence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EveningDayTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val evening = LocalDate.of(2026, 10, 22)

    private fun at(day: LocalDate, hour: Int, minute: Int = 0) = day.atTime(hour, minute)

    @Test
    fun `jour couvert selon l'heure du passage`() {
        assertEquals(EveningFlow.Day(evening, finished = true), EveningFlow.day(at(evening, 22), 22))
        assertEquals(EveningFlow.Day(evening, finished = true), EveningFlow.day(at(evening.plusDays(1), 0, 30), 22))
        assertEquals(EveningFlow.Day(evening, finished = true), EveningFlow.day(at(evening.plusDays(1), 7), 22))
        // Lancement manuel l'après-midi : le jour même, pas terminé (aucune séance « non faite »).
        assertEquals(EveningFlow.Day(evening, finished = false), EveningFlow.day(at(evening, 14), 22))
        // Déclenchement un peu avant l'heure réglée : c'est bien le passage du soir.
        assertEquals(EveningFlow.Day(evening, finished = true), EveningFlow.day(at(evening, 21, 45), 22))
        // « Demain » de la notification : le lendemain du jour couvert, quelle que soit l'heure.
        listOf(at(evening, 22), at(evening.plusDays(1), 0, 30), at(evening.plusDays(1), 7)).forEach { now: LocalDateTime ->
            assertEquals(evening.plusDays(1), EveningFlow.day(now, 22).date.plusDays(1))
        }
    }

    @Test
    fun `passage a 0 h 30, seance cle de la veille signalee, pas celle du jour qui commence`() = runBlocking {
        app.container.syncMemo.mark(SyncMemo.Kind.ACTIVITIES)
        val schedule = """
            2026-10-22
            6x1000 @ 3:45
            Estimated Time: 55:00

            2026-10-23
            5x2000 @ 4:00
            Estimated Time: 1:05:00
        """.trimIndent()
        val day = EveningFlow.day(at(evening.plusDays(1), 0, 30), 22)
        assertEquals(listOf("missed:2026-10-22:6x1000 @ 3:45"), MissedFlow.check(app.container, schedule, day.date).map { it.key })
    }
}
