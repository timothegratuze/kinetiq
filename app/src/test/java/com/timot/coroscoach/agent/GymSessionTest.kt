package com.timot.coroscoach.agent

import com.timot.coroscoach.data.GymStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Séance en salle : état pur, série par série. */
class GymSessionTest {
    private val t0 = 1_800_000_000_000L
    private val squat = GymExercise("Squat", targets = List(3) { SetDone(5, 100.0) }, restSeconds = 180, bestE1rm = 116.7, heaviest = 100.0)
    private val calves = GymExercise("Mollets", targets = List(2) { SetDone(12, 60.0) }, restSeconds = 90)
    private val session = GymSession("2026-12-23", t0, "Jambes", listOf(squat, calves))

    @Test
    fun `serie notee - repos lance, puis exercice suivant, puis fin sans repos`() {
        var s = session.log(5, 100.0, t0)
        assertEquals(GymRest(t0, t0 + 180_000), s.rest)
        assertEquals(0, s.current)
        s = s.log(5, 100.0, t0).log(5, 100.0, t0)
        assertEquals("Mollets", s.exercise!!.name)
        // Repos de l'exercice qu'on vient de finir, et RPE toujours sur sa dernière série.
        assertEquals(t0 + 180_000, s.rest!!.endsAt)
        assertEquals(8.5, s.rate(8.5).exercises[0].done.last().rpe!!, 0.0)
        s = s.log(12, 60.0, t0)
        assertEquals(t0 + 90_000, s.rest!!.endsAt)
        s = s.log(12, 60.0, t0)
        assertTrue(s.complete)
        assertNull(s.rest)
        assertEquals(5, s.setsDone)
        assertEquals(2940.0, s.tonnageKg, 0.01)
    }

    @Test
    fun `charge changee sur place - gardee pour les series suivantes`() {
        val s = session.log(5, 95.0, t0)
        assertEquals(SetDone(5, 95.0), s.exercise!!.next)
        // Montée en charge prévue : chaque série garde sa propre charge.
        val ramp = GymExercise("Squat", targets = listOf(SetDone(5, 60.0), SetDone(5, 100.0)), done = listOf(SetDone(5, 65.0)))
        assertEquals(SetDone(5, 100.0), ramp.next)
        // Au-delà du prévu : la dernière série, sans son RPE.
        assertEquals(SetDone(4, 100.0), squat.copy(done = List(3) { SetDone(4, 100.0, 9.0) }).next)
    }

    @Test
    fun `annuler - revient a l'exercice de la serie retiree et arrete le repos`() {
        val s = session.log(5, 100.0, t0).log(5, 100.0, t0).log(5, 100.0, t0)
        val undone = s.undo()
        assertEquals(0, undone.current)
        assertEquals(2, undone.exercise!!.done.size)
        assertNull(undone.rest)
        assertNull(session.log(5, 100.0, t0).undo().lastSet)
        assertEquals(session, session.undo())
    }

    @Test
    fun `repos regle - la duree suit pour les series suivantes, dans les bornes`() {
        var s = session.log(5, 100.0, t0).adjustRest(30)
        assertEquals(t0 + 210_000, s.rest!!.endsAt)
        s = s.log(5, 100.0, t0 + 300_000)
        assertEquals(t0 + 300_000 + 210_000, s.rest!!.endsAt)
        repeat(20) { s = s.adjustRest(-30) }
        assertEquals(GymSession.MIN_REST, s.exercises[0].restSeconds)
        assertEquals(session, session.adjustRest(30))
        assertNull(s.skipRest().rest)
    }

    @Test
    fun `seance libre - repos apres chaque serie, jamais terminee toute seule`() {
        val free = GymSession.free(LocalDate.of(2026, 12, 23), t0).add("Dips", emptyList())
        val s = free.log(8, 0.0, t0)
        assertNotNull(s.rest)
        assertEquals(false, s.complete)
        assertEquals("Dips", s.exercise!!.name)
        assertEquals(SetDone(8, 0.0), s.exercise!!.next)
        // Déjà présent, écrit autrement : affiché, pas ajouté deux fois.
        assertEquals(1, s.add(" dips ", emptyList()).exercises.size)
        assertEquals(GymSession.free(LocalDate.of(2026, 12, 23), t0), GymSession.free(LocalDate.of(2026, 12, 23), t0).log(8, 0.0, t0))
    }

