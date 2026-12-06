package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.db.WellnessEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

class WellbeingTest {
    private val monday = LocalDate.of(2026, 10, 12)

    private fun session(date: LocalDate, id: String, vararg exercises: ExerciseVolume) = StrengthSessionEntity(
        labelId = id,
        date = date.toString(),
        tonnageKg = exercises.sumOf { it.tonnageKg },
        sets = exercises.sumOf { it.sets },
        reps = exercises.sumOf { it.reps },
        bodyweightSets = 0,
        exercises = Json.encodeToString(ListSerializer(ExerciseVolume.serializer()), exercises.toList()),
    )

    private fun squat(sets: Int, e1rm: Double, name: String = "Back Squat") =
        ExerciseVolume(name, sets, sets * 5, sets * 5 * e1rm * 0.8, muscles = listOf(MuscleGroup.QUADS), bestKg = e1rm * 0.85, bestReps = 5, e1rmKg = e1rm)

    @Test
    fun `squat lourd lundi, jambes chargees mardi, qualite possible mercredi`() {
        val sessions = listOf(
            session(monday.minusDays(21), "a", squat(5, 100.0)),
            session(monday.minusDays(14), "b", squat(5, 100.0)),
            session(monday, "c", squat(5, 98.0)),
        )
        val tuesday = MuscleFreshness.compute(sessions, emptyList(), monday.plusDays(1))
        val quads = tuesday.single { it.zone == MuscleFreshness.Zone.QUADS }
        assertEquals(monday.plusDays(2), quads.freeFrom)
        assertTrue(quads.reason!!, quads.reason!!.contains("lourd"))
        assertTrue(MuscleFreshness.keySessionAdvice(tuesday, monday.plusDays(1))!!.contains("à partir de demain"))
        // Haut du corps et autres zones non touchés.
        assertNull(tuesday.single { it.zone == MuscleFreshness.Zone.UPPER }.freeFrom)
        val wednesday = MuscleFreshness.compute(sessions, emptyList(), monday.plusDays(2))
        assertNull(MuscleFreshness.legsFreeFrom(wednesday))
        // Texte du coach : zones chargées et jour de reprise de la qualité ; tout frais, une ligne explicite.
        val loaded = MuscleFreshness.describe(tuesday, monday.plusDays(1))
        assertTrue(loaded, loaded.contains("- Quadriceps : chargé jusqu'à"))
        assertTrue(loaded, loaded.contains("Jambes : séance de qualité possible à partir de demain."))
        assertTrue(MuscleFreshness.describe(wednesday, monday.plusDays(2)).startsWith("Toutes les zones sont fraîches"))
    }

    @Test
    fun `souleve de terre lourd, ischios et fessiers charges (plus seulement le dos)`() {
        fun deadlift(e1rm: Double, name: String = "Deadlift") = ExerciseVolume(name, 4, 20, 20 * e1rm * 0.8, bestKg = e1rm * 0.85, bestReps = 5, e1rmKg = e1rm)
        val sessions = listOf(
            session(monday.minusDays(14), "a", deadlift(150.0)),
            session(monday, "b", deadlift(148.0)),
        )
        val tuesday = MuscleFreshness.compute(sessions, emptyList(), monday.plusDays(1))
        val posterior = tuesday.single { it.zone == MuscleFreshness.Zone.POSTERIOR }
        assertEquals(monday.plusDays(2), posterior.freeFrom)
        assertEquals(monday.plusDays(2), tuesday.single { it.zone == MuscleFreshness.Zone.UPPER }.freeFrom)
        assertNull(tuesday.single { it.zone == MuscleFreshness.Zone.QUADS }.freeFrom)
        // Variante jambes tendues : ischios seuls, comme avant.
        val rdl = MuscleFreshness.compute(listOf(session(monday, "c", deadlift(120.0, "Romanian Deadlift"))), emptyList(), monday)
        assertNull(rdl.single { it.zone == MuscleFreshness.Zone.UPPER }.freeFrom)
    }

