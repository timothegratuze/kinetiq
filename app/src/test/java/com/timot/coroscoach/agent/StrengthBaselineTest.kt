package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Séances enchaînées sur plusieurs semaines, comme à la salle : proposition, séries notées, enregistrement, puis la
 * proposition suivante. Une séance allégée, coupée ou incomplète ne doit jamais appauvrir les suivantes.
 */
class StrengthBaselineTest {
    /** Lundi. */
    private val start = LocalDate.of(2026, 9, 28)

    /** Une salle sans base ni écran : mêmes fonctions que l'app, dans le même ordre. */
    private inner class Gym {
        val sessions = mutableListOf<StrengthSessionEntity>()
        var programs = listOf<StrengthProgram>()
        var races = listOf<RaceEntity>()
        var statuses = listOf<AthleteStatusEntity>()
        var steps = mapOf<String, Double>()
        private val weeks = mutableMapOf<String, FrameWeekEntity>()

        /** Semaine [n] (0 : la première) de la charpente. */
        fun week(n: Int, phase: String = "BASE", deload: Boolean = false) = apply {
            val monday = start.plusWeeks(n.toLong()).toString()
            weeks[monday] = FrameWeekEntity(1, monday, phase, deload, 40.0, 90, "THRESHOLD", "")
        }

        private fun known(day: LocalDate) = StrengthBaseline.Known(day, StrengthBaseline.Past(weeks, statuses), programs, steps)

        fun plan(day: LocalDate): StrengthPlan.Day {
            val status = statuses.lastOrNull { it.startDate <= day.toString() && (it.endDate == null || it.endDate!! >= day.toString()) }
            return StrengthPlan.compute(
                sessions,
                StrengthPlan.Context(
                    day, weeks[PlanRules.monday(day).toString()], races.filter { it.date >= day.toString() },
                    guidance = status?.let { AthleteStatus.guidance(it, day) }, known = known(day),
                ),
            )
        }

        fun records(day: LocalDate) = StrengthRecords.compute(sessions, known(day))

        fun begin(day: LocalDate, title: String? = null): GymSession {
            val plan = plan(day)
            val proposal = plan.proposals.first { title == null || it.title == title }
            return GymSession.start(proposal, records(day), day, 0L).copy(mode = plan.mode, legsOff = plan.legsOff)
        }

        fun save(day: LocalDate, s: GymSession, extra: List<StrengthEntry.Row> = emptyList()) {
            sessions += StrengthParser.summarize(StrengthEntry.placeholder("s${sessions.size}", day), emptyList(), StrengthEntry.labels(extra + s.rows()))
            s.programToKeep()?.let { p ->
                val stored = if (p.id == 0L) p.copy(id = programs.size + 1L) else p
                programs = programs.filter { it.id != stored.id } + stored
            }
        }

        /** Séance faite comme proposée, la dernière série de chaque exercice à [rpe]. */
        fun train(day: LocalDate, rpe: Double? = 8.0, title: String? = null): GymSession {
            val done = all(begin(day, title), rpe)
            save(day, done)
            return done
        }

        fun squat(day: LocalDate): List<Pair<Int, Double>> = plan(day).proposals.first().items.first { it.name == "Squat" }.sets.map { it.reps to it.kg }
    }

    private fun all(s: GymSession, rpe: Double? = 8.0): GymSession = s.copy(
        exercises = s.exercises.map { e -> e.copy(done = e.targets.mapIndexed { i, t -> t.copy(rpe = rpe.takeIf { i == e.targets.lastIndex }) }) },
        lastExercise = 0,
    )

    private fun label(name: String, sets: Int, reps: Int, kg: Double, rpe: Double? = 8.0) = StrengthLabel(name, sets, reps = reps, weightKg = kg, rpe = rpe)

    private fun day(week: Int, of: Int = 1) = start.plusWeeks(week.toLong()).plusDays(of.toLong())

    /** Première séance de jambes saisie avant que l'app ne connaisse une séance type. */
    private fun gym() = Gym().apply {
        sessions += StrengthParser.summarize(
            StrengthEntry.placeholder("avant", day(0)), emptyList(),
            listOf(label("Squat", 4, 5, 100.0), label("Fentes", 3, 8, 40.0), label("Mollets", 3, 12, 60.0)),
        )
    }

    private val full = List(4) { 5 }

