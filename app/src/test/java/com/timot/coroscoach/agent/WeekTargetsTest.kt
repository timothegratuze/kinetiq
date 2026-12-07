package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Ajustements d'Argon, correcteur face à la charpente et aux allures, brief de la semaine. */
class WeekTargetsTest {
    private val week = FrameWeekEntity(1, "2026-11-02", "SPECIFIC", targetKm = 40.0, longRunMaxMin = 90, keys = "VO2,THRESHOLD,LONG", why = "Spécifique : VO2max et seuil.")

    @Test
    fun `ajustement borne face aux chiffres d'origine, jamais en cliquet`() {
        fun req(km: Double? = null, long: Int? = null, pace: Int? = null, reason: String = "2 séances manquées") = AdjustTargets.Request(km, long, pace, reason)
        assertEquals(emptyList<String>(), AdjustTargets.check(week, 250, req(km = 34.0, long = 99, pace = 257)))
        assertEquals(
            listOf(
                "volume 33,0 km hors bornes (34,0 à 46,0 km, ±15 % de la charpente)",
                "sortie longue de 100 min au-delà de 99 min (+10 % du plafond de la charpente)",
                "seuil 4:18/km à plus de 3 % du seuil calibré (4:10/km)",
            ),
            AdjustTargets.check(week, 250, req(km = 33.0, long = 100, pace = 258)),
        )
        assertEquals(listOf("raison requise (ce qui, dans la semaine d'avant, justifie l'ajustement)"), AdjustTargets.check(week, 250, req(km = 36.0, reason = " ")))
        val adjusted = AdjustTargets.apply(week, req(km = 34.0))
        assertEquals(listOf(34.0, 40.0), listOf(adjusted.effectiveKm, adjusted.targetKm))
        // Bornes toujours face à la charpente d'origine : 34 puis 29 refusé.
        assertTrue(AdjustTargets.check(adjusted, 250, req(km = 29.0)).isNotEmpty())
        assertEquals(
            "Spécifique · 34 km (charpente 40 km) · sortie longue ≤ 1 h 30 · VMA, seuil, sortie longue · ajusté par Argon : 2 séances manquées",
            FrameText.line(adjusted),
        )
    }

    @Test
    fun `type de semaine - chargee a -30 pourcent et une seance cle, vacances en footings`() {
        val busy = week.copy(weekKind = com.timot.coroscoach.data.db.WeekKind.BUSY)
        assertEquals("Spécifique · 28 km · sortie longue ≤ 1 h 30 · VMA, sortie longue", FrameText.line(busy))
        assertEquals(listOf("volume 34,0 km hors bornes (23,8 à 32,2 km, ±15 % de la charpente)"), AdjustTargets.check(busy, null, AdjustTargets.Request(34.0, null, null, "x")))
        val holiday = week.copy(weekKind = com.timot.coroscoach.data.db.WeekKind.HOLIDAY)
        assertEquals("Spécifique · 40 km · sortie longue ≤ 1 h 30 · sortie longue", FrameText.line(holiday))
        assertEquals(listOf(1, 3, 6), WeekBrief.days("6,1,3,9,1"))
    }

    private val today = LocalDate.of(2026, 10, 28)
    private val paces = PaceCalibration.PaceSet(PaceCalibration.Source.COROS, "seuil COROS", today, 250, 1.06, false, 250)

    /** Une sortie de 18 km la semaine passée : l'athlète n'est pas en reprise (plafond de reprise hors sujet ici). */
    private fun facts(frame: List<FrameWeekEntity>) = PlanRules.Facts(
        today = today,
        done = listOf(PlanRules.Done(today.minusDays(7), run = true, km = 18.0, key = false)),
        planned = emptyList(), races = emptyList(), runPaceSec = 330.0, frame = frame, paces = paces,
    )

    private fun proposed(sections: String) = PlanRules.parse(
        "createScheduledWorkout",
        Json.parseToJsonElement("""{"date":"20261104","course":{"courseName":"Mercredi","courseDescription":"d","sportType":1,"sections":[$sections]}}""").jsonObject,
        330.0,
    )!!

    @Test
    fun `correcteur - plafond de sortie longue et cible de la charpente, ajustement signale`() {
        val long = proposed("""{"sectionType":2,"targetType":2,"targetValue":6000,"intensityType":2,"sectionIntensity":2}""")
        assertTrue(PlanRules.check(long, emptyList(), facts(listOf(week))).any { it.level == PlanRules.Level.HARD && it.text.startsWith("Séance de 100 min au-delà du plafond de sortie longue de la charpente cette semaine (90 min)") })
        val big = proposed("""{"sectionType":2,"targetType":1,"targetValue":15000,"intensityType":2,"sectionIntensity":2}""")
        val low = week.copy(targetKm = 12.0, longRunMaxMin = 120)
        assertTrue(PlanRules.check(big, emptyList(), facts(listOf(low))).any { it.level == PlanRules.Level.HARD && it.text.startsWith("Volume de course de la semaine (15 km) au-delà de la cible de la charpente (12 km, 14 km au plus)") })
        val adjusted = AdjustTargets.apply(week, AdjustTargets.Request(null, 105, null, "SL de la semaine passée bien tenue"))
        val v = PlanRules.check(long, emptyList(), facts(listOf(adjusted)))
        assertTrue(v.none { it.level == PlanRules.Level.HARD })
        assertTrue(v.any { it.level == PlanRules.Level.SOFT && it.text == "Cibles de la semaine ajustées par le coach : SL de la semaine passée bien tenue" })
    }