    @Test
    fun `RPE 9 saisi, lourd des la premiere seance, RPE 8 modere`() {
        fun squatRpe(rpe: Double?) = ExerciseVolume("Squat", 5, 25, 2500.0, bestKg = 100.0, bestReps = 5, e1rmKg = 116.7, rpe = rpe)
        val heavy = MuscleFreshness.compute(listOf(session(monday, "a", squatRpe(9.0))), emptyList(), monday)
        val quads = heavy.single { it.zone == MuscleFreshness.Zone.QUADS }
        assertEquals(monday.plusDays(2), quads.freeFrom)
        assertTrue(quads.reason!!, quads.reason!!.contains("lourd (RPE 9)"))
        val moderate = MuscleFreshness.compute(listOf(session(monday, "b", squatRpe(8.0))), emptyList(), monday)
        assertEquals(monday.plusDays(1), moderate.single { it.zone == MuscleFreshness.Zone.QUADS }.freeFrom)
        val none = MuscleFreshness.compute(listOf(session(monday, "c", squatRpe(null))), emptyList(), monday)
        assertEquals(monday.plusDays(1), none.single { it.zone == MuscleFreshness.Zone.QUADS }.freeFrom)
    }

    @Test
    fun `muscu prevue lue par son nom, projetee sur les jours suivants`() {
        assertEquals(true, MuscleFreshness.legsOf("Muscu jambes"))
        assertEquals(true, MuscleFreshness.legsOf("Squat 5x5"))
        assertEquals(true, MuscleFreshness.legsOf("Soulevé de terre"))
        assertEquals(true, MuscleFreshness.legsOf("Full body"))
        assertEquals(false, MuscleFreshness.legsOf("Muscu haut du corps"))
        assertEquals(false, MuscleFreshness.legsOf("Renfo gainage"))
        assertNull(MuscleFreshness.legsOf("Muscu"))
        assertNull(MuscleFreshness.legsOf(""))
        val planned = MuscleFreshness.plannedLoads("Muscu jambes", monday)
        assertEquals(setOf(MuscleFreshness.Zone.QUADS, MuscleFreshness.Zone.POSTERIOR), planned.map { it.zone }.toSet())
        assertTrue(MuscleFreshness.plannedLoads("Muscu haut du corps", monday).isEmpty())
        val fresh = MuscleFreshness.compute(emptyList(), emptyList(), monday)
        // Le jour même : supposée faite après la séance clé ; le lendemain : chargé ; à J+2 : frais.
        assertTrue(MuscleFreshness.legsLoadedOn(monday, fresh, planned).isEmpty())
        assertEquals(2, MuscleFreshness.legsLoadedOn(monday.plusDays(1), fresh, planned).size)
        assertTrue(MuscleFreshness.legsLoadedOn(monday.plusDays(2), fresh, planned).isEmpty())
        // Muscu faite (gros volume, 2 jours) : chargée le lendemain.
        val done = MuscleFreshness.compute(listOf(session(monday, "a", squat(10, 100.0))), emptyList(), monday)
        val loaded = MuscleFreshness.legsLoadedOn(monday.plusDays(1), done, emptyList())
        assertEquals(listOf(MuscleFreshness.Zone.QUADS), loaded.map { it.zone })
    }

    @Test
    fun `exercice repris apres 3 semaines, un jour de plus`() {
        val sessions = listOf(
            session(monday.minusDays(30), "a", squat(4, 100.0)),
            session(monday, "b", squat(4, 60.0, name = "Bulgarian Split Squat")),
        )
        val states = MuscleFreshness.compute(sessions, emptyList(), monday.plusDays(1))
        assertEquals(monday.plusDays(3), states.single { it.zone == MuscleFreshness.Zone.QUADS }.freeFrom)
    }