    @Test
    fun `douze semaines avec une recup sur quatre - la charge monte, les series restent`() {
        val gym = gym()
        (0..11).forEach { gym.week(it, deload = it % 4 == 3) }
        val squat = (1..11).map { w -> gym.train(day(w)).exercises.first { it.name == "Squat" }.targets }
        val normal = squat.filterIndexed { i, _ -> (i + 1) % 4 != 3 }
        assertEquals(listOf(102.5, 105.0, 107.5, 110.0, 112.5, 115.0, 117.5, 120.0), normal.map { it.first().kg })
        assertTrue(normal.toString(), normal.all { sets -> sets.map { it.reps } == full })
        // Semaines de récup : la dernière séance normale allégée, moitié moins de séries.
        val light = squat.filterIndexed { i, _ -> (i + 1) % 4 == 3 }
        assertEquals(listOf(listOf(92.5, 92.5), listOf(97.5, 97.5), listOf(105.0, 105.0)), light.map { sets -> sets.map { it.kg } })
        assertEquals(listOf(4, 3, 3), gym.programs.single().exercises.map { it.sets })
    }

    /**
     * Saisons au hasard : séances coupées, exercices sautés, charges baissées, RPE oubliés, pauses, semaines de récup et
     * d'affûtage. Quoi qu'il arrive : tous les exercices voulus, le nombre de séries voulu, et jamais une charge plus
     * haute d'un pas que ce qui a déjà été fait.
     */
    @Test
    fun `saisons au hasard - la seance type survit a tout, la charge ne bondit jamais`() {
        repeat(80) { seed ->
            val random = kotlin.random.Random(seed)
            val gym = gym()
            var phase = "BASE"
            (0..59).forEach { w ->
                if (random.nextInt(8) == 0) phase = listOf("BASE", "SPECIFIC", "TAPER", "RECOVERY").random(random)
                gym.week(w, phase, deload = random.nextInt(4) == 0)
            }
            gym.train(day(1))
            val wanted = gym.programs.single().exercises
            val best = mutableMapOf<String, Double>()
            fun learn() = gym.records(day(59)).forEach { best[it.name] = it.heaviest!!.kg }
            learn()
            val log = StringBuilder("graine $seed")
            var date = day(1)
            while (date < day(50)) {
                date = date.plusDays(if (random.nextInt(15) == 0) random.nextLong(22, 45) else random.nextLong(3, 9))
                val plan = gym.plan(date)
                val items = plan.proposals.single().items
                log.append("\n$date ${plan.mode} ").append(items.joinToString { i -> "${i.name} ${i.sets.map { "${it.reps}x${it.kg}" }} ${i.note.orEmpty()}" })
                assertEquals(log.toString(), wanted.map { it.name }, items.map { it.name })
                val records = gym.records(date)
                items.forEachIndexed { i, item ->
                    val added = GymSession.free(date, 0L).copy(mode = plan.mode).add(item.name, records).exercise!!
                    assertEquals("$log\n${item.name}, ajouté en salle", item.sets, added.targets)
                    assertEquals("$log\n${item.name}", item.usual, added.usual)
                    val lightened = plan.mode != StrengthPlan.Mode.NORMAL || item.note.orEmpty().startsWith("Reprise")
                    assertEquals("$log\n${item.name}", if (lightened) (wanted[i].sets + 1) / 2 else wanted[i].sets, item.sets.size)
                    val top = item.sets.maxOf { it.kg }
                    assertTrue("$log\n${item.name} $top", top > 0 && top <= best.getValue(item.name) + StrengthRecords.INCREMENT_KG)
                    assertTrue("$log\n${item.name}", item.sets.all { it.reps in 1..16 })
                }
                // Ce que l'athlète en fait.
                var s = gym.begin(date)
                val less = if (random.nextInt(12) == 0) 0.8 else 1.0
                val stop = if (random.nextInt(6) == 0) random.nextInt(1, 6) else 99
                s.exercises.forEachIndexed { i, e ->
                    if (random.nextInt(10) == 0) {
                        s = s.close(i)
                    } else {
                        e.targets.forEachIndexed { j, t ->
                            if (s.setsDone < stop) {
                                s = s.select(i).log((t.reps - random.nextInt(8) / 7).coerceAtLeast(1), StrengthPlan.rounded(t.kg * less), 0L)
                                if (random.nextInt(3) > 0 || j == e.targets.lastIndex && random.nextBoolean()) s = s.rate(random.nextInt(12, 21) / 2.0)
                            }
                        }
                    }
                }
                if (s.setsDone > 0) gym.save(date, s)
                assertEquals(log.toString(), wanted, gym.programs.single().exercises)
                learn()
            }
        }
    }

