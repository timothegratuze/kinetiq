package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RaceLabelsTest {
    private val today = LocalDate.of(2026, 10, 23)

    @Test
    fun `nom court sans precisions ni majuscules partout`() {
        assertEquals("Cursa Saint André 10 km", RaceLabels.shortName("CURSA SAINT ANDRÉ 10 km — course A : 43:00-43:30"))
        assertEquals("Cros de Vaise 10 km", RaceLabels.shortName("CROS DE VAISE 10 km — course B : pacing imposé"))
        assertEquals("Cursa i Caminada Louis Pradel", RaceLabels.shortName("Cursa i Caminada Louis Pradel — accompagnement lent"))
        assertEquals("Semi Nantes 2026", RaceLabels.shortName("Semi Nantes 2026"))
        assertEquals("Trail des Calanques — édition nocturne", RaceLabels.shortName("Trail des Calanques — édition nocturne"))
    }

    @Test
    fun `date lisible et relative`() {
        assertEquals("sam. 24 oct. · demain", RaceLabels.whenText("2026-10-24", today))
        assertEquals("dim. 15 nov. · J-23", RaceLabels.whenText("2026-11-15", today))
        assertEquals("ven. 23 oct. · aujourd'hui", RaceLabels.whenText("2026-10-23", today))
        assertEquals("dim. 18 oct. · il y a 5 j", RaceLabels.whenText("2026-10-18", today))
        assertEquals("dim. 3 nov. 2024", RaceLabels.whenText("2024-11-03", today))
        assertEquals("bientôt", RaceLabels.whenText("bientôt", today))
    }

    @Test
    fun `objectif et priorite lus dans le nom`() {
        assertEquals("43:00-43:30", RaceLabels.goalFromName("CURSA SAINT ANDRÉ 10 km — course A : 43:00-43:30", 10.0))
        assertEquals("1h35", RaceLabels.goalFromName("Semi de Lyon 1h35", 21.0975))
        // Allure de course, pas un temps visé.
        assertNull(RaceLabels.goalFromName("CROS DE VAISE 10 km — pacing ~4:20-4:25/km", 10.0))
        assertNull(RaceLabels.goalFromName("Cursa — course A : 43:00", null))
        assertEquals(RacePriority.A, RaceDetector.priority("CURSA SAINT ANDRÉ 10 km — course A : 43:00-43:30"))
        assertNull(RaceDetector.priority("Semi Nantes 2026"))
    }

    @Test
    fun `course objectif, la meme pour l'ecran et le coach`() {
        val stale = AthleteProfileEntity(targetRace = "Cros de Vaise 10 km", targetDate = "2026-10-18")
        val races = listOf(
            RaceEntity(id = 1, name = "Cursa i Caminada — accompagnement lent", date = "2026-10-24", priority = RacePriority.C),
            RaceEntity(id = 2, name = "CURSA SAINT ANDRÉ 10 km — course A : 43:00-43:30", date = "2026-11-15", priority = RacePriority.A, goal = "43:00-43:30"),
        )
        assertEquals(2L, RaceLabels.nextTarget(races, today)!!.id)
        val effective = RaceLabels.effectiveProfile(stale, races, today)!!
        assertEquals("Cursa Saint André 10 km (objectif 43:00-43:30)" to "2026-11-15", effective.targetRace to effective.targetDate)
        // Lanceur « Créer un plan » : prérempli avec la course A, pas avec la course périmée du profil.
        val plan = Starters.prefill(Starters.PLAN, effective)
        assertEquals("Cursa Saint André 10 km (objectif 43:00-43:30)" to "2026-11-15", plan["goal"] to plan["date"])
        // Course A et objectif à venir différent dans le profil : la course A, à l'écran comme pour le coach.
        val fresh = stale.copy(targetRace = "Marathon de Valence", targetDate = "2026-12-06")
        assertEquals(2L, RaceLabels.target(fresh, races, today)!!.race!!.id)
        assertEquals("2026-11-15", RaceLabels.effectiveProfile(fresh, races, today)!!.targetDate)
        // Sans course A : celle du profil si elle est à venir (ou sans date), rien si elle est passée.
        val noA = races.take(1)
        assertEquals(RaceLabels.Target("Marathon de Valence", "2026-12-06", "", null), RaceLabels.target(fresh, noA, today))
        assertEquals(fresh, RaceLabels.effectiveProfile(fresh, noA, today))
        assertEquals("Marathon de Valence", RaceLabels.target(fresh.copy(targetDate = ""), noA, today)!!.name)
        assertNull(RaceLabels.target(stale, noA, today))
        assertEquals("" to "", RaceLabels.effectiveProfile(stale, noA, today)!!.let { it.targetRace to it.targetDate })
    }

    @Test
    fun `libelles des discussions`() {
        assertEquals("Consulté : tours de la séance, météo", ChatLabels.tools(listOf("queryActivityLapData", LocalTools.WEATHER, "queryCustomActivityLapData")))
        assertEquals("Consulté : proposition de séance, outilInconnu", ChatLabels.tools(listOf("updateScheduledWorkout", "outilInconnu")))
        assertEquals("Débrief 15/12 · 4 x 1000 m @ 4:22-4:28", ChatLabels.debriefTitle("4 x 1000 m @ 4:22-4:28", "2026-12-15"))
        assertTrue(ChatLabels.debriefTitle("SL 18 km dont 3 x 2 km @ 4:30-4:35 — pic de charge majeur", "2026-12-15").endsWith("…"))
        assertEquals("Briefing 18/10 · Cros de Vaise 10 km", ChatLabels.briefTitle(RaceEntity(name = "CROS DE VAISE 10 km — course B : pacing imposé", date = "2026-10-18")))
        assertEquals(3, ChatLabels.suggestions(ConversationKind.DEBRIEF).size)
        assertEquals(emptyList<String>(), ChatLabels.suggestions(ConversationKind.CHAT))
    }

    @Test
    fun `charge prevue de la semaine et ecart a la precedente`() {
        fun row(date: String, load: Int) = PlanRow("Séance", date, "Distance: 7.43 km · Estimated Time: 45:16 · Load: $load TL", isoDate = date)
        val weeks = PlanView.weeks(listOf(row("2026-10-19", 100), row("2026-10-21", 60), row("2026-10-26", 200), row("2026-10-28", 16)))
        assertEquals(listOf(160, 216), weeks.map { it.load })
        assertEquals("+35 %", PlanView.loadChange(weeks[1], weeks[0]))
        assertNull(PlanView.loadChange(weeks[0], null))
    }

    @Test
    fun `graduations selon leur pas`() {
        val fmt = com.timot.coroscoach.ui.charts.stepTick(listOf(1.1f, 1.15f, 1.2f, 1.25f, 1.3f))
        assertEquals(listOf("1,10", "1,15", "1,20"), listOf(1.1f, 1.15f, 1.2f).map(fmt))
        assertEquals("40", com.timot.coroscoach.ui.charts.stepTick(listOf(20f, 40f, 60f))(40f))
    }

    @Test
    fun `apercu de discussion et recuperation la plus recente`() {
        assertEquals("4 x 1000 m très propres. Prévu vs Réalisé : cible tenue.", com.timot.coroscoach.ui.preview("4 x 1000 m très propres.\n\n**Prévu vs Réalisé** : cible tenue."))
        val long = "mot ".repeat(60)
        assertTrue(com.timot.coroscoach.ui.preview(long).let { it.length <= 141 && it.endsWith("…") })
        val at = java.time.ZonedDateTime.of(2026, 10, 23, 14, 20, 0, 0, java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val latest = com.timot.coroscoach.data.TodayReadings.Recovery(96, at)
        assertEquals("Récup 96 % à 14:20 · VFC 94 ms", com.timot.coroscoach.ui.withLatestRecovery("Récup 94 % · VFC 94 ms", latest))
        assertEquals("Récup 94 % · VFC 94 ms", com.timot.coroscoach.ui.withLatestRecovery("Récup 94 % · VFC 94 ms", null))
    }
}