    @Test
    fun `seance moderee, padel et courbatures`() {
        // Squat fait 10 jours avant (pas « repris »), aujourd'hui à 70 % du meilleur 1RM : séance modérée.
        val moderate = listOf(
            session(monday.minusDays(28), "a", squat(4, 100.0)),
            session(monday.minusDays(10), "b", squat(4, 100.0)),
            session(monday, "c", squat(4, 70.0)),
        )
        // Séance modérée : seulement le jour même.
        assertNull(MuscleFreshness.legsFreeFrom(MuscleFreshness.compute(moderate, emptyList(), monday.plusDays(1))))
        // Courbatures fortes le lendemain : un jour de plus.
        val sore = MuscleFreshness.compute(moderate, emptyList(), monday.plusDays(1), soreness = 4)
        assertEquals(monday.plusDays(2), MuscleFreshness.legsFreeFrom(sore))
        val padel = ActivityLogEntity("p", monday.toString(), "Padel", "Padel", durationSeconds = 90 * 60)
        val sameDay = MuscleFreshness.compute(emptyList(), listOf(padel), monday)
        assertEquals(monday.plusDays(1), sameDay.single { it.zone == MuscleFreshness.Zone.CALVES }.freeFrom)
    }

    @Test
    fun `statut malade, voyage et reprise`() {
        assertEquals(3, AthleteStatus.travelDays(3, eastward = true))
        assertEquals(2, AthleteStatus.travelDays(3, eastward = false))
        val sick = AthleteStatusEntity(kind = AthleteStatus.Kind.SICK_BODY.key, startDate = monday.toString())
        val g = AthleteStatus.guidance(sick, monday.plusDays(2))!!
        assertEquals(3, g.day)
        assertTrue(g.noIntensity && g.muteLoadSignals && g.mutePhysioAlerts)
        assertEquals(monday.plusDays(9), g.normalFrom)
        assertTrue(AthleteStatus.describe(sick, monday)!!.contains("aucune séance d'intensité"))
        val back = AthleteStatusEntity(kind = AthleteStatus.Kind.RETURN.key, startDate = monday.toString())
        assertNotNull(AthleteStatus.active(back, monday.plusDays(20)))
        assertNull(AthleteStatus.active(back, monday.plusDays(AthleteStatus.RETURN_DAYS)))
        val travel = AthleteStatusEntity(kind = AthleteStatus.Kind.TRAVEL.key, startDate = monday.toString(), timezones = 6, eastward = true)
        assertTrue(AthleteStatus.guidance(travel, monday.plusDays(2))!!.mutePhysioAlerts)
        assertFalse(AthleteStatus.guidance(travel, monday.plusDays(7))!!.mutePhysioAlerts)
    }

    @Test
    fun `reprise, ratios en sourdine mais pas la VFC, voyage, l'inverse`() {
        val report = LoadMonitor.Report(
            weekLoad = 900, chronicWeekLoad = 400, monotony = null, strain = null, previousStrain = null, hrv7 = 50.0, hrv28 = 60.0,
            corosRatio = 1.8, corosComment = null, estimatedShare = 0.0,
            signals = listOf(
                LoadMonitor.Signal(LoadMonitor.Level.ALERT, "ratio", kind = LoadMonitor.Kind.RATIO),
                LoadMonitor.Signal(LoadMonitor.Level.CAUTION, "vfc", kind = LoadMonitor.Kind.HRV),
            ),
        )
        val back = AthleteStatus.guidance(AthleteStatusEntity(kind = AthleteStatus.Kind.RETURN.key, startDate = monday.toString()), monday)
        assertEquals(listOf(LoadMonitor.Kind.HRV), LoadMonitor.forStatus(report, back).signals.map { it.kind })
        val travel = AthleteStatus.guidance(AthleteStatusEntity(kind = AthleteStatus.Kind.TRAVEL.key, startDate = monday.toString(), timezones = 6, eastward = true), monday)
        assertEquals(listOf(LoadMonitor.Kind.RATIO), LoadMonitor.forStatus(report, travel).signals.map { it.kind })
        assertEquals(2, LoadMonitor.forStatus(report, null).signals.size)
    }

