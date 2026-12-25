package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class HrMaxTest {
    private val today = LocalDate.of(2026, 11, 12)

    /** Séance telle que la synchro la garde ([LapAnalysis.store]), d'après la réponse COROS : tours (FC moyenne, FC max). */
    private fun detail(date: String, vararg laps: Pair<Int, Int>): ActivityDetailEntity {
        val answer = laps.joinToString(",", prefix = """{"lapGroups":[{"type":10,"laps":[""", postfix = "]}]}") { (avg, max) ->
            """{"distance":100000,"time":240,"avgPace":240,"avgHr":$avg,"maxHr":$max}"""
        }
        return ActivityDetailEntity("run-$date", date, laps = LapAnalysis.store(LapAnalysis.split(answer).first))
    }

    private val details = listOf(
        detail("2026-10-18", 176 to 186, 189 to 198),
        // Confirmation par une autre séance, à 3 bpm près.
        detail("2026-07-19", 181 to 196),
        // Pic du capteur : FC moyenne basse pour ce maximum, écarté.
        detail("2026-11-03", 140 to 205),
        // Trop ancienne.
        detail("2026-06-01", 190 to 201),
    )

    @Test
    fun `fc max observee, pics du capteur ecartes`() {
        assertEquals(HrMax.Observed(198, LocalDate.of(2026, 10, 18)), HrMax.observed(details, today))
        assertNull(HrMax.observed(listOf(detail("2026-11-03", 140 to 205)), today))
        // Accrochage sur la cadence (FC moyenne haute) dans une seule séance : non confirmé, la valeur confirmée suivante est prise.
        val lock = details + detail("2026-11-05", 178 to 204)
        assertEquals(198, HrMax.observed(lock, today)!!.bpm)
        assertNull(HrMax.observed(listOf(detail("2026-10-18", 189 to 198)), today))
    }

    @Test
    fun `proposition seulement au-dessus du profil et de la valeur ecartee`() {
        val p = HrMax.detect(details, "Seuil COROS : 4:25/km\nFC max 197", 0, today)!!
        assertEquals(197, p.configured)
        assertEquals("FC max de 198 bpm relevée le 18/10/2026, au-dessus de celle du profil (197 bpm).", p.text)
        assertEquals("Seuil COROS : 4:25/km\nFC max 198", HrMax.apply("Seuil COROS : 4:25/km\nFC max 197", p))
        assertNull(HrMax.detect(details, "FC max : 198 bpm", 0, today))
        assertNull(HrMax.detect(details, "FC max 197", 198, today))
        // Profil sans FC max : ligne ajoutée.
        val none = HrMax.detect(details, "", 0, today)!!
        assertNull(none.configured)
        assertEquals("FC max : 198 bpm (relevée le 18/10/2026)", HrMax.apply("", none))
        assertEquals(190, HrMax.configured("fréquence cardiaque maximale : 190"))
        assertEquals(185, HrMax.configured("HRmax=185"))
        assertEquals(192, HrMax.configured("FC max (course) 192"))
    }
}
