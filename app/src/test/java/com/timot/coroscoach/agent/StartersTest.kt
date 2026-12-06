package com.timot.coroscoach.agent

import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.AthleteProfileEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartersTest {
    @Test
    fun `plan a trous, prerempli depuis le profil`() {
        val profile = AthleteProfileEntity(targetRace = "Marathon de Barcelone", targetDate = "2027-03-07", level = "3h28 en 2025")
        val values = Starters.prefill(Starters.PLAN, profile).toMutableMap()
        assertEquals("Marathon de Barcelone", values["goal"])
        assertEquals(listOf("availability"), Starters.missing(Starters.PLAN, values).map { it.key })

        val holed = Starters.assemble(Starters.PLAN, values)
        assertTrue(holed.contains("Séances par semaine et jours disponibles : [Séances par semaine et jours disponibles]"))
        assertTrue(Starters.hasHoles(holed, Starters.PLAN))
        assertFalse(holed.contains("Volume actuel")) // facultatif vide : ligne retirée

        values["availability"] = "5 séances, sortie longue le dimanche"
        val full = Starters.assemble(Starters.PLAN, values)
        assertFalse(Starters.hasHoles(full, Starters.PLAN))
        assertTrue(full.startsWith("Construis-moi un plan d'entraînement complet.\nObjectif : Marathon de Barcelone"))
    }

    @Test
    fun `analyse et bilan sans champ obligatoire`() {
        assertEquals("Fais le point sur ma nuit, ma forme et la séance prévue aujourd'hui.", Starters.assemble(Starters.CHECKIN, emptyMap()))
        assertTrue(Starters.missing(Starters.WEEKLY, emptyMap()).isEmpty())
        assertTrue(Starters.assemble(Starters.WEEKLY, mapOf("constraints" to "déplacement mardi")).endsWith("Contraintes de la semaine prochaine : déplacement mardi"))
    }

    @Test
    fun `bandeau par mode avec les modeles des reglages`() {
        val s = Settings(llmPlanModel = "gemini-4-argon")
        assertEquals("Plan sur mesure", Starters.info(AgentMode.PLAN)!!.summary)
        assertTrue(Starters.info(AgentMode.PLAN)!!.details(s).contains("gemini-4-argon"))
        assertEquals("Briefing de course", Starters.info(AgentMode.RACE)!!.summary)
        assertEquals(null, Starters.info(AgentMode.CHAT))
        assertEquals("Bilan de fin de bloc", Starters.info(AgentMode.MONTHLY, BlockReview.TITLE_PREFIX + "Cursa")!!.summary)
        assertEquals("Bilan de cycle", Starters.info(AgentMode.MONTHLY, "Bilan : octobre 2026")!!.summary)
    }

    @Test
    fun `horaires du detail repris des reglages`() {
        val s = Settings(checkInHour = 6, checkInMinute = 45, weeklyDay = 6, weeklyHour = 18)
        assertTrue(Starters.CHECKIN.details(s).contains("check-in automatique de 6 h 45"))
        assertTrue(Starters.WEEKLY.details(s).contains("le samedi à 18 h"))
        assertTrue(Starters.CHECKIN.details(Settings(checkInEnabled = false)).contains("désactivé"))
    }
}