    @Test
    fun `deux seances la meme semaine de recup - la seconde n'allege pas la premiere`() {
        val gym = gym().week(0).week(1, deload = true).week(2)
        gym.train(day(1, 0), rpe = 6.0)
        assertEquals(List(2) { 5 to 87.5 }, gym.squat(day(1, 3)))
        gym.train(day(1, 3), rpe = 6.0)
        assertEquals(List(4) { 5 to 102.5 }, gym.squat(day(2)))
    }

    @Test
    fun `affutage, course puis recuperation - la seance entiere revient, jambes comprises`() {
        val gym = gym().week(0).week(1, "TAPER").week(2, "TAPER").week(3, "RECOVERY").week(4)
        gym.races = listOf(RaceEntity(name = "Semi", date = day(2, 6).toString(), priority = "A"))
        assertEquals(List(2) { 5 to 100.0 }, gym.train(day(1)).exercises.first().targets.map { it.reps to it.kg })
        // À cinq jours de la course, plus de jambes : la séance n'a plus rien d'autre.
        assertEquals(emptyList<StrengthPlan.Proposal>(), gym.plan(day(2, 1)).proposals)
        assertEquals(List(2) { 5 to 87.5 }, gym.train(day(3)).exercises.first().targets.map { it.reps to it.kg })
        // Charge tenue 20 jours plus tôt, en affûtage : la progression reprend où elle en était.
        val back = gym.plan(day(3, 6)).proposals.single()
        assertEquals(listOf("Squat", "Fentes", "Mollets"), back.items.map { it.name })
    }

    @Test
    fun `seance coupee apres une serie - la fois d'apres, tout est a refaire a la meme charge`() {
        val gym = gym()
        gym.save(day(1), gym.begin(day(1)).log(5, 102.5, 0L))
        val next = gym.plan(day(2)).proposals.single()
        assertEquals(listOf("Squat", "Fentes", "Mollets"), next.items.map { it.name })
        assertEquals(List(4) { 5 to 102.5 }, next.items.first().sets.map { it.reps to it.kg })
        assertEquals(listOf(4, 3, 3), next.items.map { it.count })
    }

    @Test
    fun `series manquantes - toutes les series d'abord, a la meme charge`() {
        val gym = gym()
        gym.save(day(1), gym.begin(day(1)).log(5, 102.5, 0L).log(5, 102.5, 0L).log(5, 102.5, 0L))
        val short = gym.plan(day(2)).proposals.single().items.first()
        assertEquals(List(4) { 5 to 102.5 }, short.sets.map { it.reps to it.kg })
        assertEquals("3 séries sur 4 le 6 oct. : même charge, toutes les séries d'abord.", short.note)
    }

    @Test
    fun `mauvais jour - la charge d'avant revient, une baisse confirmee est suivie`() {
        val gym = gym()
        fun easy(d: LocalDate, kg: Double, reps: Int = 5) = gym.save(d, (1..4).fold(gym.begin(d)) { s, _ -> s.log(reps, kg, 0L) })
        easy(day(1), 80.0)
        val again = gym.plan(day(2)).proposals.single().items.first()
        assertEquals(List(4) { 5 to 100.0 }, again.sets.map { it.reps to it.kg })
        assertEquals("5 × 80 kg le 6 oct. : ta charge d'avant est reproposée. Si tu baisses encore, l'app te suivra.", again.note)
        // Une semaine de récup entre les deux ne remet pas le compte à zéro, une séance réussie si.
        gym.week(2, deload = true)
        gym.train(day(2), rpe = 6.0)
        easy(day(3), 80.0)
        assertEquals(6 to 80.0, gym.squat(day(4)).first())
        gym.train(day(4))
        easy(day(5), 60.0)
        gym.train(day(6))
        easy(day(7), 60.0)
        assertTrue(gym.squat(day(8)).toString(), gym.squat(day(8)).first().second >= 80.0)
        // Moins lourd mais plus long, au même 1RM estimé : un autre format, suivi tout de suite.
        gym.train(day(8))
        easy(day(9), 70.0, reps = 12)
        assertEquals(70.0, gym.squat(day(10)).first().second, 0.0)
    }

