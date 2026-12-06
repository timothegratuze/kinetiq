package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Distance
import com.timot.coroscoach.agent.RaceModels.Phase
import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FramePlannerTest {
    /** Lundi : la charpente commence aujourd'hui. */
    private val today = LocalDate.of(2026, 10, 26)

    private fun race(name: String, date: String, km: Double, priority: String = RacePriority.A, id: Long = 1, sport: String = "run") =
        RaceEntity(id = id, name = name, date = date, distanceKm = km, priority = priority, sport = sport)

    private fun inputs(race: RaceEntity?, others: List<RaceEntity> = emptyList(), runDays: Int = 4, recovery: LocalDate? = null) = FramePlanner.Inputs(
        today = today, race = race, baseKm = 30.0, longestKm = 14.0, easyPaceSec = 330.0, runDays = runDays, races = others, recoveryUntil = recovery,
    )

    /**
     * Hausse jamais au-delà de 10 % de la moyenne des 3 semaines de charge précédentes (arrondi au demi-km près) ;
     * semaines allégées et semaines de course B hors de cette moyenne.
     */
    private fun assertProgression(frame: FramePlanner.Frame) {
        val history = mutableListOf(frame.baseKm, frame.baseKm, frame.baseKm)
        frame.weeks.forEach { w ->
            assertTrue("${w.start} : ${w.targetKm} km", w.targetKm <= history.takeLast(3).average() * FramePlanner.VOLUME_RISE + 0.5)
            val reduced = w.deload || w.raceNote?.startsWith("Course C") == false
            if (!reduced) history += w.targetKm
        }
    }

    @Test
    fun `modele le plus proche, recuperation par distance`() {
        assertEquals(Distance.TEN_K to true, Distance.nearest(10.0))
        assertEquals(Distance.HALF to true, Distance.nearest(21.1))
        assertEquals(Distance.HALF to false, Distance.nearest(15.0))
        assertEquals(Distance.MARATHON to true, Distance.nearest(42.2))
        assertEquals(listOf(5, 7, 12, 24), listOf(5.0, 10.0, 21.1, 42.2).map(RecoveryRules::days))
    }

    @Test
    fun `10 km sur 12 semaines - base, specifique, affutage, 3 pour 1`() {
        val frame = FramePlanner.build(inputs(race("Cursa", "2027-01-17", 10.0)))
        assertEquals(today, frame.start)
        assertEquals(12, frame.weeks.size)
        assertEquals(
            List(5) { Phase.BASE } + List(5) { Phase.SPECIFIC } + List(2) { Phase.TAPER },
            frame.weeks.map { it.phase },
        )
        assertEquals(listOf(3, 7), frame.weeks.indices.filter { frame.weeks[it].deload })
        assertProgression(frame)
        assertTrue(frame.peakKm <= 30.0 * RaceModels.TEN_K.peakFactor)
        assertTrue(frame.weeks.all { it.longRunMaxMin <= 90 })
        assertEquals(listOf(Slot.VO2, Slot.THRESHOLD, Slot.LONG), frame.weeks[5].keys)
        assertEquals(listOf(Slot.THRESHOLD, Slot.LONG), frame.weeks[3].keys)
        assertEquals(listOf(Slot.THRESHOLD, Slot.SPEED, Slot.LONG), frame.weeks[0].keys)
        assertEquals(listOf(Slot.RACE_PACE, Slot.LONG), frame.weeks[10].keys)
        // Affûtage : 80 % puis 55 % du pic ; la semaine de course n'attend que la course.
        assertEquals(frame.peakKm * 0.8, frame.weeks[10].targetKm, 0.5)
        assertEquals(frame.peakKm * 0.55, frame.weeks[11].targetKm, 0.5)
        assertEquals(listOf(Slot.RACE), frame.weeks[11].keys)
        assertTrue(frame.weeks[11].why.startsWith("Semaine de course : Cursa le 17/01"))
        assertEquals(emptyList<String>(), frame.notes)
    }

    @Test
    fun `3 jours de course - une seule seance cle en plus de la sortie longue`() {
        val frame = FramePlanner.build(inputs(race("Cursa", "2027-01-17", 10.0), runDays = 3))
        assertEquals(listOf(Slot.VO2, Slot.LONG), frame.weeks[5].keys)
        assertEquals(listOf(Slot.THRESHOLD, Slot.LONG), frame.weeks[0].keys)
    }

    @Test
    fun `base - deux seances d'intensite des 4 jours de course, une seule en allegee et a l'affutage`() {
        listOf(10.0 to "2027-01-17", 21.0975 to "2027-02-14", 42.195 to "2027-03-07").forEach { (km, date) ->
            val frame = FramePlanner.build(inputs(race("Cursa", date, km)))
            val base = frame.weeks.filter { it.phase == Phase.BASE }
            assertTrue("$km km : base trop courte", base.size >= 4)
            base.forEach { w ->
                val expected = if (w.deload) listOf(Slot.THRESHOLD, Slot.LONG) else listOf(Slot.THRESHOLD, Slot.SPEED, Slot.LONG)
                assertEquals("$km km, semaine du ${w.start}", expected, w.keys)
            }
            assertTrue("$km km", base.first { !it.deload }.why.contains("seuil et vitesse (efforts courts, récupération complète)"))
            // Affûtage : une séance de qualité et la sortie longue, comme avant ; la semaine de course n'attend que la course.
            frame.weeks.filter { it.phase == Phase.TAPER }.dropLast(1).forEach { assertEquals("$km km", 2, it.keys.size) }
        }
        // Avec 5 ou 6 jours, toujours 2 ; avec 3 jours, une seule. Sans course aussi.
        assertEquals(listOf(Slot.THRESHOLD, Slot.SPEED, Slot.LONG), FramePlanner.build(inputs(race("Cursa", "2027-01-17", 10.0), runDays = 6)).weeks[0].keys)
        val noRace = FramePlanner.build(inputs(null))
        assertEquals(listOf(Slot.THRESHOLD, Slot.SPEED, Slot.LONG), noRace.weeks[0].keys)
        assertEquals(listOf(Slot.THRESHOLD, Slot.LONG), noRace.weeks[3].keys)
        assertEquals(listOf(Slot.THRESHOLD, Slot.LONG), FramePlanner.build(inputs(null, runDays = 3)).weeks[0].keys)
    }

    @Test
    fun `semi avec une course B a S-4 et une course C`() {
        val half = race("Semi de Barcelone", "2027-02-14", 21.0975)
        val b = race("10 km de prépa", "2027-01-17", 10.0, RacePriority.B, id = 2)
        val c = race("Cursa du quartier", "2026-12-06", 5.0, RacePriority.C, id = 3)
        val frame = FramePlanner.build(inputs(half, listOf(b, c)))
        assertEquals(16, frame.weeks.size)
        val bWeek = frame.weeks.single { it.start == LocalDate.of(2027, 1, 11) }
        assertEquals(Slot.RACE, bWeek.keys.first())
        assertEquals("Course B 10 km de prépa (17/01) : semaine à −20 %, la course remplace la séance clé, 2 jours faciles après.", bWeek.raceNote)
        assertEquals("Course C Cursa du quartier (6/12) : pas de séance clé la veille.", frame.weeks.single { it.start == LocalDate.of(2026, 11, 30) }.raceNote)
        assertEquals(Slot.LONG_PACE, frame.weeks.first { it.phase == Phase.SPECIFIC && !it.deload }.keys.last())
        assertProgression(frame)
    }

    @Test
    fun `semi - 2 seances de qualite en specifique, 3 la semaine de pointe`() {
        val frame = FramePlanner.build(inputs(race("Semi de Sitges", "2027-02-14", 21.0975)))
        val specific = frame.weeks.withIndex().filter { it.value.phase == Phase.SPECIFIC && !it.value.deload && it.value.keys.first() != Slot.RACE }
        assertTrue(specific.isNotEmpty())
        specific.forEach { (k, week) ->
            // Semaine de pointe : celle d'avant une semaine allégée, ou la dernière avant l'affûtage.
            val next = frame.weeks.getOrNull(k + 1)
            val peak = next?.deload == true || next?.phase == Phase.TAPER
            val expected = if (peak) listOf(Slot.THRESHOLD, Slot.RACE_PACE, Slot.LONG_PACE) else listOf(Slot.THRESHOLD, Slot.LONG_PACE)
            assertEquals("semaine ${week.start} (pointe : $peak)", expected, week.keys)
        }
        // Majorité à 2 séances de qualité (la sortie longue avec blocs en est une).
        assertTrue(specific.count { it.value.keys.size == 2 } > specific.count { it.value.keys.size == 3 })
        assertTrue(specific.any { it.value.keys.size == 3 })
        assertProgression(frame)
    }

    @Test
    fun `marathon - sortie longue plafonnee a 32 km, affutage de 3 semaines`() {
        val frame = FramePlanner.build(inputs(race("Marathon de Barcelone", "2027-03-07", 42.195)))
        assertEquals(19, frame.weeks.size)
        assertEquals(List(3) { Phase.TAPER }, frame.weeks.takeLast(3).map { it.phase })
        // 32 km à 5:30 : 176 min.
        assertTrue(frame.weeks.all { it.longRunMaxMin <= 176 })
        assertProgression(frame)
    }

    @Test
    fun `ultra en boucles - modele ultra, 4 h au plus, sorties enchainees en specifique`() {
        assertEquals(Distance.ULTRA to true, Distance.nearest(100.6))
        assertEquals(Distance.ULTRA to false, Distance.nearest(80.0))
        assertEquals(Distance.MARATHON to false, Distance.nearest(50.0))
        // Trail long : même modèle, signalé (distance et parcours roulant).
        assertEquals(
            listOf("Course de 80,0 km : modèle ultra, le plus proche.", "Course hors route : modèle ultra établi pour un parcours roulant, dénivelé à travailler en plus."),
            FramePlanner.build(inputs(race("Trail des crêtes", "2027-02-14", 80.0, sport = "trail"))).notes,
        )
        // Backyard de 24 boucles (161 km) : le nombre de boucles ne se signale pas.
        assertEquals(1, FramePlanner.build(inputs(race("Backyard", "2027-02-14", Backyard.km(24), sport = Backyard.SPORT))).notes.size)
        val frame = FramePlanner.build(inputs(race("Backyard de Barcelone", "2027-02-14", Backyard.km(15), sport = Backyard.SPORT)))
        assertEquals(RaceModels.ULTRA, frame.model)
        assertEquals(16, frame.weeks.size)
        // Affûtage de 2 semaines (60 puis 40 % du pic), comme les plans d'entraîneurs du format.
        assertEquals(List(8) { Phase.BASE } + List(6) { Phase.SPECIFIC } + List(2) { Phase.TAPER }, frame.weeks.map { it.phase })
        assertEquals(frame.peakKm * 0.6, frame.weeks[14].targetKm, 0.5)
        assertTrue(frame.weeks.all { it.longRunMaxMin <= 240 })
        // Une seule séance de qualité, et les sorties longues enchaînées le week-end.
        assertEquals(listOf(Slot.THRESHOLD, Slot.LONG_DOUBLE), frame.weeks.first { it.phase == Phase.SPECIFIC && !it.deload }.keys)
        assertTrue(frame.weeks.filter { it.phase == Phase.BASE }.none { Slot.LONG_DOUBLE in it.keys })
        assertTrue(frame.weeks.filter { it.phase == Phase.BASE && !it.deload }.all { it.keys == listOf(Slot.THRESHOLD, Slot.LONG) })
        assertTrue(frame.peakKm <= 30.0 * RaceModels.ULTRA.peakFactor)
        assertProgression(frame)
        assertEquals(listOf("Course en boucles (backyard) : en phase spécifique, la sortie longue se court en boucles de 6,7 km, une par heure."), frame.notes)
    }

    @Test
    fun `preparation courte, distance non standard, hors route`() {
        val frame = FramePlanner.build(inputs(race("Trail des collines", "2026-12-06", 15.0, sport = "trail")))
        assertEquals(
            listOf(
                "Course de 15,0 km : modèle semi, le plus proche.",
                "Course hors route : modèle route le plus proche, dénivelé à travailler en plus.",
                "Préparation courte : 6 semaine(s) pour 12 à 16 conseillées.",
            ),
            frame.notes,
        )
        assertEquals(listOf(Phase.SPECIFIC, Phase.SPECIFIC, Phase.SPECIFIC, Phase.SPECIFIC, Phase.TAPER, Phase.TAPER), frame.weeks.map { it.phase })
    }

    @Test
    fun `recuperation en tete, base sans course, course trop proche`() {
        val recovering = FramePlanner.build(inputs(race("Cursa", "2027-01-17", 10.0), recovery = today.plusDays(10)))
        assertEquals(listOf(Phase.RECOVERY, Phase.RECOVERY, Phase.BASE), recovering.weeks.take(3).map { it.phase })
        assertTrue(recovering.weeks.take(2).all { it.keys.isEmpty() && it.targetKm == 18.0 })

        val base = FramePlanner.build(inputs(null))
        assertEquals(4, base.weeks.size)
        assertEquals(listOf(false, false, false, true), base.weeks.map { it.deload })
        assertTrue(base.weeks.all { it.phase == Phase.BASE })

        assertThrows(IllegalArgumentException::class.java) { FramePlanner.build(inputs(race("Cursa", "2026-10-25", 10.0))) }
        // Mardi : la charpente commence le lundi suivant.
        assertEquals(LocalDate.of(2026, 11, 2), FramePlanner.start(today.plusDays(1)))
        assertFalse(base.weeks.any { it.keys.contains(Slot.RACE) })
    }

    @Test
    fun `apres une semaine allegee, la montee reprend sans stagner`() {
        val w = FramePlanner.build(inputs(race("Cursa", "2027-01-17", 10.0))).weeks
        assertTrue(w[3].deload)
        // La semaine allégée ne tire plus la moyenne vers le bas : la suivante dépasse la dernière semaine de charge.
        assertTrue("${w[2].targetKm} → ${w[4].targetKm}", w[4].targetKm > w[2].targetKm)
    }
}