    @Test
    fun `exercice ajoute en salle - suit la semaine, la reprise et la course proche comme les autres`() {
        val today = LocalDate.of(2026, 12, 23)
        fun known(daysAgo: Long) = StrengthRecords.compute(
            listOf(StrengthParser.summarize(StrengthEntry.placeholder("a", today.minusDays(daysAgo)), emptyList(), listOf(StrengthLabel("Squat", 4, reps = 5, weightKg = 100.0, rpe = 8.0)))),
        )
        val free = GymSession.free(today, t0)
        val normal = free.add("squat", known(4)).exercise!!
        assertEquals("Squat", normal.name)
        assertEquals(List(4) { SetDone(5, 102.5) }, normal.targets)
        assertNull(normal.note)
        // Semaine de récup : même allègement que la séance proposée.
        val light = free.copy(mode = StrengthPlan.Mode.LIGHT).add("Squat", known(4)).exercise!!
        assertEquals(List(2) { SetDone(5, 87.5) }, light.targets)
        assertNull(light.note)
        val resumed = free.add("Squat", known(25)).exercise!!
        assertEquals(List(2) { SetDone(5, 87.5) }, resumed.targets)
        assertEquals("Reprise après 25 jours : séries allégées.", resumed.note)
        // Course proche : prévenu, y compris pour un exercice jamais fait ; le haut du corps n'est pas concerné.
        val race = free.copy(legsOff = "course A « Semi » dans 3 jours")
        assertEquals("Jambes à éviter : course A « Semi » dans 3 jours.", race.add("Squat", known(4)).exercise!!.note)
        assertEquals("Jambes à éviter : course A « Semi » dans 3 jours.", race.add("Fentes", emptyList()).exercise!!.note)
        assertNull(race.add("Tractions", emptyList()).exercise!!.note)
    }

    @Test
    fun `serie annoncee par la notification - notee sur son exercice, une seule fois`() {
        val shown = session.log(5, 95.0, t0).select(1)
        val done = shown.logAnnounced("Squat", 1, t0 + 180_000)
        assertEquals(listOf(SetDone(5, 95.0), SetDone(5, 95.0)), done.exercises[0].done)
        assertEquals(0, done.exercises[1].done.size)
        assertEquals("Squat", done.exercise!!.name)
        // Second appui, exercice retiré, notification d'une ancienne version : rien.
        assertEquals(done, done.logAnnounced("Squat", 1, t0 + 181_000))
        assertEquals(done, done.logAnnounced("Presse", 0, t0))
        assertEquals(done, done.logAnnounced(null, -1, t0))
    }

    @Test
    fun `retirer un exercice - jamais s'il a une serie faite`() {
        val started = session.log(5, 100.0, t0)
        assertEquals(started, started.remove(0))
        val left = started.select(1).remove(1)
        assertEquals(listOf("Squat"), left.exercises.map { it.name })
        assertEquals(0, left.current)
        assertEquals(0, left.lastExercise)
        val first = session.log(5, 100.0, t0).select(1).log(12, 60.0, t0).copy(exercises = session.exercises).remove(0)
        assertEquals("Mollets", first.exercise!!.name)
        assertEquals(0, first.lastExercise)
    }

    @Test
    fun `machine occupee - le remplacant prend la place, les series deja faites restent`() {
        val swapped = session.replace(0, "Presse à cuisses", emptyList())
        assertEquals(listOf("Presse à cuisses", "Mollets"), swapped.exercises.map { it.name })
        assertEquals("Squat", swapped.exercise!!.replaces)
        // Jamais fait : le nombre de séries prévu, sans charge inventée.
        assertEquals(3 to emptyList<SetDone>(), swapped.exercise!!.let { it.planned to it.targets })
        assertEquals("Squat", swapped.replace(0, "Fentes", emptyList()).exercise!!.replaces)
        val started = session.log(5, 100.0, t0).replace(0, "Presse à cuisses", emptyList())
        assertEquals(listOf("Squat", "Presse à cuisses", "Mollets"), started.exercises.map { it.name })
        assertTrue(started.exercises[0].closed)
        assertEquals("Presse à cuisses", started.exercise!!.name)
        assertEquals(SetDone(5, 100.0), started.lastSet)
        // Déjà dans la séance : affiché, pas ajouté deux fois.
        val moved = session.replace(0, "mollets", emptyList())
        assertEquals(2 to "Mollets", moved.exercises.size to moved.exercise!!.name)
        assertEquals(session, session.replace(0, "squat", emptyList()))
    }