    /**
     * Un an d'un athlète régulier : récup une semaine sur quatre, affûtage, course et récupération toutes les 12
     * semaines, un mauvais jour sur douze, RPE oublié une fois sur trois. La charge ne doit pas s'éroder.
     */
    @Test
    fun `un an d'entrainement - la charge finit plus haut qu'elle n'a commence`() {
        repeat(40) { seed ->
            val random = kotlin.random.Random(seed)
            val gym = gym()
            (0..52).forEach { w ->
                val inCycle = w % 12
                gym.week(w, phase = when (inCycle) { 9, 10 -> "TAPER"; 11 -> "RECOVERY"; else -> "BASE" }, deload = inCycle == 3 || inCycle == 7)
            }
            val loads = mutableListOf<Double>()
            // Deux mauvais jours normaux de suite seraient suivis : c'est voulu, testé plus haut, et pas le sujet ici.
            var lastBad = false
            (1..51).forEach { w ->
                val normal = gym.plan(day(w)).mode == StrengthPlan.Mode.NORMAL
                val bad = random.nextInt(12) == 0 && !lastBad
                if (normal) lastBad = bad
                var s = gym.begin(day(w))
                s.exercises.forEachIndexed { i, e -> e.targets.forEach { t -> s = s.select(i).log(t.reps, if (bad) StrengthPlan.rounded(t.kg * 0.8) else t.kg, 0L) }
                    if (random.nextInt(3) > 0) s = s.rate(random.nextInt(14, 19) / 2.0) }
                gym.save(day(w), s)
                val squat = s.exercises.first().targets
                if (normal && !bad) loads += squat.maxOf { it.kg }
                // Un exercice en 5 le reste : au plus une ou deux répétitions gagnées avant que la charge monte.
                if (normal) assertTrue("graine $seed semaine $w $squat", squat.all { it.reps in 5..7 })
            }
            assertTrue("graine $seed $loads", loads.last() >= loads.first() + 10 && loads.zipWithNext().all { (a, b) -> b >= a - 0.1 })
        }
    }

    /** Séries de [exercise] le [date] : les mêmes dans la séance [title], ajoutées en salle et dans « Mes records ». */
    private fun same(gym: Gym, date: LocalDate, exercise: String, sets: List<Pair<Int, Double>>, title: String = "Jambes") {
        val item = gym.plan(date).proposals.first { it.title == title }.items.first { it.name == exercise }
        assertEquals("séance proposée", sets, item.sets.map { it.reps to it.kg })
        assertEquals("ajouté en salle", sets, GymSession.free(date, 0L).add(exercise, gym.records(date)).exercise!!.targets.map { it.reps to it.kg })
        val target = gym.records(date).first { it.name == exercise }.target!!
        val top = sets.map { SetDone(it.first, it.second) }.maxWith(StrengthBaseline.LEVEL)
        assertTrue("records : $target", target.startsWith(StrengthRecords.setLabel(top.reps, top.kg)))
    }

    private fun GymSession.repeat(n: Int, reps: Int, kg: Double) = (1..n).fold(this) { s, _ -> s.log(reps, kg, 0L) }

    @Test
    fun `exercice fait aussi en seance libre - une seule progression, la meme partout`() {
        val gym = gym()
        gym.train(day(1))
        val free = GymSession.free(day(1, 4), 0L).add("Squat", gym.records(day(1, 4)))
        gym.save(day(1, 4), free.repeat(4, 5, 105.0).rate(8.0).add("Développé couché", emptyList()).repeat(3, 8, 60.0))
        same(gym, day(2), "Squat", List(4) { 5 to 107.5 })
        // Technique légère en séries longues : un autre format, la séance type continue sans en tenir compte.
        gym.train(day(2))
        gym.save(day(2, 4), GymSession.free(day(2, 4), 0L).add("Squat", emptyList()).repeat(3, 10, 70.0).rate(7.0).add("Tractions", emptyList()).repeat(3, 8, 0.0))
        same(gym, day(3), "Squat", List(4) { 5 to 110.0 })
        // Même format mais plus léger, deux fois de suite et avec d'autres exercices : la séance type continue sa progression.
        listOf("Rowing barre" to 100.0, "Curl" to 90.0).forEachIndexed { i, (other, kg) ->
            gym.save(day(2, 5 + i), GymSession.free(day(2, 5 + i), 0L).add("Squat", emptyList()).repeat(4, 5, kg).rate(7.0).add(other, emptyList()).repeat(3, 8, 20.0))
        }
        same(gym, day(3), "Squat", List(4) { 5 to 110.0 })
        // Séance libre ratée à la charge du moment : la suivante ne monte pas.
        gym.train(day(3))
        gym.save(day(3, 4), listOf(5, 5, 4, 4).fold(GymSession.free(day(3, 4), 0L).add("Squat", emptyList())) { s, r -> s.log(r, 112.5, 0L) }.rate(9.5).add("Dips", emptyList()).repeat(3, 8, 0.0))
        same(gym, day(4), "Squat", listOf(5 to 112.5, 5 to 112.5, 5 to 112.5, 4 to 112.5))
        // Plus lourd et plus court ailleurs : la charge compte, la séance type reste en 5.
        gym.train(day(4))
        gym.save(day(4, 4), GymSession.free(day(4, 4), 0L).add("Squat", emptyList()).repeat(4, 4, 117.5).rate(8.0).add("Leg curl", emptyList()).repeat(3, 10, 40.0))
        same(gym, day(5), "Squat", List(4) { 5 to 117.5 })
    }

