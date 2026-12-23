package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Séance de muscu du jour : séances types de l'athlète, progression, semaine de la charpente, course et fraîcheur. */
class StrengthPlanTest {
    /** Mercredi. */
    private val today = LocalDate.of(2026, 12, 23)
    private var next = 0

    private fun session(daysAgo: Long, vararg labels: StrengthLabel): StrengthSessionEntity =
        StrengthParser.summarize(StrengthEntry.placeholder("s${next++}", today.minusDays(daysAgo)), emptyList(), labels.toList())

    private fun set(name: String, sets: Int, reps: Int, kg: Double, rpe: Double? = null) = StrengthLabel(name, sets, reps = reps, weightKg = kg, rpe = rpe)

    private fun legs(daysAgo: Long, kg: Double = 100.0, rpe: Double? = 8.0) =
        session(daysAgo, set("Squat", 4, 5, kg, rpe), set("Fentes", 3, 8, 40.0, 8.0), set("Mollets", 3, 12, 60.0, 8.0))

    private fun upper(daysAgo: Long) =
        session(daysAgo, set("Développé couché", 4, 6, 70.0, 8.0), set("Tractions", 3, 8, 0.0), set("Élévations latérales", 3, 12, 8.0, 8.0))

    private fun ctx(week: FrameWeekEntity? = null, races: List<RaceEntity> = emptyList(), tomorrow: List<String> = emptyList(), todayWorkouts: List<String> = emptyList()) =
        StrengthPlan.Context(today, week, races, todayWorkouts = todayWorkouts, tomorrowWorkouts = tomorrow)

    private fun week(phase: String = "BASE", deload: Boolean = false) =
        FrameWeekEntity(1, "2026-12-21", phase, deload, 40.0, 90, "THRESHOLD", "")

    private fun sets(item: StrengthPlan.Item) = item.sets.map { it.reps to it.kg }

    @Test
    fun `alternance - la seance type la moins recente est proposee, l'autre reste au choix`() {
        val day = StrengthPlan.compute(listOf(legs(12), upper(9), legs(5), upper(2)), ctx())
        assertEquals(listOf("Jambes", "Haut du corps"), day.proposals.map { it.title })
        val squat = day.proposals.first().items.first()
        assertEquals("Squat", squat.name)
        // RPE 8 : 2,5 kg de plus sur les quatre séries.
        assertEquals(List(4) { 5 to 102.5 }, sets(squat))
        assertEquals(today.minusDays(5), squat.lastDate)
        assertEquals(1, day.doneThisWeek)
        assertEquals(StrengthTarget.RUN_DEFAULT, day.target)
    }

    @Test
    fun `seance faite une seule fois - passe apres celles qui reviennent`() {
        val once = session(14, set("Presse à cuisses", 3, 10, 120.0))
        val day = StrengthPlan.compute(listOf(once, upper(9), upper(2)), ctx())
        assertEquals("Haut du corps", day.proposals.first().title)
        assertEquals(2, day.proposals.size)
    }

    @Test
    fun `sans seance detaillee - rien n'est invente`() {
        val free = StrengthSessionEntity("libre", today.minusDays(3).toString(), 4000.0, 15, 120, 0)
        assertEquals(emptyList<StrengthPlan.Proposal>(), StrengthPlan.compute(listOf(free), ctx()).proposals)
        assertEquals(emptyList<StrengthPlan.Proposal>(), StrengthPlan.compute(emptyList(), ctx()).proposals)
    }

    @Test
    fun `semaine de recup - charge baissee de 10 a 15 pour cent et moitie moins de series`() {
        val day = StrengthPlan.compute(listOf(legs(5)), ctx(week(deload = true)))
        val squat = day.proposals.single().items.first()
        assertEquals(List(2) { 5 to 87.5 }, sets(squat))
        assertTrue(day.notes.any { it.startsWith("Semaine de récup : charges −10 à −15 %") })
        assertEquals(1, day.target)
    }

    @Test
    fun `affutage - memes charges, moitie moins de series`() {
        val day = StrengthPlan.compute(listOf(legs(5)), ctx(week(phase = "TAPER")))
        assertEquals(List(2) { 5 to 100.0 }, sets(day.proposals.single().items.first()))
        assertTrue(day.notes.toString(), day.notes.contains("Affûtage : mêmes charges, moitié moins de séries."))
        assertEquals(StrengthPlan.Mode.MAINTAIN, day.mode)
        assertNull(day.legsOff)
    }