    /** 140 nuits : la caféine tardive (un soir sur trois) baisse la VFC de 15 % ; les écrans n'y changent rien. */
    private fun dataset(effect: Double = 0.15, nights: Int = 140): Triple<List<WellnessEntity>, List<DailyMetricEntity>, List<ActivityLogEntity>> {
        val random = Random(7)
        val start = monday.minusDays(nights.toLong())
        val wellness = mutableListOf<WellnessEntity>()
        val metrics = mutableListOf<DailyMetricEntity>()
        (0 until nights).forEach { i ->
            val date = start.plusDays(i.toLong())
            val late = i % 3 == 0
            val screens = random.nextBoolean()
            val noise = exp(random.nextDouble(-0.08, 0.08))
            val hrv = 60.0 * noise * if (late) 1 - effect else 1.0
            metrics += DailyMetricEntity(date.toString(), hrv = hrv.roundToInt(), sleepMinutes = 440 + random.nextInt(-20, 20))
            wellness += WellnessEntity(
                date = date.toString(), habitsLogged = true,
                caffeineSources = if (late) "cafe" else "the", caffeineLastHour = if (late) 16 else 10, lateScreens = screens,
            )
        }
        return Triple(wellness, metrics, emptyList())
    }

    @Test
    fun `cafeine tardive associee a une VFC plus basse, ecrans sans effet`() {
        val (w, m, a) = dataset()
        val result = HabitInsights.analyze(w, m, a)
        val caffeine = result.findings.single { it.habit == HabitInsights.Habit.LATE_CAFFEINE && it.metric == HabitInsights.Metric.HRV }
        assertTrue(caffeine.describe(), caffeine.effect in -20.0..-10.0)
        assertTrue(caffeine.describe().contains("association"))
        assertTrue(result.findings.none { it.habit == HabitInsights.Habit.LATE_SCREENS })
    }

    @Test
    fun `peu de soirees notees, pas de constat mais l'avancement`() {
        val (w, m, a) = dataset(nights = 40)
        val result = HabitInsights.analyze(w.takeLast(12), m, a)
        assertTrue(result.findings.isEmpty())
        val progress = result.progress.single { it.habit == HabitInsights.Habit.LATE_CAFFEINE }
        assertFalse(progress.ready)
        assertTrue(HabitInsights.describe(result)!!.contains("collecte en cours"))
        // Caféine sans heure : inconnu, ni tardive ni pas tardive.
        assertNull(HabitInsights.has(WellnessEntity(date = "2026-10-12", habitsLogged = true, caffeineSources = "cafe"), HabitInsights.Habit.LATE_CAFFEINE))
        // Alcool : dès un verre ; « aucun » compte comme une soirée sans.
        assertEquals(true, HabitInsights.has(WellnessEntity(date = "2026-10-12", habitsLogged = true, alcoholDrinks = 2), HabitInsights.Habit.ALCOHOL))
        assertEquals(false, HabitInsights.has(WellnessEntity(date = "2026-10-12", habitsLogged = true, alcoholDrinks = 0), HabitInsights.Habit.ALCOHOL))
    }

    @Test
    fun `3 x 10 a 68 % du 1RM - hypertrophie, pas une seance lourde`() {
        // 1RM estimé par Epley à 91 % du meilleur, mais 10 répétitions : hors zone de force.
        val tenReps = ExerciseVolume("Back Squat", 3, 30, 2040.0, muscles = listOf(MuscleGroup.QUADS), bestKg = 68.0, bestReps = 10, e1rmKg = 90.7)
        val sessions = listOf(session(monday.minusDays(14), "a", squat(5, 100.0)), session(monday, "b", tenReps))
        val quads = MuscleFreshness.compute(sessions, emptyList(), monday).single { it.zone == MuscleFreshness.Zone.QUADS }
        assertEquals(monday.plusDays(1), quads.freeFrom)
    }
}