    /** Séances libres mêlées aux séances types, formats au hasard : une seule cible par exercice, et jamais de bond de charge. */
    @Test
    fun `saisons avec seances libres au hasard - la seance type garde son format et sa cible est la meme partout`() {
        repeat(40) { seed ->
            val random = kotlin.random.Random(seed)
            val gym = gym()
            gym.train(day(1))
            var date = day(1)
            val log = StringBuilder("graine $seed")
            repeat(40) {
                date = date.plusDays(random.nextLong(2, 6))
                val best = gym.records(date).first { it.name == "Squat" }.heaviest!!.kg
                val item = gym.plan(date).proposals.first { it.title == "Jambes" }.items.first()
                log.append("\n$date ${item.sets.map { "${it.reps}x${it.kg}" }} ${item.note.orEmpty()}")
                assertEquals(log.toString(), 4, item.sets.size)
                assertTrue(log.toString(), item.sets.all { it.kg <= best + StrengthRecords.INCREMENT_KG && it.reps in 1..8 })
                // Une séance libre qui revient à l'identique devient une séance type déduite, avec sa propre suite : pas comparée ici.
                val alone = gym.records(date).first { it.name == "Squat" }.tracks.singleOrNull()
                if (alone != null) same(gym, date, "Squat", item.sets.map { it.reps to it.kg })
                if (random.nextInt(3) > 0) {
                    gym.train(date, rpe = random.nextInt(14, 20) / 2.0, title = "Jambes")
                } else {
                    val kg = item.sets.maxOf { it.kg }
                    val (reps, load) = listOf(5 to kg, 5 to kg, 10 to StrengthPlan.rounded(kg * 0.7), 3 to kg + 5, 5 to StrengthPlan.rounded(kg * 0.85)).random(random)
                    val other = listOf("Tractions", "Dips", "Développé couché", "Rowing barre", "Leg curl").random(random)
                    log.append("\n$date libre $reps x $load")
                    gym.save(date, GymSession.free(date, 0L).add("Squat", emptyList()).repeat(3, reps, load).rate(random.nextInt(14, 20) / 2.0).add(other, emptyList()).repeat(3, 10, 20.0))
                }
            }
            assertEquals(log.toString(), listOf(4, 3, 3), gym.programs.single().exercises.map { it.sets })
        }
    }

    @Test
    fun `seance coupee, aucune seance type enregistree - la meme cible partout`() {
        val gym = Gym()
        fun done(d: LocalDate, vararg labels: StrengthLabel) { gym.sessions += StrengthParser.summarize(StrengthEntry.placeholder("$d", d), emptyList(), labels.toList()) }
        done(day(0), label("Squat", 4, 5, 100.0), label("Fentes", 3, 8, 40.0))
        done(day(1), label("Squat", 2, 5, 100.0))
        same(gym, day(2), "Squat", List(4) { 5 to 100.0 })
    }

    @Test
    fun `nombre de series change par l'athlete - le bilan ne propose pas de revenir en arriere`() {
        val gym = gym()
        gym.train(day(1))
        fun squats(n: Int) { gym.programs = gym.programs.map { p -> p.copy(exercises = p.exercises.map { if (it.name == "Squat") it.copy(sets = n) else it }) } }
        squats(3)
        val fewer = all(gym.begin(day(2)))
        assertEquals(3, fewer.exercises.first().done.size)
        assertEquals(emptyList<String>(), fewer.changes().map { it.label })
        gym.save(day(2), fewer)
        // Une série de plus, pas gardée dans la séance type, puis une séance comme prévu.
        val extra = all(gym.begin(day(3))).let { s -> s.select(0).log(5, 107.5, 0L) }
        assertEquals(listOf("Squat : 4 séries au lieu de 3"), extra.changes().map { it.label })
        gym.save(day(3), extra)
        assertEquals(emptyList<String>(), all(gym.begin(day(4))).changes().map { it.label })
        // Séance libre gardée : trois séries faites, trois gardées.
        val kept = GymSession.free(day(4), 0L, keep = true).add("Squat", gym.records(day(4))).repeat(3, 5, 107.5)
        assertEquals(listOf(ProgramExercise("Squat", 3)), kept.programToKeep()!!.exercises)
        // Semaine de récup : l'app a retiré des séries, ce n'est toujours pas un choix, même dans une séance libre gardée.
        gym.week(5, deload = true)
        assertEquals(2, all(gym.begin(day(5))).exercises.first().done.size)
        assertEquals(emptyList<String>(), all(gym.begin(day(5))).changes().map { it.label })
        val light = GymSession.free(day(5), 0L, keep = true).copy(mode = StrengthPlan.Mode.LIGHT).add("Squat", gym.records(day(5)))
        assertEquals(2, light.exercise!!.planned)
        assertEquals(listOf(ProgramExercise("Squat", 3)), light.repeat(2, 5, 95.0).programToKeep()!!.exercises)
    }

