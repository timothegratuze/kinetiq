package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StrengthTest {
    /** Séance libre au format `queryActivityLapData` constaté (charge en grammes, un repos après chaque série). */
    private fun lapData(sets: List<Triple<String, Int, Int>>): String {
        var index = 0
        val laps = sets.flatMap { (name, reps, grams) ->
            listOf(
                """{"lapIndex":${++index},"exerciseNameKey":"$name","sets":0,"reps":$reps,"time":30.5,"totalLength":0,"weight":$grams,"avgHr":100,"maxHr":120,"calories":12000,"bodyTemperature":0}""",
                """{"lapIndex":${++index},"exerciseNameKey":"$name","sets":0,"reps":0,"time":89.5,"totalLength":0,"weight":$grams,"avgHr":90,"maxHr":110,"calories":0,"bodyTemperature":0}""",
            )
        }
        return """{"source":"activityDetail","labelId":"480960328121745708","sportType":402,"mode":23,"subMode":2,""" +
            """"columns":[{"name":"reps","label":"次数"}],"lapGroups":[{"type":2,"lapDistance":100000,"fastLapIndexList":[],"laps":[${laps.joinToString(",")}]}]}"""
    }

    internal val free = lapData(
        List(4) { Triple("Whole Body", 5, 70000) } + // développé couché
            listOf(8, 7, 6, 5).map { Triple("Whole Body", it, 0) } + // tractions
            List(4) { Triple("Whole Body", 12, 20000) } + // élévations latérales
            listOf(Triple("Whole Body", 12, 50000)) + List(3) { Triple("Whole Body", 9, 60000) } + // tirage
            listOf(12, 12, 8, 8).map { Triple("Whole Body", it, 10000) }, // biset
    )
    private val activity = ActivityLogEntity("480960328121745708", "2026-10-11", "Strength", "Musculation", durationSeconds = 3121, sportType = "402")

    /** Séance programmée du 18/08 telle que renvoyée : séries puis un tour récapitulatif par exercice. */
    private data class Lap(val name: String, val reps: Int, val grams: Int, val seconds: Double)

    internal val programmed: String = run {
        fun ex(name: String, grams: List<Int>, reps: List<Int>, seconds: List<Double>, summarySeconds: Double): List<Lap> =
            reps.indices.map { Lap(name, reps[it], grams[it], seconds[it]) } +
                Lap(name, reps.sum(), reps.indices.sumOf { reps[it] * grams[it] }, summarySeconds)
        val laps = ex("Straight-Leg Run or Bounding", listOf(0, 0, 0), listOf(6, 24, 29), listOf(20.0, 20.0, 20.0), 60.0) +
            ex("Single Leg Deadlift", List(4) { 60000 }, List(4) { 9 }, listOf(27.2, 46.1, 43.5, 56.0), 172.8) +
            ex("Military Press", listOf(40000, 42500, 42500, 42500), listOf(9, 6, 6, 6), listOf(70.0, 19.3, 21.4, 22.1), 132.8) +
            ex("Seated Cable Row", List(3) { 65000 }, listOf(8, 8, 7), listOf(10.4, 17.2, 16.8), 44.4) +
            ex("Parallel Bar Dips", listOf(0, 0, 0), listOf(11, 9, 8), listOf(8.6, 25.3, 64.4), 98.3) +
            ex("Lateral Raise-Machine", List(3) { 7500 }, listOf(8, 8, 6), listOf(33.7, 34.9, 26.6), 95.2) +
            ex("Standing Calf Raises", List(3) { 40000 }, List(3) { 10 }, listOf(53.5, 8.4, 37.6), 99.5)
        val json = laps.mapIndexed { i, l ->
            """{"lapIndex":${i + 1},"exerciseNameKey":"${l.name}","sets":0,"reps":${l.reps},"time":${l.seconds},"totalLength":0,"weight":${l.grams},"avgHr":90,"maxHr":110,"calories":8820,"bodyTemperature":0}"""
        }
        """{"source":"activityDetail","labelId":"479713888078692553","sportType":402,"mode":23,"subMode":2,"sportDataDetails":[],"lapGroups":[{"type":2,"laps":[${json.joinToString(",")}]}]}"""
    }

    /**
     * Séance au format du serveur COROS depuis le 17/12/2026 : charges en kg, séries numérotées (« 2-1 »), repos sans
     * numéro, récapitulatif au numéro de l'exercice, valeurs nulles omises. Par exercice : son nom (ou sa zone, ou rien)
     * et ses séries, répétitions et charge (0 kg : poids du corps ; 0 répétition : série lancée pour rien).
     */
    internal fun numbered(vararg exercises: Pair<String?, List<Pair<Int, Double>>>): String {
        val laps = exercises.flatMapIndexed { i, (name, sets) ->
            val key = name?.let { """"exerciseNameKey":"$it",""" }.orEmpty()
            sets.flatMapIndexed { j, (reps, kg) ->
                val values = (if (reps > 0) """"reps":$reps,""" else "") + (if (kg > 0) """"weight":$kg,""" else "")
                listOf("""{"lapIndex":"${i + 1}-${j + 1}",$key$values"time":30.5,"mode":14}""", """{"exerciseNameKey":"Rest","time":90.0,"mode":15}""")
            } + """{"lapIndex":${i + 1},$key"sets":${sets.size},"reps":${sets.sumOf { it.first }},"time":${30.5 * sets.size},"mode":16}"""
        }
        return """{"source":"activityDetail","sportType":402,"mode":23,"subMode":2,"columns":[{"name":"reps","label":"Reps"},""" +
            """{"name":"weight","label":"Weight (kg)"}],"lapGroups":[{"type":2,"laps":[${laps.joinToString(",")}]}]}"""
    }

    @Test
    fun `format COROS du 17 decembre, charges en kilos et series numerotees`() {
        val sets = StrengthParser.sets(
            numbered(
                "Chest" to listOf(10 to 40.0, 10 to 40.0, 10 to 40.0, 20 to 20.0), // séries égales : aucune prise pour un récapitulatif
                "Back" to listOf(11 to 0.0), // une série au poids du corps : son récapitulatif n'en est pas une 2e
                "Chest" to listOf(16 to 10.0, 14 to 15.0, 0 to 0.0),
                null to listOf(13 to 7.5),
            ),
        )
        assertEquals(
            listOf(10 to 40.0, 10 to 40.0, 10 to 40.0, 20 to 20.0, 11 to 0.0, 16 to 10.0, 14 to 15.0, 13 to 7.5),
            sets.map { it.reps to it.weightKg },
        )
        // Une zone n'est pas un exercice : séance libre, tout reste à nommer.
        val session = StrengthParser.summarize(activity, sets)
        assertEquals(3 * 400.0 + 400 + 160 + 210 + 97.5, session.tonnageKg, 0.001)
        assertEquals("", session.exercises)
        assertEquals(listOf("Chest", "Back", "Chest", ""), sets.distinctBy { it.block }.map { it.zone })
        // Exercices déclarés : les séries au-delà restent non attribuées, comme dans toute séance libre.
        val partial = StrengthParser.summarize(activity, sets, listOf(StrengthLabel("Développé couché", 4), StrengthLabel("Tractions", 1)))
        assertEquals(8, partial.sets)
        assertEquals(160 + 210 + 97.5, StrengthParser.byMuscle(listOf(partial)).unattributedKg, 0.001)
        // Programme suivi : COROS nomme les exercices, ils restent (« Squat » s'appelait ainsi avant le 17 décembre).
        val named = StrengthParser.summarize(activity, StrengthParser.sets(numbered("Squats" to listOf(12 to 50.0, 12 to 50.0), "Sit-ups" to listOf(25 to 0.0))))
        assertEquals(listOf("Squat" to 2, "Sit-ups" to 1), StrengthParser.exercises(named).map { it.name to it.sets })
        assertEquals(1200.0, named.tonnageKg, 0.001)
    }

    @Test
    fun `exercices declares quand un recapitulatif comptait pour une serie`() {
        val squat = StrengthLabel("Squat", 2, reps = 12, weightKg = 50.0)
        val pullUps = StrengthLabel("Tractions", 2, weightKg = 0.0)
        val sets = StrengthParser.sets(
            numbered(
                "Legs/Hips" to listOf(12 to 50.0), "Back" to listOf(14 to 0.0), "Legs/Hips" to listOf(12 to 50.0), "Back" to listOf(11 to 0.0),
                "Chest" to listOf(15 to 30.0, 13 to 30.0, 12 to 30.0, 10 to 30.0),
            ),
        )
        val session = StrengthParser.summarize(activity, sets, listOf(squat, pullUps, squat, pullUps, StrengthLabel("Développé couché", 5)))
        val done = StrengthParser.exercises(session).associate { it.name to it.series.map { s -> s.reps to s.kg } }
        assertEquals(listOf(12 to 50.0, 12 to 50.0), done["Squat"])
        assertEquals(listOf(14 to 0.0, 11 to 0.0), done["Tractions"])
        assertEquals(listOf(15 to 30.0, 13 to 30.0, 12 to 30.0, 10 to 30.0), done["Développé couché"])
        // Nombre de séries corrigé dans ce qui est gardé : la séance se relit ensuite sans écart.
        assertEquals(listOf(1, 1, 1, 1, 4), StrengthParser.labels(session).map { it.sets })
        // Série ajoutée par l'athlète, avec ses répétitions : elle reste, même au bout d'autant d'exercices que la montre.
        val added = StrengthParser.summarize(
            activity,
            StrengthParser.sets(numbered("Chest" to listOf(15 to 30.0), "Legs/Hips" to listOf(12 to 50.0))),
            listOf(StrengthLabel("Développé couché", 1), StrengthLabel("Squat", 2, reps = 12, weightKg = 50.0)),
        )
        assertEquals(3, added.sets)
    }

    @Test
    fun `seance programmee, tours recapitulatifs ecartes`() {
        val laps = StrengthParser.laps(programmed)
        assertEquals(30, laps.size)
        assertEquals(7, StrengthParser.summaryFlags(laps).count { it })
        val sets = StrengthParser.sets(programmed)
        assertEquals(23, sets.size)
        val session = StrengthParser.summarize(activity, sets)
        assertEquals(2160.0 + 1125 + 1495 + 165 + 1200, session.tonnageKg, 0.001)
        assertEquals(6, session.bodyweightSets)
        assertEquals(StrengthParser.VERSION, session.parser)
        assertEquals(7, StrengthParser.exercises(session).size)
    }

    @Test
    fun `detail par muscle principal`() {
        val programmedSession = StrengthParser.summarize(activity, StrengthParser.sets(programmed))
        val freeSession = StrengthParser.summarize(activity.copy(labelId = "2"), StrengthParser.sets(free))
        val split = StrengthParser.byMuscle(listOf(programmedSession, freeSession))
        assertEquals(
            listOf(MuscleGroup.POSTERIOR, MuscleGroup.BACK, MuscleGroup.SHOULDERS, MuscleGroup.CALVES, MuscleGroup.CHEST, MuscleGroup.PLYO),
            split.muscles.map { it.group },
        )
        assertEquals(1290.0, split.muscles.single { it.group == MuscleGroup.SHOULDERS }.tonnageKg, 0.001)
        assertEquals(3, split.muscles.single { it.group == MuscleGroup.CHEST }.sets) // dips au poids du corps
        assertEquals(4980.0, split.unattributedKg, 0.001) // séance libre : exercices non nommés
        assertEquals(1, split.freeSessions)
        assertEquals(emptyList<String>(), split.unclassified)
    }

    @Test
    fun `muscles d'apres le nom COROS`() {
        mapOf(
            "Close-Grip Bench Press" to MuscleGroup.TRICEPS,
            "Barbell Bench Press" to MuscleGroup.CHEST,
            "Leg Curl" to MuscleGroup.POSTERIOR,
            "Dumbbell Curl" to MuscleGroup.BICEPS,
            "Upright Row" to MuscleGroup.SHOULDERS,
            "Lat Pulldown" to MuscleGroup.BACK,
            "Bulgarian Split Squat" to MuscleGroup.QUADS,
            "Hip Thrust" to MuscleGroup.POSTERIOR,
            "Hanging Leg Raise" to MuscleGroup.CORE,
            "Box Jump" to MuscleGroup.PLYO,
            "Farmer's Walk" to MuscleGroup.OTHER,
        ).forEach { (name, group) -> assertEquals(name, group, Muscles.of(name)) }
    }

    @Test
    fun `series et tonnage d'une seance libre`() {
        val sets = StrengthParser.sets(free)
        assertEquals(20, sets.size) // les tours de repos sont écartés
        assertEquals(70.0, sets.first().weightKg, 0.001)
        val session = StrengthParser.summarize(activity, sets)
        assertEquals(1400.0 + 960 + 600 + 1620 + 400, session.tonnageKg, 0.001)
        assertEquals(4, session.bodyweightSets)
        assertEquals("", session.exercises) // « Whole Body » : exercices non nommés
    }

    @Test
    fun `exercices nommes regroupes`() {
        val text = "Lap data:\n" + lapData(listOf(Triple("Bench Press", 10, 60000), Triple("Bench Press", 8, 65000), Triple("Pull Up", 6, 0)))
        val session = StrengthParser.summarize(activity, StrengthParser.sets(text))
        val exercises = StrengthParser.exercises(session).associateBy { it.name }
        assertEquals(2, exercises["Bench Press"]!!.sets)
        assertEquals(1120.0, exercises["Bench Press"]!!.tonnageKg, 0.001)
        assertEquals(0.0, exercises["Pull Up"]!!.tonnageKg, 0.001)
    }

    @Test
    fun `tonnage par semaine`() {
        val a = StrengthParser.summarize(activity, StrengthParser.sets(free))
        val b = a.copy(labelId = "2", date = "2026-10-13", tonnageKg = 1000.0, sets = 6, bodyweightSets = 0)
        val weeks = StrengthParser.weekly(listOf(a, b), 2, LocalDate.of(2026, 10, 14))
        assertEquals(LocalDate.of(2026, 10, 5), weeks[0].start)
        assertEquals(4980.0, weeks[0].tonnageKg, 0.001)
        assertEquals(1000.0, weeks[1].tonnageKg, 0.001)
        assertEquals(6, weeks[1].sets)
    }

    @Test
    fun `reconnaissance d'une seance de muscu`() {
        assertTrue(StrengthParser.isStrength(activity.copy(sport = "Musculation")))
        assertTrue(StrengthParser.isStrength(activity.copy(sportType = null)))
        assertTrue(!StrengthParser.isStrength(activity.copy(sport = "Outdoor Run", sportType = "100")))
        assertEquals(0, StrengthParser.sets("réponse inattendue").size)
    }

    private val freeLabels = listOf(
        StrengthLabel("Développé couché", 4, listOf(MuscleGroup.CHEST)),
        StrengthLabel("Tractions", 4, listOf(MuscleGroup.BACK)),
        StrengthLabel("Élévations latérales", 4, listOf(MuscleGroup.SHOULDERS)),
        StrengthLabel("Tirage dos machine", 4, listOf(MuscleGroup.BACK)),
        StrengthLabel("Biset biceps triceps", 4, listOf(MuscleGroup.BICEPS, MuscleGroup.TRICEPS)),
    )

    @Test
    fun `exercices declares d'une seance libre repartis par muscle`() {
        val session = StrengthParser.summarize(activity, StrengthParser.sets(free), freeLabels)
        assertEquals(4980.0, session.tonnageKg, 0.001) // le total ne change pas
        assertEquals(freeLabels, StrengthParser.labels(session))
        val split = StrengthParser.byMuscle(listOf(session))
        val byGroup = split.muscles.associateBy { it.group }
        assertEquals(2220.0, byGroup[MuscleGroup.BACK]!!.tonnageKg, 0.001) // tirage + tractions au poids du corps
        assertEquals(8, byGroup[MuscleGroup.BACK]!!.sets)
        assertEquals(1400.0, byGroup[MuscleGroup.CHEST]!!.tonnageKg, 0.001)
        assertEquals(200.0, byGroup[MuscleGroup.BICEPS]!!.tonnageKg, 0.001) // biset : 400 kg partagés
        assertEquals(4, byGroup[MuscleGroup.TRICEPS]!!.sets) // chaque groupe compte la série
        assertEquals(0.0, split.unattributedKg, 0.001)
        assertEquals(0, split.freeSessions)
    }

    @Test
    fun `declaration partielle et seance programmee`() {
        val partial = StrengthParser.summarize(activity, StrengthParser.sets(free), freeLabels.take(2))
        assertEquals(4980.0 - 1400.0, StrengthParser.byMuscle(listOf(partial)).unattributedKg, 0.001)
        // Programme non suivi : la déclaration remplace les noms COROS, les séries prévues en trop sont écartées.
        val prog = StrengthParser.summarize(activity, StrengthParser.sets(programmed), freeLabels.take(2))
        assertEquals(listOf(freeLabels[0].exercise, freeLabels[1].exercise), StrengthParser.exercises(prog).map { it.name })
        assertEquals(8, prog.sets)
        // Sans déclaration, les noms COROS restent.
        assertTrue(StrengthParser.exercises(StrengthParser.summarize(activity, StrengthParser.sets(programmed))).any { it.name == "Military Press" })
    }

    @Test
    fun `muscles d'apres un nom francais`() {
        mapOf(
            "Développé couché" to MuscleGroup.CHEST,
            "Tractions" to MuscleGroup.BACK,
            "Élévations latérales" to MuscleGroup.SHOULDERS,
            "Tirage dos machine" to MuscleGroup.BACK,
            "Abdos" to MuscleGroup.CORE,
            "Élévation de jambes" to MuscleGroup.CORE,
            "Mollets debout" to MuscleGroup.CALVES,
            "Soulevé de terre roumain" to MuscleGroup.POSTERIOR,
            "Fentes" to MuscleGroup.QUADS,
            "Développé militaire" to MuscleGroup.SHOULDERS,
        ).forEach { (name, group) -> assertEquals(name, group, Muscles.of(name)) }
        assertEquals(MuscleGroup.POSTERIOR, MuscleGroup.fromKey("ischios_fessiers"))
    }

    @Test
    fun `souleve de terre complet compte en ischios fessiers et dos`() {
        val both = listOf(MuscleGroup.POSTERIOR, MuscleGroup.BACK)
        listOf("Deadlift", "Sumo Deadlift", "Trap Bar Deadlift", "Trap bar", "Soulevé de terre", "Soulevé de terre sumo").forEach {
            assertEquals(it, both, Muscles.groups(it))
        }
        listOf("Romanian Deadlift", "Single Leg Deadlift", "Stiff Leg Deadlift", "Soulevé de terre roumain", "Soulevé de terre jambes tendues").forEach {
            assertEquals(it, listOf(MuscleGroup.POSTERIOR), Muscles.groups(it))
        }
        assertEquals(listOf(MuscleGroup.BACK), Muscles.groups("Trap Bar Shrug"))
        assertEquals(listOf(MuscleGroup.QUADS), Muscles.groups("Back Squat"))
        // Tonnage partagé entre les deux groupes (comme un biset), séries comptées pour chacun.
        val session = StrengthParser.summarize(activity, emptyList(), listOf(StrengthLabel("Deadlift", 4, reps = 5, weightKg = 100.0)))
        val muscles = StrengthParser.byMuscle(listOf(session)).muscles.associateBy { it.group }
        assertEquals(1000.0, muscles.getValue(MuscleGroup.POSTERIOR).tonnageKg, 0.01)
        assertEquals(1000.0, muscles.getValue(MuscleGroup.BACK).tonnageKg, 0.01)
        assertEquals(4, muscles.getValue(MuscleGroup.POSTERIOR).sets)
    }

    @Test
    fun `RPE declare reporte sur l'exercice, JSON sans RPE toujours lisible`() {
        val labels = listOf(
            StrengthLabel("Squat", 3, reps = 5, weightKg = 100.0, rpe = 8.0),
            StrengthLabel("Squat", 2, reps = 3, weightKg = 110.0, rpe = 9.5),
            StrengthLabel("Fentes", 3, reps = 10, weightKg = 20.0),
        )
        val session = StrengthParser.summarize(activity, emptyList(), labels)
        val exercises = StrengthParser.exercises(session).associateBy { it.name }
        assertEquals(9.5, exercises.getValue("Squat").rpe!!, 0.0)
        assertEquals(null, exercises.getValue("Fentes").rpe)
        assertEquals(labels, StrengthParser.labels(session))
        // Format d'avant (sans « rpe ») : relu sans erreur, RPE absent.
        val old = session.copy(
            exercises = """[{"name":"Squat","sets":5,"reps":25,"tonnageKg":2500.0,"bestKg":100.0,"bestReps":5,"e1rmKg":116.7}]""",
            labels = """[{"exercise":"Squat","sets":5,"reps":5,"weightKg":100.0}]""",
        )
        assertEquals(null, StrengthParser.exercises(old).single().rpe)
        assertEquals(null, StrengthParser.labels(old).single().rpe)
    }

    @Test
    fun `plusieurs lapGroups ne doublent pas les series et type 2 est choisi`() {
        val set1 = """{"lapIndex":1,"exerciseNameKey":"MTS Row","sets":0,"reps":10,"time":35.0,"weight":50000}"""
        val set2 = """{"lapIndex":2,"exerciseNameKey":"MTS Row","sets":0,"reps":10,"time":38.0,"weight":50000}"""
        val recap = """{"lapIndex":3,"exerciseNameKey":"MTS Row","sets":2,"reps":20,"time":73.0,"weight":1000000}"""
        val json = """{"source":"activityDetail","sportType":402,"lapGroups":[
            {"type":1,"laps":[$set1,$set2]},
            {"type":2,"laps":[$set1,$set2,$recap]},
            {"type":-1,"laps":[$recap]}
        ]}"""
        val sets = StrengthParser.sets(json)
        assertEquals(2, sets.size)
        assertEquals(listOf(50.0, 50.0), sets.map { it.weightKg })
    }

    @Test
    fun `tours recapitulatifs avec charge moyenne, nulle ou nombre de sets et recap de seance ecartes`() {
        val laps = listOf(
            StrengthSet("Bench Press", 8, 60.0, 30.0),
            StrengthSet("Bench Press", 8, 60.0, 32.0),
            // Récap par durée et charge moyenne
            StrengthSet("Bench Press", 16, 60.0, 62.0),
            StrengthSet("Lat Pulldown", 10, 50.0, 25.0),
            StrengthSet("Lat Pulldown", 10, 55.0, 27.0),
            // Récap identifié par sets == count (poids différent du tonnage)
            StrengthSet("Lat Pulldown", 20, 0.0, 52.0, lapSets = 2),
            // Récapitulatif global de séance (4 séries, 36 rép., 2010 kg de tonnage)
            StrengthSet("Whole Body", 36, 2010.0, 114.0),
        )
        assertEquals(listOf(false, false, true, false, false, true, true), StrengthParser.summaryFlags(laps))
    }
}