    @Test
    fun `affutage avec des charges etagees - moitie des series, les plus lourdes`() {
        val ramp = session(5, set("Squat", 1, 8, 60.0), set("Squat", 1, 6, 80.0), set("Squat", 1, 5, 90.0), set("Squat", 1, 4, 100.0, 8.0))
        val item = StrengthPlan.compute(listOf(ramp), ctx(week(phase = "TAPER"))).proposals.single().items.single()
        assertEquals(listOf(5 to 90.0, 4 to 100.0), sets(item))
        // Dégressives : les premières, plus lourdes, restent.
        val drop = session(5, set("Presse à cuisses", 1, 8, 120.0, 9.0), set("Presse à cuisses", 1, 10, 100.0), set("Presse à cuisses", 1, 12, 80.0))
        assertEquals(listOf(8 to 120.0, 10 to 100.0), sets(StrengthPlan.compute(listOf(drop), ctx(week(phase = "TAPER"))).proposals.single().items.single()))
    }

    @Test
    fun `course A dans 5 jours - jambes retirees, la seance du haut reste`() {
        val race = RaceEntity(name = "Semi de Nice", date = today.plusDays(5).toString(), priority = "A")
        val full = session(6, set("Squat", 4, 5, 100.0, 8.0), set("Développé couché", 4, 6, 70.0, 8.0))
        val day = StrengthPlan.compute(listOf(full, legs(3)), ctx(races = listOf(race)))
        val only = day.proposals.single()
        assertEquals(listOf("Développé couché"), only.items.map { it.name })
        assertTrue(only.notes.toString(), only.notes.single().contains("Squat") && only.notes.single().contains("course A « Semi de Nice » dans 5 jours"))
        assertEquals("course A « Semi de Nice » dans 5 jours", day.legsOff)
        // À J-6, la muscu jambes reste permise, comme dans le correcteur du plan.
        val later = race.copy(date = today.plusDays(6).toString())
        assertEquals(2, StrengthPlan.compute(listOf(full, legs(3)), ctx(races = listOf(later))).proposals.size)
        // Course C : aucune règle.
        assertEquals(2, StrengthPlan.compute(listOf(full, legs(3)), ctx(races = listOf(race.copy(priority = "C")))).proposals.size)
    }

    @Test
    fun `apres une semaine de recup - la seance normale revient entiere`() {
        val normal = session(14, set("Squat", 4, 5, 100.0, 8.0), set("Presse à cuisses", 3, 10, 120.0, 8.0))
        val light = session(7, set("Squat", 2, 5, 87.5, 6.0), set("Presse à cuisses", 2, 10, 105.0, 6.0))
        val recup = StrengthBaseline.Past(mapOf("2026-12-14" to week(deload = true).copy(weekStart = "2026-12-14")))
        val back = StrengthPlan.compute(listOf(normal, light), ctx(week()).copy(known = StrengthBaseline.Known(today, recup))).proposals.single()
        assertEquals(List(4) { 5 to 102.5 }, sets(back.items.first()))
        assertTrue(back.items.first().later)
        assertEquals(today.minusDays(14), back.items.first().lastDate)
        assertEquals(today.minusDays(7), back.lastDate)
    }

    @Test
    fun `repetition de plus sur la derniere serie - toutes les series montent, pas elle seule`() {
        val last = listOf(5, 5, 5, 6).mapIndexed { i, r -> SetDone(r, 100.0, 8.0.takeIf { i == 3 }) }
        assertEquals(List(4) { 5 to 102.5 }, StrengthRecords.next(last, base = 5)!!.sets.map { it.reps to it.kg })
        // La montée en charge, plus légère, ne bouge pas.
        val ramp = listOf(SetDone(5, 60.0), SetDone(5, 80.0), SetDone(5, 100.0), SetDone(6, 100.0, 8.0))
        assertEquals(listOf(60.0, 80.0, 102.5, 102.5), StrengthRecords.next(ramp, base = 5)!!.sets.map { it.kg })
    }

    private fun known(vararg programs: StrengthProgram, steps: Map<String, Double> = emptyMap()) =
        StrengthBaseline.Known(today, programs = programs.toList(), steps = steps)