    @Test
    fun `mauvais jour en repetitions - les series reviennent en trois seances faciles, pas en deux mois`() {
        listOf(listOf(5, 4, 3, 3), listOf(3, 3, 3, 3)).forEach { reps ->
            val gym = gym()
            gym.save(day(1), reps.fold(gym.begin(day(1))) { s, r -> s.log(r, 102.5, 0L) }.rate(9.5))
            val sets = (2..5).map { w -> gym.train(day(w)).exercises.first().targets }
            assertEquals("$reps $sets", full, sets[2].map { it.reps })
            assertEquals("$reps $sets", 102.5, sets[2].maxOf { it.kg }, 0.0)
            assertEquals("$reps $sets", List(4) { 5 to 105.0 }, sets[3].map { it.reps to it.kg })
        }
    }

    @Test
    fun `exercice saute, machine remplacee, gainage du matin - la seance type ne change pas`() {
        val gym = gym()
        gym.train(day(1))
        val skipped = all(gym.begin(day(2)).close(1).let { s -> s.copy(exercises = s.exercises.map { if (it.closed) it.copy(targets = emptyList()) else it }) })
        gym.save(day(2), skipped, extra = List(3) { StrengthEntry.Row("Gainage", 40, 0.0) } + List(3) { StrengthEntry.Row("Relevés de jambes", 12, 0.0) })
        assertEquals(listOf("Squat", "Fentes", "Mollets"), gym.plan(day(3)).proposals.single().items.map { it.name })
        val swapped = gym.begin(day(3)).select(0).replace(0, "Presse à cuisses", gym.records(day(3)))
        assertEquals(listOf("Presse à cuisses", "Fentes", "Mollets"), swapped.exercises.map { it.name })
        gym.save(day(3), (1..4).fold(swapped) { s, _ -> s.log(10, 150.0, 0L) })
        assertEquals(listOf("Squat", "Fentes", "Mollets"), gym.plan(day(4)).proposals.first().items.map { it.name })
    }

    @Test
    fun `seance type changee petit a petit - l'ancienne version ne revient pas`() {
        val gym = gym()
        (1..3).forEach { gym.train(day(it)) }
        // Deux exercices sur trois changés dans l'éditeur.
        gym.programs = gym.programs.map { p -> p.copy(exercises = listOf(ProgramExercise("Squat", 4), ProgramExercise("Leg curl", 3), ProgramExercise("Abducteurs", 3))) }
        val after = gym.plan(day(4)).proposals
        assertEquals(listOf("Jambes"), after.map { it.title })
        assertEquals(day(3), after.single().lastDate)
        assertEquals(List(4) { 5 to 110.0 }, after.single().items.first().sets.map { it.reps to it.kg })
    }

    @Test
    fun `deux machines occupees - la seance suivie compte quand meme comme faite`() {
        val gym = gym()
        gym.train(day(1))
        gym.programs += StrengthProgram(9, "Haut du corps", listOf(ProgramExercise("Développé couché", 4), ProgramExercise("Tractions", 3)))
        gym.sessions += StrengthParser.summarize(StrengthEntry.placeholder("haut", day(1, 3)), emptyList(), listOf(label("Développé couché", 4, 6, 70.0), label("Tractions", 3, 8, 0.0)))
        val busy = gym.begin(day(2), "Jambes").select(1).replace(1, "Presse à cuisses", emptyList()).select(2).replace(2, "Leg curl", emptyList())
        gym.save(day(2), busy.select(0).repeat(4, 5, 105.0).select(1).repeat(3, 10, 120.0).select(2).repeat(3, 12, 40.0))
        val next = gym.plan(day(2, 4)).proposals
        assertEquals(listOf("Haut du corps" to day(1, 3), "Jambes" to day(2)), next.map { it.title to it.lastDate })
        assertEquals(listOf("Squat", "Fentes", "Mollets"), next.last().items.map { it.name })
    }