    @Test
    fun `correcteur - allure inventee bloquee, echauffement trop rapide signale, lignes droites ignorees`() {
        val fast = proposed(
            """{"sectionType":1,"targetType":2,"targetValue":900,"intensityType":2,"intensityValueStart":270,"intensityValueEnd":280},
            {"intervalGroup":true,"repeats":5,"sets":[{"sectionType":2,"targetType":1,"targetValue":1000,"intensityType":2,"intensityValueStart":200,"intensityValueEnd":205},
            {"sectionType":3,"targetType":2,"targetValue":120,"intensityType":2,"sectionIntensity":1}]}""",
        )
        assertEquals(listOf(200, 270), listOf(fast.fastestSec, fast.easyFastestSec))
        val v = PlanRules.check(fast, emptyList(), facts(emptyList()))
        assertTrue(v.any { it.level == PlanRules.Level.HARD && it.text.startsWith("Allure de 3:20/km : plus de 15 % plus rapide que ton seuil (4:10/km)") })
        assertTrue(v.any { it.level == PlanRules.Level.SOFT && it.text == "Échauffement ou récupération à 4:30/km, plus rapide que l'endurance (dès 5:05/km)." })
        val strides = proposed("""{"intervalGroup":true,"repeats":6,"sets":[{"sectionType":2,"targetType":2,"targetValue":20,"intensityType":2,"intensityValueStart":180,"intensityValueEnd":190}]}""")
        assertEquals(null, strides.fastestSec)
    }

    @Test
    fun `brief de la semaine - cibles, 3 semaines d'avant, calendrier`() {
        val frame = PlanFrameEntity(id = 1, raceName = "Cursa", raceDate = "2027-01-17", distance = "TEN_K", startDate = "2026-10-26", runDays = 4, baseKm = 30.0, peakKm = 39.0)
        val weeks = listOf(week.copy(weekStart = "2026-10-26", phase = "BASE", targetKm = 33.0, keys = "THRESHOLD,LONG"), week)
        val past = listOf(
            WeekBrief.Past(LocalDate.of(2026, 10, 12), null, 30.0, 3, 14.0, listOf("Seuil 2 x 15'")),
            WeekBrief.Past(LocalDate.of(2026, 10, 19), null, 24.5, 3, 12.0, emptyList()),
            WeekBrief.Past(LocalDate.of(2026, 10, 26), 33.0, 31.0, 4, 14.0, listOf("Seuil 2 x 20'")),
        )
        val planned = listOf(PlanRow("EF 40'", null, "Distance: 7.43 km · Estimated Time: 45:16", isoDate = "2026-11-03", idInPlan = 85))
        val text = WeekBrief.render(frame, weeks, week, past, planned, "soirs en semaine, sortie longue le dimanche")
        assertEquals(
            listOf(
                "## Brief de la semaine (calculé par l'app)",
                "Semaine du 2/11 au 8/11 : 2/2 de la charpente (Modèle 10 km : Cursa le 17/01).",
                "Cibles : Spécifique · 40 km · sortie longue ≤ 1 h 30 · VMA, seuil, sortie longue.",
                "Pourquoi : Spécifique : VO2max et seuil.",
                "Jours de course : 4 par semaine ; disponibilités (profil) : soirs en semaine, sortie longue le dimanche.",
                "3 semaines d'avant (charpente face au fait) :",
                "- du 12/10 : fait 30 km en 3 sortie(s), plus longue 14 km, séances clés : « Seuil 2 x 15' ».",
                "- du 19/10 : fait 24,5 km en 3 sortie(s), plus longue 12 km, aucune séance clé.",
                "- du 26/10 : cible 33 km, fait 31 km en 4 sortie(s), plus longue 14 km, séances clés : « Seuil 2 x 20' ».",
                "Déjà au calendrier COROS cette semaine (jamais modifiées : pour en changer une, crée la nouvelle et indique l'ancienne dans `remplace`, l'athlète la supprimera) :",
                "- mar. 3/11 « EF 40' » (idInPlan 85) · 7,4 km · 45 min",
            ),
            text.lines().take(11),
        )
        assertTrue(text.lines().last().startsWith("Muscu : séances de la bibliothèque COROS"))
        assertTrue(WeekBrief.render(frame, weeks, week, past, null, null).contains("Calendrier COROS de la semaine non lu"))
        assertTrue(WeekBrief.render(frame, weeks, week, past, null, null, testDue = true).contains("\nTest de 5 km à placer cette semaine (aucune course ni test depuis 7 semaines)"))
    }
}