    @Test
    fun `exercice arrete la - la seance peut finir, une serie de plus le rouvre`() {
        val s = session.log(5, 100.0, t0).close(0)
        assertEquals("Mollets", s.exercise!!.name)
        val done = s.log(12, 60.0, t0).log(12, 60.0, t0)
        assertTrue(done.complete)
        assertNull(done.rest)
        val again = done.select(0).log(5, 100.0, t0)
        assertEquals(false, again.exercises[0].closed)
        assertEquals(false, again.complete)
        // Tout sauté sans une série : rien à enregistrer, la séance n'est pas « finie ».
        assertEquals(false, session.close(0).close(1).complete)
        assertEquals(session, session.close(7))
    }

    @Test
    fun `pas de charge change en salle - les series prevues suivent, une fois commence elles restent`() {
        val press = GymExercise("Presse à cuisses", targets = List(3) { SetDone(10, 62.5) }, last = List(3) { SetDone(10, 60.0, 8.0) }, warmup = listOf(SetDone(6, 25.0), SetDone(6, 50.0)))
        val s = GymSession("2026-12-23", t0, "x", listOf(press))
        assertEquals(List(3) { SetDone(10, 65.0) }, s.step(0, 5.0).exercise!!.targets)
        assertEquals(listOf(25.0, 50.0), s.step(0, 5.0).exercise!!.warmup.map { it.kg })
        assertEquals(press.targets, s.step(0, 5.0).step(0, null).exercise!!.targets)
        assertEquals(press.targets, s.log(10, 62.5, t0).step(0, 5.0).exercise!!.targets)
        // Séance allégée : sur les crans de l'appareil, au plus près.
        val light = s.copy(exercises = listOf(press.copy(targets = List(2) { SetDone(10, 52.5) }))).step(0, 5.0)
        assertEquals(List(2) { SetDone(10, 50.0) }, light.exercise!!.targets)
    }

    @Test
    fun `RPE manquant - demande au bilan pour les exercices charges, note sur la derniere serie de travail`() {
        val s = session.log(5, 100.0, t0).rate(7.0).log(5, 100.0, t0).log(3, 60.0, t0).log(12, 60.0, t0).rate(8.0)
        // Une première série facile ne suffit pas ; la dernière, plus légère, non plus.
        assertEquals(listOf(0), s.unrated())
        val rated = s.rateWork(0, 9.0)
        assertEquals(listOf(7.0, 9.0, null), rated.exercises[0].done.map { it.rpe })
        assertEquals(emptyList<Int>(), rated.unrated())
        assertEquals(emptyList<Int>(), s.copy(mode = StrengthPlan.Mode.LIGHT).unrated())
        val pullups = GymSession("2026-12-23", t0, "x", listOf(GymExercise("Tractions", targets = List(1) { SetDone(8, 0.0) }))).log(8, 0.0, t0)
        assertEquals(emptyList<Int>(), pullups.unrated())
        // Arrêté avant la moitié des séries : la prochaine charge n'en dépend pas, rien à demander.
        fun squats(done: Int) = GymSession("2026-12-23", t0, "x", listOf(GymExercise("Squat", targets = List(4) { SetDone(5, 100.0) }, done = List(done) { SetDone(5, 100.0) }))).unrated()
        assertEquals(listOf(emptyList(), listOf(0)), listOf(squats(1), squats(2)))
    }

    @Test
    fun `seance laissee la - duree arretee au dernier geste, perimee seulement un autre jour`() {
        val today = LocalDate.of(2026, 12, 23)
        val minute = 60_000L
        val s = session.log(5, 100.0, t0).copy(activeAt = t0 + 50 * minute)
        assertEquals(50, s.minutes(t0 + 50 * minute))
        assertEquals(60, s.minutes(t0 + 60 * minute))
        assertEquals(50, s.minutes(t0 + 3000 * minute))
        assertEquals(false, s.stale(today, t0 + 3000 * minute))
        assertEquals(true, s.stale(today.plusDays(1), t0 + 3000 * minute))
        // Commencée avant minuit, encore active après.
        assertEquals(false, s.stale(today.plusDays(1), t0 + 60 * minute))
    }