    @Test
    fun `trois seances le meme jour - chacune reste a sa seance type`() {
        val gym = Gym()
        val on = setOf(day(1).toString())
        gym.programs = listOf(
            StrengthProgram(1, "Force", listOf(ProgramExercise("Squat", 4), ProgramExercise("Tractions", 3)), days = on),
            StrengthProgram(2, "Volume", listOf(ProgramExercise("Développé couché", 4), ProgramExercise("Tractions", 3)), days = on),
        )
        fun did(id: String, vararg labels: StrengthLabel) { gym.sessions += StrengthParser.summarize(StrengthEntry.placeholder(id, day(1)), emptyList(), labels.toList()) }
        did("matin", label("Squat", 4, 5, 100.0), label("Tractions", 3, 5, 20.0))
        did("midi", label("Gainage", 3, 40, 0.0))
        did("soir", label("Développé couché", 4, 8, 60.0), label("Tractions", 3, 12, 0.0))
        val next = gym.plan(day(1, 3)).proposals.associateBy { it.title }
        fun pullups(title: String) = next.getValue(title).items.first { it.name == "Tractions" }.sets.map { it.reps to it.kg }
        assertEquals(listOf(6 to 20.0, 5 to 20.0, 5 to 20.0), pullups("Force"))
        assertEquals(listOf(13 to 0.0, 12 to 0.0, 12 to 0.0), pullups("Volume"))
        assertEquals(3, next.size)
    }

    @Test
    fun `changer la seance type au bilan - seuls les ecarts coches sont gardes`() {
        val gym = gym()
        gym.train(day(1))
        var s = gym.begin(day(2)).replace(1, "Presse à cuisses", emptyList()).add("Leg curl", emptyList())
        s = s.select(0).log(5, 105.0, 0L).log(5, 105.0, 0L).close(0)
        s = (1..3).fold(s.select(1)) { acc, _ -> acc.log(10, 150.0, 0L) }
        s = (1..3).fold(s.select(3)) { acc, _ -> acc.log(12, 40.0, 0L) }
        assertEquals(
            listOf("Squat : 2 séries au lieu de 4", "Presse à cuisses à la place de Fentes", "Ajouter Leg curl", "Retirer Mollets"),
            s.changes().map { it.label },
        )
        // Rien de coché : seul le jour est noté.
        assertEquals(gym.programs.single().let { it.copy(days = it.days + day(2).toString()) }, s.programToKeep())
        val chosen = s.changes().filter { it.kind == ProgramChange.Kind.REPLACE || it.kind == ProgramChange.Kind.ADD }.fold(s) { acc, c -> acc.accept(c.key, true) }
        gym.save(day(2), chosen)
        assertEquals(
            listOf(ProgramExercise("Squat", 4), ProgramExercise("Presse à cuisses", 3), ProgramExercise("Mollets", 3), ProgramExercise("Leg curl", 3)),
            gym.programs.single().exercises,
        )
    }

    @Test
    fun `arret d'un mois, reprise en seance libre - la seance type repart de la, pas de la charge d'avant`() {
        val gym = gym()
        gym.train(day(1))
        val back = GymSession.free(day(6), 0L).add("Squat", gym.records(day(6)))
        assertEquals(List(2) { 5 to 90.0 }, back.exercise!!.targets.map { it.reps to it.kg })
        gym.save(day(6), back.repeat(2, 5, 90.0).rate(6.0).add("Tractions", emptyList()).repeat(3, 8, 0.0))
        same(gym, day(6, 3), "Squat", List(4) { 5 to 90.0 })
    }

    @Test
    fun `arret d'un mois - allege, puis toutes les series a cette charge, puis la progression reprend`() {
        val gym = gym()
        gym.train(day(1))
        val back = day(6)
        val light = gym.plan(back).proposals.single().items.first()
        assertEquals(List(2) { 5 to 90.0 }, light.sets.map { it.reps to it.kg })
        assertEquals("Reprise après 35 jours : séries allégées.", light.note)
        gym.train(back, rpe = 7.0)
        val again = gym.plan(back.plusDays(4)).proposals.single().items.first()
        assertEquals(List(4) { 5 to 90.0 }, again.sets.map { it.reps to it.kg })
        assertEquals("5 × 102,5 kg pas refait depuis le 6 oct. : tu repars de ta dernière séance.", again.note)
        gym.train(back.plusDays(4))
        assertEquals(List(4) { 5 to 92.5 }, gym.squat(back.plusDays(8)))
    }