    @Test
    fun `seance type enregistree - son nom, son ordre et ses series, meme jamais faite`() {
        val mine = StrengthProgram(4, "Jambes du mardi", listOf(ProgramExercise("Mollets", 2), ProgramExercise("Squat", 5), ProgramExercise("Hip thrust", 3)))
        val new = StrengthProgram(5, "Tirage", listOf(ProgramExercise("Rowing barre", 4)))
        val day = StrengthPlan.compute(listOf(legs(5), upper(2)), ctx().copy(known = known(mine, new)))
        // Jamais faite : l'athlète vient de la créer, elle passe devant. Celle déduite de l'historique reste au choix.
        assertEquals(listOf("Tirage", "Jambes du mardi", "Haut du corps"), day.proposals.map { it.title })
        val row = day.proposals.first()
        assertNull(row.lastDate)
        assertEquals(emptyList<SetDone>(), row.items.single().sets)
        assertEquals(4, row.items.single().count)
        val legs = day.proposals[1]
        assertEquals(listOf("Mollets", "Squat", "Hip thrust"), legs.items.map { it.name })
        // Quatre séries la dernière fois, cinq voulues : même charge, avec la cinquième.
        assertEquals(List(5) { 5 to 100.0 }, sets(legs.items[1]))
        assertEquals(List(2) { 12 }, legs.items[0].last.take(2).map { it.reps })
        assertEquals(2, legs.items[0].sets.size)
        assertEquals(emptyList<SetDone>(), legs.items[2].sets)
    }

    @Test
    fun `petite seance type - n'absorbe pas les seances qui la contiennent`() {
        val pull = StrengthProgram(4, "Tirage", listOf(ProgramExercise("Tractions", 3)))
        val day = StrengthPlan.compute(listOf(legs(12), upper(9), legs(5), upper(2)), ctx().copy(known = known(pull)))
        assertEquals(listOf("Tirage", "Jambes", "Haut du corps"), day.proposals.map { it.title })
        // Pas encore faite en tant que telle, mais l'exercice est connu : ses répétitions suivent la dernière fois.
        assertNull(day.proposals.first().lastDate)
        assertEquals(listOf(9, 8, 8), day.proposals.first().items.single().sets.map { it.reps })
    }