    @Test
    fun `seance libre gardee comme seance type - ses exercices, ses series et un nom`() {
        val today = LocalDate.of(2026, 12, 23)
        val free = GymSession.free(today, t0, keep = true).add("Squat", emptyList()).log(5, 100.0, t0).log(5, 100.0, t0).add("Fentes", emptyList())
        assertEquals(StrengthProgram(0, "Squat", listOf(ProgramExercise("Squat", 2)), days = setOf(today.toString())), free.programToKeep())
        val more = free.select(1).log(8, 40.0, t0)
        assertEquals("Jambes" to listOf(ProgramExercise("Squat", 2), ProgramExercise("Fentes", 1)), more.programToKeep()!!.let { it.title to it.exercises })
        assertNull(free.copy(keep = false).programToKeep())
        assertNull(GymSession.free(today, t0, keep = true).programToKeep())
    }

    @Test
    fun `record - 1RM estime puis charge, une fois battu il n'est plus annonce`() {
        assertNull(session.log(5, 100.0, t0).freshRecord())
        val s = session.log(5, 105.0, t0)
        assertEquals("Squat : 1RM estimé 122,5 kg (5 × 105 kg), contre 116,7 kg", s.freshRecord())
        assertNull(s.log(5, 105.0, t0).freshRecord())
        assertEquals(1, s.log(5, 105.0, t0).records().size)
        // Plus lourd, mais 1RM estimé plus bas.
        assertEquals("Squat : 2 × 105 kg, ta charge la plus lourde", session.log(2, 105.0, t0).freshRecord())
        // Exercice jamais fait : une première n'est pas un record.
        assertNull(GymSession("2026-12-23", t0, "x", listOf(calves)).log(12, 80.0, t0).freshRecord())
    }

    @Test
    fun `seance gardee entre deux ouvertures, texte illisible ignore`() {
        var saved: String? = null
        val store = GymStore({ saved }, { saved = it })
        store.update { session.log(5, 100.0, t0).rate(8.0) }
        assertEquals(store.session.value, GymStore({ saved }, { saved = it }).session.value)
        store.update { null }
        assertNull(saved)
        assertNull(GymStore({ "{" }, { }).session.value)
    }

    @Test
    fun `deja declare ce jour-la - sur le disque avant l'ecriture en base, pas en differe`() {
        val later = mutableListOf<String?>()
        val now = mutableListOf<String?>()
        val store = GymStore({ null }, { later += it }, { now += it })
        store.update { session }
        store.keep(store.freeze()!!.copy(before = listOf(StrengthEntry.Row("Gainage", 40, 0.0))))
        assertEquals(1, later.size)
        assertTrue(now.single()!!.contains("Gainage"))
    }

    @Test
    fun `seance figee pendant l'enregistrement - rien ne la change, un seul enregistrement a la fois`() {
        var saved: String? = null
        val store = GymStore({ saved }, { saved = it })
        assertNull(store.freeze())
        assertEquals(false, store.saving.value)
        store.update { session }
        assertEquals(session, store.freeze())
        assertNull(store.freeze())
        assertEquals(session, store.update { null })
        assertEquals(session, store.update { it?.log(5, 100.0, t0) })
        store.release(session)
        assertEquals(1, store.update { it?.log(5, 100.0, t0) }!!.setsDone)
        store.freeze()
        store.release(null)
        assertNull(store.session.value)
        assertNull(saved)
    }

    @Test
    fun `commencee depuis la proposition - objectifs, records et derniere fois repris`() {
        val today = LocalDate.of(2026, 12, 23)
        val past = StrengthParser.summarize(
            StrengthEntry.placeholder("a", today.minusDays(4)), emptyList(), listOf(StrengthLabel("Squat", 3, reps = 5, weightKg = 100.0, rpe = 8.0)),
        )
        val proposal = StrengthPlan.compute(listOf(past), StrengthPlan.Context(today)).proposals.single()
        val s = GymSession.start(proposal, StrengthRecords.compute(listOf(past)), today, t0)
        val e = s.exercise!!
        assertEquals(List(3) { SetDone(5, 102.5) }, e.targets)
        assertEquals(116.67, e.bestE1rm, 0.01)
        assertEquals("2026-12-19", e.lastDate)
        assertEquals(listOf(40.0, 82.5), e.warmup.map { it.kg })
        assertEquals(listOf(StrengthEntry.Row("Squat", 5, 102.5, 8.0)), s.log(5, 102.5, t0).rate(8.0).rows())
    }
}