    @Test
    fun `trois semaines plus legeres sans arret - la meme charge, sans hausse, puis la progression reprend`() {
        val gym = gym().week(1, "RECOVERY").week(2, "RECOVERY").week(3, "RECOVERY")
        (1..3).forEach { gym.train(day(it), rpe = 6.0) }
        val back = gym.plan(day(4)).proposals.single().items.first()
        assertEquals(List(4) { 5 to 100.0 }, back.sets.map { it.reps to it.kg })
        assertEquals("Charge pas refaite depuis le 29 sept. : la même aujourd'hui, sans hausse.", back.note)
        gym.train(day(4))
        assertEquals(List(4) { 5 to 102.5 }, gym.squat(day(5)))
        // Plus de six semaines : on repart de la dernière séance, avec toutes les séries.
        val long = gym()
        (1..6).forEach { long.week(it, "RECOVERY") }
        (1..6).forEach { long.train(day(it), rpe = 6.0) }
        assertEquals(List(4) { 5 to 87.5 }, long.squat(day(7)))
        long.train(day(7))
        assertEquals(List(4) { 5 to 90.0 }, long.squat(day(8)))
    }

    @Test
    fun `malade puis guerie - la seance faite malade ne compte pas`() {
        val gym = gym()
        gym.statuses = listOf(AthleteStatusEntity(kind = "sick_head", startDate = day(1, 0).toString(), endDate = day(1, 4).toString()))
        assertEquals(List(2) { 5 to 87.5 }, gym.train(day(1, 3)).exercises.first().targets.map { it.reps to it.kg })
        assertEquals(List(4) { 5 to 102.5 }, gym.squat(day(2)))
    }

    @Test
    fun `seance pas refaite depuis trois semaines - toujours proposee, apres les autres et allegee`() {
        val gym = gym()
        fun upper(d: LocalDate) = StrengthParser.summarize(
            StrengthEntry.placeholder("haut-$d", d), emptyList(), listOf(label("Développé couché", 4, 6, 70.0), label("Tractions", 3, 8, 0.0)),
        )
        gym.train(day(1))
        (1..5).forEach { gym.sessions += upper(day(it, 4)) }
        val plan = gym.plan(day(6)).proposals
        assertEquals(listOf("Haut du corps", "Jambes"), plan.map { it.title })
        assertEquals(List(2) { 5 to 90.0 }, plan.last().items.first().sets.map { it.reps to it.kg })
    }

    @Test
    fun `mes records et exercice ajoute en salle - la meme cible que la seance proposee`() {
        val gym = gym().week(0).week(1, deload = true).week(2)
        gym.train(day(1), rpe = 6.0)
        val squat = gym.records(day(2)).first { it.name == "Squat" }
        assertEquals("5 × 102,5 kg (dernière fois 5 × 100 kg à RPE 8)", squat.target)
        val added = GymSession.free(day(2), 0L).add("Squat", gym.records(day(2))).exercise!!
        assertEquals(List(4) { 5 to 102.5 }, added.targets.map { it.reps to it.kg })
        assertTrue(added.later)
        // En pleine semaine de récup, la cible affichée est allégée elle aussi.
        assertEquals("5 × 87,5 kg, 2 séries : allégé cette semaine", gym.records(day(1, 4)).first { it.name == "Squat" }.target)
    }

    @Test
    fun `sans seance normale connue - la seance allegee sert de depart, avec les series voulues`() {
        val perf = StrengthBaseline.Perf(day(0), List(2) { SetDone(5, 87.5) }, StrengthPlan.Mode.LIGHT)
        val next = StrengthBaseline.today(listOf(perf), wanted = 4, step = null, today = day(1), mode = StrengthPlan.Mode.NORMAL)!!
        assertEquals(List(4) { 5 to 87.5 }, next.sets.map { it.reps to it.kg })
        assertNull(StrengthBaseline.today(emptyList(), 4, null, day(1), StrengthPlan.Mode.NORMAL))
    }

    @Test
    fun `serie en plus ou en moins - ramenee au nombre voulu sans perdre le RPE`() {
        val five = List(4) { SetDone(5, 100.0) } + SetDone(5, 100.0, 8.0)
        assertEquals(8.0, StrengthBaseline.fit(five, 4).last().rpe!!, 0.0)
        assertEquals(listOf(80.0, 100.0), StrengthBaseline.fit(listOf(SetDone(8, 60.0), SetDone(6, 80.0), SetDone(5, 100.0)), 2).map { it.kg })
        assertEquals(listOf(100.0, 100.0, 80.0, 100.0), StrengthBaseline.fit(listOf(SetDone(5, 100.0), SetDone(5, 100.0), SetDone(8, 80.0)), 4).map { it.kg })
    }
}