    @Test
    fun `grande seance type creee a la main - les habitudes qu'elle reunit restent proposees`() {
        val full = StrengthProgram(
            4, "Corps entier",
            listOf("Squat", "Fentes", "Mollets", "Développé couché", "Tractions", "Élévations latérales").map { ProgramExercise(it, 3) }, since = today.toString(),
        )
        val day = StrengthPlan.compute(listOf(legs(12), upper(9), legs(5), upper(2)), ctx().copy(known = known(full)))
        assertEquals(listOf("Corps entier" to null, "Jambes" to today.minusDays(5), "Haut du corps" to today.minusDays(2)), day.proposals.map { it.title to it.lastDate })
        // La même que l'habitude : elle la remplace, pas de doublon.
        val same = StrengthProgram(4, "Mes jambes", listOf(ProgramExercise("Mollets", 3), ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3)), since = today.toString())
        assertEquals(listOf("Mes jambes", "Haut du corps"), StrengthPlan.compute(listOf(legs(12), upper(9), legs(5), upper(2)), ctx().copy(known = known(same))).proposals.map { it.title })
    }

    @Test
    fun `gainage - ajoute a une seance ou fait seul, il ne change pas la seance dont il s'agit`() {
        val core = arrayOf(set("Gainage", 3, 40, 0.0), set("Planche latérale", 3, 30, 0.0), set("Relevés de jambes", 3, 12, 0.0), set("Abdos", 3, 15, 0.0))
        val mine = StrengthProgram(1, "Jambes", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3), ProgramExercise("Mollets", 3), ProgramExercise("Gainage", 3)))
        val abs = StrengthProgram(2, "Abdos", listOf(ProgramExercise("Gainage", 3), ProgramExercise("Relevés de jambes", 3)))
        val both = session(6, set("Squat", 4, 5, 100.0, 8.0), set("Fentes", 3, 8, 40.0, 8.0), set("Mollets", 3, 12, 60.0, 8.0), *core)
        val alone = session(1, *core)
        val last = StrengthPlan.compute(listOf(both, upper(3), alone), ctx().copy(known = known(mine, abs))).proposals.associate { it.title to it.lastDate }
        assertEquals(mapOf("Jambes" to today.minusDays(6), "Haut du corps" to today.minusDays(3), "Abdos" to today.minusDays(1)), last)
        // Séance coupée après le squat, gainage fait le matin : toujours la même séance type.
        val cut = session(1, set("Squat", 2, 5, 100.0), *core)
        assertEquals(listOf("Jambes" to today.minusDays(1)), StrengthPlan.compute(listOf(both, cut), ctx().copy(known = known(mine))).proposals.map { it.title to it.lastDate })
    }

    @Test
    fun `seance type retiree puis recreee - une seance faite ensuite compte pour la nouvelle`() {
        val list = listOf(ProgramExercise("Développé couché", 4), ProgramExercise("Tractions", 3), ProgramExercise("Élévations latérales", 3))
        val gone = StrengthProgram(1, "Haut", list, archived = true, since = today.minusDays(20).toString())
        val mine = StrengthProgram(2, "Haut", list, since = today.minusDays(10).toString())
        val day = StrengthPlan.compute(listOf(upper(15), upper(3)), ctx().copy(known = known(gone, mine)))
        assertEquals(listOf("Haut" to today.minusDays(3)), day.proposals.map { it.title to it.lastDate })
        // Même un peu moins ressemblante que l'ancienne : rattachée à une séance retirée, elle ne compterait nulle part.
        val near = mine.copy(exercises = list.dropLast(1) + ProgramExercise("Dips", 3))
        assertEquals(today.minusDays(3), StrengthPlan.compute(listOf(upper(15), upper(3)), ctx().copy(known = known(gone, near))).proposals.single().lastDate)
    }

    @Test
    fun `sans seance type - une seance interrompue n'en fait pas une de plus`() {
        val names = listOf("Squat", "Fentes", "Mollets", "Hip thrust", "Leg curl", "Leg extension")
        fun full(daysAgo: Long) = session(daysAgo, *names.map { set(it, 3, 10, 50.0, 8.0) }.toTypedArray())
        val cut = session(1, set("Squat", 3, 10, 50.0, 8.0), set("Fentes", 3, 10, 50.0, 8.0))
        fun plan(vararg s: StrengthSessionEntity) = StrengthPlan.compute(s.toList(), ctx()).proposals.map { p -> Triple(p.title, p.lastDate, p.items.map { it.name }) }
        assertEquals(listOf(Triple("Jambes", today.minusDays(1), names)), plan(full(14), full(7), cut))
        assertEquals(listOf(Triple("Jambes", today.minusDays(1), names)), plan(full(7), cut))
        // Deux exercices seulement, mais avec beaucoup de séries : elle ne devient pas le modèle, avant comme après la séance entière.
        fun long(daysAgo: Long) = session(daysAgo, set("Squat", 6, 5, 60.0, 8.0), set("Fentes", 6, 8, 50.0, 8.0))
        assertEquals(listOf(Triple("Jambes", today.minusDays(1), names)), plan(full(14), full(7), long(1)))
        assertEquals(listOf(Triple("Jambes", today.minusDays(1), names)), plan(long(7), full(1)))
        // Faite plusieurs fois, la petite séance est une habitude : elle reste proposée à part.
        val pullups = { d: Long -> session(d, set("Tractions", 3, 8, 0.0)) }
        assertEquals(setOf("Tractions", "Haut du corps"), plan(upper(12), pullups(10), upper(5), pullups(3)).map { it.first }.toSet())
    }

    @Test
    fun `nom d'une seance - son seul exercice, sinon les muscles travailles`() {
        assertEquals("Tractions", StrengthPlan.title(listOf("Tractions ")))
        assertEquals("Haut du corps", StrengthPlan.title(listOf("Tractions", "Développé couché")))
        assertEquals("Jambes", StrengthPlan.title(listOf("Squat", "Fentes", "Gainage")))
        assertEquals("Corps entier", StrengthPlan.title(listOf("Squat", "Tractions")))
        assertEquals("Gainage", StrengthPlan.title(listOf("Planche", "Relevés de jambes")))
        assertEquals("Muscu", StrengthPlan.title(listOf("Machine A", "Machine B")))
    }

    @Test
    fun `deux seances de meme nom - numerotees, celle enregistree garde le sien`() {
        val mine = StrengthProgram(4, "Jambes", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3), ProgramExercise("Mollets", 3)))
        fun machine(daysAgo: Long) = session(daysAgo, set("Presse à cuisses", 3, 10, 120.0, 8.0), set("Leg curl", 3, 12, 40.0, 8.0))
        fun hinge(daysAgo: Long) = session(daysAgo, set("Hip thrust", 4, 8, 100.0, 8.0), set("Soulevé de terre roumain", 3, 8, 80.0, 8.0))
        fun titles(vararg sessions: StrengthSessionEntity) =
            StrengthPlan.compute(sessions.toList(), ctx().copy(known = known(mine))).proposals.associate { it.items.first().name to it.title }
        val names = mapOf("Squat" to "Jambes", "Presse à cuisses" to "Jambes 2", "Hip thrust" to "Jambes 3")
        assertEquals(names, titles(machine(12), hinge(9), legs(6), machine(4)))
        // Le numéro ne change pas quand l'autre devient la plus récente.
        assertEquals(names, titles(machine(12), hinge(9), legs(6), machine(4), hinge(2)))
    }

    @Test
    fun `seance type retiree - ses seances passees ne la font pas revenir`() {
        val gone = StrengthProgram(4, "Jambes", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3), ProgramExercise("Mollets", 3)), archived = true)
        val day = StrengthPlan.compute(listOf(legs(5), legs(12), upper(2)), ctx().copy(known = known(gone)))
        assertEquals(listOf("Haut du corps"), day.proposals.map { it.title })
    }

    @Test
    fun `meme exercice dans deux seances types - chacune suit sa propre progression`() {
        val heavy = StrengthProgram(1, "Force", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3), ProgramExercise("Mollets", 3)))
        val volume = StrengthProgram(2, "Volume", listOf(ProgramExercise("Squat", 3), ProgramExercise("Développé couché", 3), ProgramExercise("Tractions", 3)))
        val long = session(2, set("Squat", 3, 10, 70.0, 8.0), set("Développé couché", 3, 10, 55.0, 8.0), set("Tractions", 3, 8, 0.0))
        val day = StrengthPlan.compute(listOf(legs(5), long), ctx().copy(known = known(heavy, volume)))
        assertEquals(List(4) { 5 to 102.5 }, sets(day.proposals.first { it.title == "Force" }.items.first()))
        assertEquals(List(3) { 10 to 72.5 }, sets(day.proposals.first { it.title == "Volume" }.items.first()))
        // « Mes records » : les deux mêmes cibles, une par séance type.
        val squat = StrengthRecords.compute(listOf(legs(5), long), known(heavy, volume)).first { it.name == "Squat" }
        assertEquals("« Force » : 5 × 102,5 kg (dernière fois 5 × 100 kg à RPE 8)\n« Volume » : 10 × 72,5 kg (dernière fois 10 × 70 kg à RPE 8)", squat.target)
    }

    @Test
    fun `jour lourd et jour leger - le leger reste leger, le lourd continue de monter`() {
        val heavy = StrengthProgram(1, "Force", listOf(ProgramExercise("Squat", 4), ProgramExercise("Fentes", 3), ProgramExercise("Mollets", 3)))
        val easy = StrengthProgram(2, "Technique", listOf(ProgramExercise("Squat", 3), ProgramExercise("Développé couché", 3), ProgramExercise("Tractions", 3)))
        fun technique(daysAgo: Long) = session(daysAgo, set("Squat", 3, 5, 80.0, 7.0), set("Développé couché", 3, 10, 55.0, 8.0), set("Tractions", 3, 8, 0.0))
        // Ajouté en salle, l'exercice suit la séance faite en dernier.
        listOf(listOf(technique(9), legs(5)) to 102.5, listOf(legs(9), technique(5)) to 82.5).forEach { (sessions, added) ->
            val day = StrengthPlan.compute(sessions, ctx().copy(known = known(heavy, easy)))
            assertEquals(List(4) { 5 to 102.5 }, sets(day.proposals.first { it.title == "Force" }.items.first()))
            assertEquals(List(3) { 5 to 82.5 }, sets(day.proposals.first { it.title == "Technique" }.items.first()))
            assertEquals(added, GymSession.free(today, 0L).add("Squat", StrengthRecords.compute(sessions, known(heavy, easy))).exercise!!.targets.first().kg, 0.0)
        }
    }

    @Test
    fun `pas de charge de la machine - progression, allegement et echauffement tombent sur ses crans`() {
        val press = session(5, set("Presse à cuisses", 3, 10, 60.0, 8.0))
        val steps = known(steps = mapOf(StrengthPlan.key("Presse à cuisses") to 5.0))
        assertEquals(List(3) { 10 to 65.0 }, sets(StrengthPlan.compute(listOf(press), ctx().copy(known = steps)).proposals.single().items.single()))
        val light = StrengthPlan.compute(listOf(press), ctx(week(deload = true)).copy(known = steps)).proposals.single().items.single()
        assertEquals(List(2) { 10 to 50.0 }, sets(light))
        // 7,5 % de trop pour 40 kg : les répétitions montent d'abord.
        assertEquals(StrengthRecords.Step.REP, StrengthRecords.next(listOf(SetDone(10, 40.0, 8.0)), 5.0)!!.step)
        assertEquals(StrengthRecords.Step.LOAD, StrengthRecords.next(listOf(SetDone(10, 40.0, 8.0)), 2.0)!!.step)
        assertEquals(listOf(40.0, 85.0), StrengthPlan.warmup("Presse à cuisses", listOf(SetDone(10, 105.0)), 5.0).map { it.kg })
    }

    @Test
    fun `course proche et que des jambes - explique pourquoi rien n'est propose`() {
        val race = RaceEntity(name = "10 km", date = today.plusDays(1).toString(), priority = "B")
        val day = StrengthPlan.compute(listOf(legs(5)), ctx(races = listOf(race)))
        assertEquals(emptyList<StrengthPlan.Proposal>(), day.proposals)
        assertTrue(day.notes.toString(), day.notes.contains("Course B « 10 km » demain : pas de muscu jambes d'ici là."))
    }

    @Test
    fun `seance cle demain ou jambes chargees - le haut du corps passe devant`() {
        val history = listOf(legs(12), upper(9), legs(5), upper(2))
        val key = StrengthPlan.compute(history, ctx(tomorrow = listOf("6 x 1000 m")))
        assertEquals("Haut du corps", key.proposals.first().title)
        assertTrue(key.proposals.last().notes.single().startsWith("Séance clé demain (« 6 x 1000 m »)"))
        val tired = StrengthPlan.compute(
            history,
            ctx().copy(freshness = listOf(MuscleFreshness.ZoneState(MuscleFreshness.Zone.QUADS, today.plusDays(1), "padel (mar.)"))),
        )
        assertEquals("Haut du corps", tired.proposals.first().title)
        assertEquals("Quadriceps : chargé jusqu'au 23 déc. inclus (padel (mar.)).", tired.proposals.last().notes.single())
    }

    @Test
    fun `seance cle aujourd'hui - courir d'abord`() {
        val day = StrengthPlan.compute(listOf(upper(4)), ctx(todayWorkouts = listOf("Muscu haut", "Seuil 3 x 10 min")))
        assertTrue(day.notes.toString(), day.notes.single().startsWith("Séance clé aujourd'hui (« Seuil 3 x 10 min ») : cours d'abord"))
    }

    @Test
    fun `reprise apres trois semaines - seance allegee`() {
        val item = StrengthPlan.compute(listOf(legs(24)), ctx()).proposals.single().items.first()
        assertEquals(List(2) { 5 to 87.5 }, sets(item))
        assertEquals("Reprise après 24 jours : séries allégées.", item.note)
    }

    @Test
    fun `malade - repos rappele et seance allegee`() {
        val status = com.timot.coroscoach.data.db.AthleteStatusEntity(kind = "sick_head", startDate = today.toString())
        val day = StrengthPlan.compute(listOf(legs(5)), ctx().copy(guidance = AthleteStatus.guidance(status, today)))
        assertTrue(day.notes.toString(), day.notes.first().startsWith("Malade (nez, gorge), J1 : Pas d'intensité."))
        assertEquals(List(2) { 5 to 87.5 }, sets(day.proposals.single().items.first()))
    }

    @Test
    fun `echauffement et repos - premier mouvement lourd de chaque region`() {
        val both = session(5, set("Squat", 4, 5, 100.0, 9.0), set("Soulevé de terre", 3, 5, 120.0, 9.0), set("Développé couché", 4, 8, 70.0, 9.0), set("Curl haltères", 3, 12, 14.0, 9.0))
        val items = StrengthPlan.compute(listOf(both), ctx()).proposals.single().items.associateBy { it.name }
        assertEquals(listOf(6 to 40.0, 6 to 80.0), items.getValue("Squat").warmup.map { it.reps to it.kg })
        // Jambes déjà échauffées par le squat.
        assertEquals(emptyList<SetDone>(), items.getValue("Soulevé de terre").warmup)
        assertEquals(listOf(27.5, 55.0), items.getValue("Développé couché").warmup.map { it.kg })
        assertEquals(StrengthPlan.REST_HEAVY, items.getValue("Squat").restSeconds)
        assertEquals(StrengthPlan.REST_COMPOUND, items.getValue("Développé couché").restSeconds)
        assertEquals(StrengthPlan.REST_ISOLATION, items.getValue("Curl haltères").restSeconds)
        // Durées courtes choisies par l'athlète : 2 min, 1 min 30, 1 min.
        assertEquals(listOf(120, 90, 60), listOf(StrengthPlan.REST_HEAVY, StrengthPlan.REST_COMPOUND, StrengthPlan.REST_ISOLATION))
        // Montée déjà dans la séance : pas de doublon.
        assertEquals(emptyList<SetDone>(), StrengthPlan.warmup("Squat", listOf(SetDone(5, 60.0), SetDone(5, 80.0), SetDone(5, 100.0))))
        // Barre à vide au minimum pour un exercice à la barre.
        assertEquals(listOf(20.0, 32.5), StrengthPlan.warmup("Squat", listOf(SetDone(5, 40.0))).map { it.kg })
    }

    @Test
    fun `disques par cote`() {
        assertEquals(listOf(20.0, 20.0, 1.25), StrengthPlan.plates(102.5))
        assertEquals(emptyList<Double>(), StrengthPlan.plates(20.0))
        assertEquals(listOf(5.0, 2.5, 1.25), StrengthPlan.plates(37.5))
        assertNull(StrengthPlan.plates(15.0))
        assertNull(StrengthPlan.plates(101.0))
        assertNotNull(StrengthPlan.plates(140.0))
    }

    @Test
    fun `progression - rpe, series incompletes, petites charges`() {
        fun next(vararg s: SetDone) = StrengthRecords.next(s.toList())!!
        // Le RPE le plus haut des séries de travail compte, pas celui de la première.
        assertEquals(StrengthRecords.Step.REP, next(SetDone(5, 100.0, 7.0), SetDone(5, 100.0, 9.0)).step)
        val load = next(SetDone(5, 60.0), SetDone(5, 100.0, 8.0), SetDone(5, 100.0, 8.5))
        assertEquals(listOf(5 to 60.0, 5 to 102.5, 5 to 102.5), load.sets.map { it.reps to it.kg })
        // Dernières séries plus courtes : les compléter avant de charger. Facile, une répétition chacune ; difficile, une seule en tout.
        fun short(rpe: Double) = next(SetDone(5, 100.0, rpe), SetDone(5, 100.0, rpe), SetDone(4, 100.0, rpe), SetDone(3, 100.0, rpe))
        val fill = short(8.0)
        assertEquals(StrengthRecords.Step.FILL, fill.step)
        assertEquals(listOf(5, 5, 5, 4), fill.sets.map { it.reps })
        assertEquals(listOf(5, 5, 5, 3), short(9.0).sets.map { it.reps })
        assertEquals(listOf(5, 5, 4, 3), short(10.0).sets.map { it.reps })
        assertEquals("5 × 100 kg à tenir sur plus de séries (dernière fois 5, 5, 4, 3 à RPE 8)", StrengthRecords.target(fill.work))
        // 2,5 kg de plus sur 8 kg feraient +31 % : une répétition de plus, jusqu'à 15.
        assertEquals(13 to 8.0, next(SetDone(12, 8.0, 7.0)).goal.let { it.reps to it.kg })
        // À 15, la charge monte et les répétitions redescendent : même 1RM estimé (12 kg), même sans RPE.
        assertEquals(10 to 9.0, next(SetDone(15, 8.0, 7.0)).goal.let { it.reps to it.kg })
        assertEquals(12 to 42.5, next(SetDone(15, 40.0)).goal.let { it.reps to it.kg })
        assertEquals(15 to 42.5, next(SetDone(15, 40.0, 8.0)).goal.let { it.reps to it.kg })
        assertEquals(StrengthRecords.Step.REDO, next(SetDone(15, 40.0, 10.0)).step)
        // Exercice en 5 : 6, 5, 5, 5 faciles suffisent pour charger ; difficiles, une répétition de plus en tout.
        fun five(rpe: Double?, vararg reps: Int) = StrengthRecords.next(reps.mapIndexed { i, r -> SetDone(r, 100.0, rpe.takeIf { i == reps.lastIndex }) }, base = 5)!!
        assertEquals(List(4) { 5 to 102.5 }, five(8.0, 6, 5, 5, 5).sets.map { it.reps to it.kg })
        assertEquals(listOf(6, 6, 5, 5), five(9.0, 6, 5, 5, 5).sets.map { it.reps })
        assertEquals(listOf(6, 6, 5, 5), five(null, 6, 5, 5, 5).sets.map { it.reps })
        // Toutes à 6 : elles valent 5 répétitions à 102,5 kg. La charge monte, même sans RPE, et l'exercice reste en 5.
        assertEquals(List(4) { 5 to 102.5 }, five(null, 6, 6, 6, 6).sets.map { it.reps to it.kg })
        assertEquals(StrengthRecords.Step.REDO, five(10.0, 6, 6, 6, 6).step)
        // Sous les répétitions de départ : à regagner avant de charger, même facile.
        assertEquals(listOf(5, 5, 5, 5), five(8.0, 4, 4, 4, 4).sets.map { it.reps })
        assertEquals(listOf(5, 4, 4, 4), five(9.0, 4, 4, 4, 4).sets.map { it.reps })
        assertEquals(listOf(6, 5, 5, 5), five(9.0, 6, 5, 5, 4).sets.map { it.reps })
        // Séries de 20 choisies par l'athlète, sans RPE : une répétition de plus, comme ailleurs.
        assertEquals(21 to 60.0, next(SetDone(20, 60.0)).goal.let { it.reps to it.kg })
        // Haltère de 2 kg : un kilo de plus serait trop, les répétitions continuent.
        assertEquals(16 to 2.0, next(SetDone(15, 2.0, 7.0)).goal.let { it.reps to it.kg })
        // Première série facile, la dernière pas notée : rien ne dit qu'elle l'était. Une série dure notée compte toujours.
        assertEquals(StrengthRecords.Step.REP, next(SetDone(5, 100.0, 7.0), SetDone(5, 100.0), SetDone(5, 100.0)).step)
        assertEquals(StrengthRecords.Step.REDO, next(SetDone(5, 100.0, 10.0), SetDone(5, 100.0)).step)
        assertEquals(9.0, next(SetDone(5, 100.0, 9.0), SetDone(5, 100.0)).rpe!!, 0.0)
        // Une répétition de plus en tout, pas une par série.
        assertEquals(listOf(6, 5, 5), next(SetDone(5, 100.0), SetDone(5, 100.0), SetDone(5, 100.0)).sets.map { it.reps })
        assertEquals(StrengthRecords.Step.REDO, next(SetDone(8, 0.0, 10.0)).step)
    }

    @Test
    fun `noms d'exercices - mot cle en debut de mot, exercices a la barre`() {
        assertEquals(MuscleGroup.QUADS, Muscles.of("Presse à cuisses machine"))
        listOf("Relevé de jambes", "Relevés de jambes", "Relevés de genoux suspendu", "Planche latérale").forEach { assertEquals(it, MuscleGroup.CORE, Muscles.of(it)) }
        assertEquals(MuscleGroup.QUADS, Muscles.of("Narrow Stance Squat"))
        assertEquals(MuscleGroup.BACK, Muscles.of("Chin-Ups"))
        assertTrue(Muscles.barbell("Squat"))
        assertTrue(Muscles.barbell("Développé couché"))
        listOf("Squat bulgare haltères", "Goblet Squat", "Trap Bar Deadlift", "Développé couché haltères", "Tractions barre fixe").forEach {
            assertEquals(it, false, Muscles.barbell(it))
        }
        assertEquals(false, Muscles.compound("Leg curl"))
        assertEquals(true, Muscles.compound("Rowing barre"))
    }
}
