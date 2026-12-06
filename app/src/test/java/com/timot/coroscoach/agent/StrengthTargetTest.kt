package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrengthTargetTest {
    private fun week(phase: RaceModels.Phase, deload: Boolean = false) =
        FrameWeekEntity(frameId = 1, weekStart = "2026-11-30", phase = phase.name, targetKm = 40.0, longRunMaxMin = 90, keys = "THRESHOLD", why = "", deload = deload)

    @Test
    fun `defaut selon la priorite, reglage de l'athlete prioritaire`() {
        assertEquals(StrengthTarget.RUN_DEFAULT, StrengthTarget.base(StrengthTarget.preference("RUN", 0)))
        assertEquals(StrengthTarget.STRENGTH_DEFAULT, StrengthTarget.base(StrengthTarget.preference("STRENGTH", 0)))
        assertEquals(4, StrengthTarget.base(StrengthTarget.preference("RUN", 4)))
        // Valeur stockée inconnue : priorité course par défaut.
        assertEquals(StrengthTarget.Priority.RUN, StrengthTarget.preference("??", 0).priority)
    }

    @Test
    fun `affutage et recuperation en entretien, semaine allegee plafonnee`() {
        val strong = StrengthTarget.preference("STRENGTH", 4)
        assertEquals(4, StrengthTarget.forWeek(strong, week(RaceModels.Phase.SPECIFIC)))
        assertEquals(StrengthTarget.MAINTENANCE, StrengthTarget.forWeek(strong, week(RaceModels.Phase.TAPER)))
        assertEquals(StrengthTarget.MAINTENANCE, StrengthTarget.forWeek(strong, week(RaceModels.Phase.RECOVERY)))
        assertEquals(StrengthTarget.DELOAD_MAX, StrengthTarget.forWeek(strong, week(RaceModels.Phase.BASE, deload = true)))
        assertEquals(4, StrengthTarget.forWeek(strong, null))
    }

    @Test
    fun `ligne du brief et du contexte`() {
        val line = StrengthTarget.line(StrengthTarget.preference("RUN", 0), week(RaceModels.Phase.TAPER), doneLastWeek = 2)
        assertEquals(
            "Muscu visée : 1 séance cette semaine (priorité course, défaut de l'app ; affûtage : entretien, intensité gardée, volume réduit) ; faites la semaine dernière : 2.",
            line,
        )
        val chosen = StrengthTarget.line(StrengthTarget.preference("STRENGTH", 3), null)
        assertTrue(chosen, chosen.startsWith("Muscu visée : 3 séances cette semaine (priorité force, réglage de l'athlète)"))
    }
}
