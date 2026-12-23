package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.PlanRules.Level
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlanRulesTest {
    /** Mercredi : semaine en cours du lundi 26/10, semaine suivante du lundi 2/11. */
    private val today = LocalDate.of(2026, 10, 28)
    private val pace = 330.0

    private fun args(date: String, name: String, sections: String, idInPlan: String? = null, sport: Int = 1): JsonObject = Json.parseToJsonElement(
        """{"date":"$date",${idInPlan?.let { "\"idInPlan\":\"$it\"," } ?: ""}"course":{"courseName":"$name","courseDescription":"d","sportType":$sport,"sections":[$sections]}}""",
    ).jsonObject

    private fun easyMin(min: Int) = """{"sectionType":2,"targetType":2,"targetValue":${min * 60},"intensityType":2,"sectionIntensity":2}"""
    private fun easyM(m: Int) = """{"sectionType":2,"targetType":1,"targetValue":$m,"intensityType":1,"sectionIntensity":2}"""
    private val intervals = """{"intervalGroup":true,"repeats":6,"sets":[
        {"sectionType":2,"targetType":1,"targetValue":1000,"intensityType":2,"intensityValueStart":240,"intensityValueEnd":250},
        {"sectionType":3,"targetType":2,"targetValue":90,"intensityType":2,"sectionIntensity":1}]}"""

    private fun proposed(date: String, name: String, sections: String, idInPlan: String? = null, tool: String = "createScheduledWorkout") =
        PlanRules.parse(tool, args(date, name, sections, idInPlan), pace)!!

    private fun row(date: String, title: String, km: Double, load: Int, id: Int) =
        PlanRow(title, null, "Distance: $km km · Estimated Time: 45:00 · Load: $load TL", isoDate = date, idInPlan = id)

    /** 3 semaines faites de 30 km (8 + seuil 8 + sortie longue 14), semaine en cours à 30 km, suivante prévue à 32 km. */
    private fun facts(planned: List<PlanRow>? = null, races: List<RaceEntity> = emptyList(), chronicTl: Double? = null) = PlanRules.Facts(
        today = today,
        done = listOf(5, 12, 19).flatMap { d ->
            val monday = LocalDate.of(2026, 10, d)
            listOf(
                PlanRules.Done(monday.plusDays(1), run = true, km = 8.0, key = false),
                PlanRules.Done(monday.plusDays(3), run = true, km = 8.0, key = true),
                PlanRules.Done(monday.plusDays(6), run = true, km = 14.0, key = true),
            )
        } + PlanRules.Done(LocalDate.of(2026, 10, 27), run = true, km = 8.0, key = false),
        planned = planned ?: listOf(
            row("2026-10-29", "EF 50'", 8.0, 60, 201),
            row("2026-11-01", "Sortie longue", 14.0, 120, 202),
            row("2026-11-03", "EF 45'", 8.0, 60, 301),
            row("2026-11-05", "Seuil 2 x 15'", 10.0, 150, 302),
            row("2026-11-08", "Sortie longue", 14.0, 120, 303),
        ),
        races = races,
        runPaceSec = pace,
        tlPerMin = 1.0,
        chronicTl = chronicTl,
    )

    private fun check(p: PlanRules.Proposed, f: PlanRules.Facts = facts(), others: List<PlanRules.Proposed> = emptyList()) = PlanRules.check(p, others, f)

    @Test
    fun `ultra - deux sorties longues enchainees permises par la charpente`() {
        val week = FrameWeekEntity(frameId = 1, weekStart = "2026-11-02", phase = "SPECIFIC", targetKm = 60.0, longRunMaxMin = 240, keys = "THRESHOLD,LONG_DOUBLE", why = "")
        val saturday = proposed("20261107", "Sortie longue 1h30", easyMin(90))
        fun twoKeys(v: List<PlanRules.Violation>) = v.filter { it.text.startsWith("Deux séances clés de suite") }.map { it.level }
        // Sans charpente ultra : bloquée, la sortie longue du dimanche est déjà prévue.
        assertEquals(listOf(Level.HARD), twoKeys(check(saturday)))
        val ultra = facts().copy(frame = listOf(week))
        assertEquals(emptyList<Level>(), twoKeys(check(saturday, ultra)))
        // Fractions le samedi : toujours bloquées.
        assertEquals(listOf(Level.HARD), twoKeys(check(proposed("20261107", "Samedi", intervals), ultra)))
        // Trois jours de suite : bloqué.
        val friday = proposed("20261106", "Sortie longue 1h30", easyMin(90))
        assertEquals(listOf(Level.HARD), twoKeys(check(saturday, ultra, others = listOf(friday))))
        // En semaine (vendredi collé au seuil du jeudi) : la règle habituelle.
        assertEquals(listOf(Level.HARD), twoKeys(check(friday, ultra)))
        // Dimanche déjà au calendrier sous un nom qui ne dit pas « sortie longue » : contenu invérifiable, bloqué.
        val vague = facts(planned = listOf(row("2026-11-08", "Séance du dimanche 2 x 20'", 14.0, 120, 303))).copy(frame = listOf(week))
        assertEquals(listOf(Level.HARD), twoKeys(check(saturday, vague)))
        // Les deux proposées ensemble, en endurance : permises ; la seconde à fractions : bloquée.
        val empty = facts(planned = emptyList()).copy(frame = listOf(week))
        val sunday = proposed("20261108", "Sortie longue 1h30", easyMin(90))
        assertEquals(emptyList<Level>(), twoKeys(check(saturday, empty, others = listOf(sunday))))
        assertEquals(listOf(Level.HARD), twoKeys(check(saturday, empty, others = listOf(proposed("20261108", "Dimanche", intervals)))))
    }

    @Test
    fun `backyard - simulation jusqu'a 6 boucles au-dela du plafond de sortie longue`() {
        val week = FrameWeekEntity(frameId = 1, weekStart = "2026-11-02", phase = "SPECIFIC", targetKm = 80.0, longRunMaxMin = 240, keys = "THRESHOLD,LONG_DOUBLE", why = "")
        val backyard = RaceEntity(id = 9, name = "Backyard de Lyon", date = "2027-02-14", distanceKm = Backyard.km(15), sport = Backyard.SPORT, priority = RacePriority.A)
        // Une boucle de 6,706 km en endurance puis la pause jusqu'à l'heure pile.
        fun loops(n: Int) = """{"intervalGroup":true,"repeats":$n,"sets":[
            {"sectionType":2,"targetType":1,"targetValue":6706,"intensityType":2,"intensityValueStart":470,"intensityValueEnd":490},
            {"sectionType":3,"targetType":2,"targetValue":381,"intensityType":2,"sectionIntensity":1}]}"""
        fun caps(v: List<PlanRules.Violation>) = v.filter { it.text.contains("au-delà du plafond") || it.text.contains("au-delà de 6 boucles") }.map { it.text }
        val f = facts(planned = emptyList(), races = listOf(backyard)).copy(frame = listOf(week))
        val five = proposed("20261107", "Simulation backyard 5 boucles", loops(5))
        // 5 boucles = 5 h : pas des fractions, et permis au-delà des 4 h de la charpente.
        assertFalse(five.intense)
        assertEquals(300.0, five.seconds!! / 60.0, 1.0)
        assertEquals(emptyList<String>(), caps(check(five, f)))
        // 7 boucles : au-delà des 6 permises.
        assertEquals(listOf("Simulation de 420 min au-delà de 6 boucles (360 min, pauses comprises) : raccourcis-la."), caps(check(proposed("20261107", "Simulation backyard 7 boucles", loops(7)), f)))
        // La même séance sans ce nom, ou sans backyard à venir : plafond habituel de 4 h.
        assertTrue(caps(check(proposed("20261107", "Sortie longue", loops(5)), f)).single().startsWith("Séance de 300 min au-delà du plafond de sortie longue"))
        assertTrue(caps(check(five, f.copy(races = emptyList()))).single().startsWith("Séance de 300 min au-delà du plafond"))
        // Une boucle de plus que la plus longue sortie des 30 jours (14 km ici), au lieu de 10 % : 3 boucles passent, pas 5.
        fun longest(v: List<PlanRules.Violation>) = v.filter { it.text.contains("plus longue") }.map { it.text }
        assertEquals(emptyList<String>(), longest(check(proposed("20261107", "Simulation backyard 3 boucles", loops(3)), f)))
        assertEquals(
            listOf("Simulation de 33,5 km : plus d'une boucle au-dessus de la plus longue sortie des 30 derniers jours (14,0 km). Reste sous 21,2 km, soit une boucle de plus à la fois."),
            longest(check(five, f)),
        )
        // Après 4 boucles faites (26,6 km au GPS) : 5 boucles permises, là où une sortie ordinaire resterait à +10 %.
        val after4 = f.copy(done = f.done + PlanRules.Done(LocalDate.of(2026, 10, 24), run = true, km = 26.6, key = true))
        assertEquals(emptyList<String>(), longest(check(five, after4)))
        assertTrue(longest(check(proposed("20261107", "Sortie longue", easyM(33_500)), after4)).single().startsWith("Sortie de 33,5 km : plus de 10 %"))
        // Enchaînée avec la sortie longue du dimanche : permise comme deux sorties en endurance.
        val sunday = proposed("20261108", "Sortie longue 1h30", easyMin(90))
        assertTrue(check(five, f, others = listOf(sunday)).none { it.text.startsWith("Deux séances clés de suite") })
    }

    @Test
    fun `ultra - seconde sortie longue apres celle de la veille deja faite, vigilance`() {
        // Dimanche 1/11 : la sortie longue du samedi 31/10 est faite, son intensité ne se vérifie plus.
        val sunday = LocalDate.of(2026, 11, 1)
        val week = FrameWeekEntity(frameId = 1, weekStart = "2026-10-26", phase = "SPECIFIC", targetKm = 60.0, longRunMaxMin = 240, keys = "THRESHOLD,LONG_DOUBLE", why = "")
        val f = facts(planned = emptyList()).let { it.copy(today = sunday, done = it.done + PlanRules.Done(sunday.minusDays(1), run = true, km = 14.0, key = true), frame = listOf(week)) }
        val v = check(proposed("20261101", "Sortie longue 1h30", easyMin(90)), f).filter { it.text.startsWith("Deux séances clés de suite") }
        assertEquals(listOf(Level.SOFT), v.map { it.level })
        assertTrue(v.single().text.endsWith("valable si celle de la veille était en endurance."))
    }

    @Test
    fun `lecture d'une seance - repetitions, allure propre, retour au temps`() {
        val p = proposed("20261104", "Mercredi", "${easyMin(15)},$intervals,${easyMin(10)}")
        assertEquals(LocalDate.of(2026, 11, 4), p.date)
        assertEquals(PlanRules.Sport.RUN, p.sport)
        // 15 min + 6 × (1 km à 245 s + 90 s) + 10 min
        assertEquals(900 + 6 * 335 + 600, p.seconds)
        assertEquals(900 / pace + 6 * (1 + 90 / pace) + 600 / pace, p.km!!, 0.001)
        assertTrue("fractionné repéré par sa structure", p.key)
        assertFalse(p.partial)
    }

    @Test
    fun `lignes droites, section libre, bibliotheque, date absente`() {
        val strides = """{"intervalGroup":true,"repeats":5,"sets":[{"sectionType":2,"targetType":2,"targetValue":20},{"sectionType":3,"targetType":2,"targetValue":60}]}"""
        assertFalse(proposed("20261103", "Footing", "${easyMin(40)},$strides").key)
        val free = proposed("20261103", "Footing", """${easyMin(20)},{"sectionType":2,"targetType":4,"intensityType":2,"sectionIntensity":2}""")
        assertTrue(free.partial)
        assertNull(free.km)
        val library = PlanRules.parse("scheduleWorkout", Json.parseToJsonElement("""{"workoutId":"481121633940193679","date":"20261103"}""").jsonObject, pace)!!
        assertNull(library.sport)
        assertNull(PlanRules.parse("createScheduledWorkout", Json.parseToJsonElement("""{"course":{}}""").jsonObject, pace))
        assertNull(PlanRules.parse("createSingleWorkout", args("20261103", "Footing", easyMin(30)), pace))
    }

    @Test
    fun `date hors du calendrier modifiable`() {
        val v = check(proposed("20261027", "Footing", easyMin(30)))
        assertEquals(listOf(Level.HARD), v.map { it.level })
        assertTrue(v.single().text.startsWith("Date mardi 27 oct. hors du calendrier modifiable"))
        assertEquals(Level.HARD, check(proposed("20270127", "Footing", easyMin(30))).single().level)
    }

    @Test
    fun `seance cle la veille d'une course, toute priorite`() {
        val race = RaceEntity(name = "Cursa Saint André", date = "2026-11-07", priority = RacePriority.C)
        val v = check(proposed("20261106", "Mercredi", intervals), facts(races = listOf(race)))
        assertTrue(v.any { it.level == Level.HARD && it.text == "Séance clé la veille de Cursa Saint André : la veille d'une course, footing court ou repos." })
        // Footing la veille : rien à redire sur ce point.
        assertTrue(check(proposed("20261106", "Footing", easyMin(30)), facts(races = listOf(race))).none { "veille" in it.text })
    }

    @Test
    fun `deux seances cles de suite - bloquant si introduit, signale si deja la`() {
        val v = check(proposed("20261104", "Mercredi", intervals))
        assertTrue(v.any { it.level == Level.HARD && it.text.startsWith("Deux séances clés de suite (« Seuil 2 x 15' » jeudi 5 nov.)") })
        val planned = listOf(row("2026-11-03", "VMA 10 x 400", 9.0, 120, 401), row("2026-11-04", "Seuil 2 x 15'", 10.0, 150, 402))
        // Mise à jour du seuil du mercredi, déjà collé à la VMA du mardi : signalé sans bloquer.
        val update = check(proposed("20261104", "Mercredi", intervals, idInPlan = "402", tool = "updateScheduledWorkout"), facts(planned))
        assertTrue(update.any { it.level == Level.SOFT && it.text.startsWith("Deux séances clés de suite (« VMA 10 x 400 » mardi 3 nov.)") })
        // Nouvelle séance clé le lundi, collée à la VMA du mardi : bloquée.
        assertTrue(check(proposed("20261102", "Lundi", intervals), facts(planned)).any { it.level == Level.HARD && it.text.startsWith("Deux séances clés de suite") })
        // Proposition encore en attente comptée comme prévue.
        val pending = proposed("20261107", "Samedi", intervals)
        assertTrue(check(proposed("20261106", "Vendredi", intervals), facts(planned), listOf(pending)).any { "« Samedi » (proposée) samedi 7 nov." in it.text })
    }

    @Test
    fun `sortie de plus de 10 pourcent au-dessus de la plus longue des 30 jours`() {
        val v = check(proposed("20261107", "Footing", easyM(16_000)))
        assertTrue(v.any { it.level == Level.HARD && it.text.startsWith("Sortie de 16,0 km : plus de 10 % au-dessus de la plus longue des 30 derniers jours (14,0 km)") })
        assertTrue(check(proposed("20261107", "Footing", easyM(15_000))).none { it.text.startsWith("Sortie de") })
    }

    @Test
    fun `sortie longue - plan qui monte semaine apres semaine, chaque sortie jugee sur celle d'avant`() {
        // 14 km faits ; 15 km prévus le 1/11 : 16,5 km le 8/11 tiennent dans les 10 %, pas face aux seuls 14 km faits.
        val rising = facts(planned = listOf(row("2026-11-01", "Sortie longue", 15.0, 120, 202)))
        assertTrue(check(proposed("20261108", "Sortie longue", easyM(16_500)), rising).none { it.text.startsWith("Sortie de") })
        val v = check(proposed("20261108", "Sortie longue", easyM(17_000)), rising)
        assertTrue(v.toString(), v.any {
            it.level == Level.HARD && it.text.startsWith("Sortie de 17,0 km : plus de 10 % au-dessus de la plus longue prévue d'ici là (15,0 km le dimanche 1 nov.)") &&
                it.text.endsWith("Reste sous 16,5 km.")
        })
        // Même chose avec une sortie encore proposée, pas validée.
        val pending = proposed("20261101", "Sortie longue", easyM(15_000))
        assertTrue(check(proposed("20261108", "Sortie longue", easyM(16_500)), facts(planned = emptyList()), others = listOf(pending)).none { it.text.startsWith("Sortie de") })
        // Une sortie prévue après, ou le jour même, ne sert pas de référence.
        val after = facts(planned = listOf(row("2026-11-15", "Sortie longue", 15.0, 120, 202)))
        assertTrue(check(proposed("20261108", "Sortie longue", easyM(16_500)), after).any { it.level == Level.HARD && it.text.startsWith("Sortie de 16,5 km") })
    }

    @Test
    fun `sortie longue - une competition prevue ne releve pas le plafond des sorties qui la suivent`() {
        // 14 km faits, semi au calendrier le 1/11 : 20 km le 8/11 se jugent sur les 14 km courus.
        val calendar = listOf(row("2026-11-01", "Semi de la ville", 21.1, 110, 202))
        val half = RaceEntity(name = "Semi de la ville", date = "2026-11-01", priority = RacePriority.B)
        val v = check(proposed("20261108", "Sortie longue", easyM(20_000)), facts(planned = calendar, races = listOf(half)))
        assertTrue(v.toString(), v.any { it.level == Level.HARD && it.text.startsWith("Sortie de 20,0 km : plus de 10 % au-dessus de la plus longue des 30 derniers jours (14,0 km)") })
        // Même ligne sans compétition ce jour-là (écartée par l'athlète) : une sortie prévue comme une autre.
        val plain = facts(planned = calendar, races = listOf(half.copy(dismissed = true)))
        assertTrue(check(proposed("20261108", "Sortie longue", easyM(20_000)), plain).none { it.text.startsWith("Sortie de") })
    }

    @Test
    fun `sortie longue - seance lointaine jugee sur ce que l'athlete court, pas sur une fenetre videe`() {
        // 20 km il y a 22 jours, 10 km il y a 8 jours : à J+20 la fenêtre de 30 jours ne garderait que les 10 km.
        val f = facts(planned = emptyList()).copy(
            done = listOf(PlanRules.Done(today.minusDays(22), run = true, km = 20.0, key = true), PlanRules.Done(today.minusDays(8), run = true, km = 10.0, key = false)),
        )
        fun inDays(days: Long, m: Int) = proposed(today.plusDays(days).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), "Sortie longue", easyM(m))
        assertTrue(check(inDays(20, 21_500), f).none { it.text.startsWith("Sortie de") })
        assertTrue(check(inDays(20, 23_000), f).any { it.level == Level.HARD && it.text.contains("la plus longue des 30 derniers jours (20,0 km)") })
        // À plus de 30 jours sans rien de prévu avant : contrôlée quand même, +10 % par semaine (5 semaines : 32,2 km).
        assertTrue(check(inDays(37, 32_000), f).none { it.text.startsWith("Sortie de") })
        val far = check(inDays(37, 33_000), f)
        assertTrue(far.toString(), far.any { it.level == Level.HARD && it.text.startsWith("Sortie de 33,0 km : plus de 10 % par semaine d'ici là au-dessus de la plus longue des 30 derniers jours (20,0 km)") })
        // Un footing prévu seul dans ces 30 jours ne dit rien de la progression : il ne bloque pas ce qui passait sans lui.
        fun easy(days: Long, id: Int) = row(today.plusDays(days).toString(), "Footing", 8.0, 50, id)
        assertTrue(check(inDays(60, 32_000), f).none { it.text.startsWith("Sortie de") })
        assertTrue(check(inDays(60, 32_000), f.copy(planned = listOf(easy(40, 301)))).none { it.text.startsWith("Sortie de") })
        // Semaines d'avant planifiées, toutes en footings courts : là, 32 km seraient un vrai saut.
        val filled = f.copy(planned = listOf(easy(33, 301), easy(40, 302), easy(47, 303), easy(54, 304)))
        assertTrue(check(inDays(60, 32_000), filled).any { it.level == Level.HARD && it.text.startsWith("Sortie de 32,0 km : plus de 10 % au-dessus") })
    }

    @Test
    fun `calendrier lu en partie - dit sur la carte au-dela, pas en deca`() {
        val partial = facts().copy(plannedUntil = LocalDate.of(2026, 11, 8))
        val beyond = check(proposed("20261110", "Footing", easyM(6_000)), partial)
        assertTrue(beyond.toString(), beyond.any { it.level == Level.SOFT && it.text == "Calendrier COROS lu jusqu'au dimanche 8 nov. seulement : les séances prévues après ne sont pas comptées." })
        assertTrue(check(proposed("20261107", "Footing", easyM(6_000)), partial).none { it.text.startsWith("Calendrier COROS lu") })
    }

    @Test
    fun `volume de la semaine - signale au-dela de 10 pourcent, hausse brutale rappelee au-dela de 20`() {
        // Semaine du 2/11 : 32 km prévus ; moyenne des 3 précédentes 30 km (dont la semaine en cours : 8 faits + 22 prévus).
        // Au-delà de 20 % : signalé seulement (choix de l'athlète du 02/12/2026), la limite est rappelée.
        val brutal = check(proposed("20261107", "Footing", easyM(6_000)))
        assertTrue(brutal.any { it.level == Level.SOFT && it.text == "Volume de course de la semaine du lundi 2 nov. : 38 km, 27 % au-dessus de la moyenne des 3 semaines précédentes (30 km). Au-delà de +20 % (36 km) : hausse brutale, à justifier." })
        assertTrue(brutal.none { it.level == Level.HARD && it.text.startsWith("Volume") })
        val soft = check(proposed("20261107", "Footing", easyM(3_000)))
        assertTrue(soft.any { it.level == Level.SOFT && it.text.startsWith("Volume de course de la semaine du lundi 2 nov. : 35 km, 17 %") })
        assertTrue(soft.none { it.level == Level.HARD })
        // Le seuil de 10 km remplacé par 6 km : la semaine baisse, rien à redire sur le volume.
        val lighter = check(proposed("20261105", "Footing", easyM(6_000), idInPlan = "302", tool = "updateScheduledWorkout"))
        assertTrue(lighter.none { it.text.startsWith("Volume") })
    }

    @Test
    fun `quatrieme semaine de hausse et deux hausses la meme semaine`() {
        val done = listOf(5 to 20.0, 12 to 22.0, 19 to 24.0).map { (d, km) -> PlanRules.Done(LocalDate.of(2026, 10, d), run = true, km = km, key = false) } +
            PlanRules.Done(LocalDate.of(2026, 9, 28), run = true, km = 18.0, key = false)
        val f = facts(planned = listOf(row("2026-10-29", "EF", 26.0, 100, 1))).copy(done = done)
        // Semaine en cours : 26 km prévus + 4 km proposés = 30 (18 → 20 → 22 → 24 → 30).
        val v = check(proposed("20261031", "Footing", easyM(4_000)), f)
        assertTrue(v.any { it.level == Level.SOFT && it.text == "4e semaine de hausse de suite (18 → 20 → 22 → 24 → 30 km) : une semaine allégée d'environ 25 % est recommandée (cycle 3:1)." })
        assertTrue(v.any { it.level == Level.SOFT && it.text.startsWith("Deux hausses la même semaine (volume et sortie longue)") })
    }

    @Test
    fun `charge COROS prevue de la semaine face a la moyenne des 4 dernieres`() {
        // Semaine du 2/11 : 330 TL prévus ; moyenne 250 ; footing de 30 min (≈ 30 TL) → 1,44 : vigilance.
        val soft = check(proposed("20261104", "Footing", easyMin(30)), facts(chronicTl = 250.0))
        assertTrue(soft.any { it.level == Level.SOFT && it.text == "Charge COROS prévue la semaine du lundi 2 nov. : environ 360, 1,44 fois la moyenne des 4 dernières semaines (250). Vigilance dès 1,3." })
        // 60 min (≈ 60 TL) → 1,56 : signalé seulement (choix de l'athlète du 02/12/2026).
        val brutal = check(proposed("20261104", "Footing", easyMin(60)), facts(chronicTl = 250.0)).filter { it.text.startsWith("Charge COROS prévue") }
        assertEquals(listOf(Level.SOFT), brutal.map { it.level })
        assertTrue(brutal.single().text, brutal.single().text.endsWith("Au-delà de 1,5 : hausse brutale, à croiser avec la fatigue et le ressenti."))
    }

    @Test
    fun `velo - rien sans seance cle de course le lendemain, meme 4 h`() {
        // Lundi 2/11, footing le mardi : ni volume de course, ni charge, ni plafond pour le vélo.
        val bike = PlanRules.parse("createScheduledWorkout", args("20261102", "Vélo", easyMin(240), sport = 2), pace)!!
        assertEquals(emptyList<PlanRules.Violation>(), check(bike, facts(chronicTl = 100.0)))
    }

    @Test
    fun `muscu jambes lourde bloquee moins de 6 jours avant une course A, 3 jours avant une course B`() {
        val race = RaceEntity(name = "Jean Moulin", date = "2026-11-29", priority = RacePriority.A)
        fun strength(date: String, name: String, sport: Int = 4) = PlanRules.parse("createScheduledWorkout", args(date, name, easyMin(45), sport = sport), pace)!!
        val v = check(strength("20261126", "Muscu jambes"), facts(races = listOf(race)))
        assertEquals(
            listOf(
                Level.HARD to "Muscu jambes lourde à J-3 de Jean Moulin : dernière muscu jambes lourde au moins 6 jours avant une course A, " +
                    "3 jours avant une course B (choix de l'athlète) ; haut du corps, gainage et mobilité restent possibles.",
            ),
            v.map { it.level to it.text },
        )
        assertTrue(check(strength("20261129", "Squats"), facts(races = listOf(race))).single().text.startsWith("Muscu jambes lourde le jour de Jean Moulin"))
        // Nom de force qui ne dit pas ce qu'il travaille : vigilance ; un nom mixte avec les jambes reste bloqué.
        assertEquals(listOf(Level.SOFT), check(strength("20261127", "Renfo force", sport = 99), facts(races = listOf(race))).map { it.level })
        assertTrue(check(strength("20261126", "Renfo jambes + gainage"), facts(races = listOf(race))).any { it.level == Level.HARD })
        // Haut du corps : libre, même la veille.
        assertTrue(check(strength("20261128", "Muscu haut du corps"), facts(races = listOf(race))).isEmpty())
        // J-6 d'une course A : permis.
        assertTrue(check(strength("20261123", "Muscu jambes"), facts(races = listOf(race))).isEmpty())
        // Course B : bloquée à moins de 3 jours seulement.
        val b = race.copy(priority = RacePriority.B)
        assertTrue(check(strength("20261126", "Muscu jambes"), facts(races = listOf(b))).isEmpty())
        assertEquals(listOf(Level.HARD), check(strength("20261127", "Muscu jambes"), facts(races = listOf(b))).map { it.level })
        // « Force » seul (natation, côtes…) n'est pas de la muscu.
        assertFalse(PlanRules.parse("createScheduledWorkout", args("20261126", "Nage force", easyMin(45), sport = 3), pace)!!.strength)
        // Séance déjà prévue qu'on déplace : vigilance seulement.
        val moved = PlanRules.parse("updateScheduledWorkout", args("20261126", "Muscu jambes", easyMin(45), idInPlan = "301", sport = 4), pace)!!
        assertEquals(listOf(Level.SOFT), check(moved, facts(races = listOf(race))).map { it.level })
        // Bibliothèque (la muscu passe par là, contenu inconnu) : vigilance dans la semaine de course, rien avant.
        val library = PlanRules.parse("scheduleWorkout", Json.parseToJsonElement("""{"workoutId":"481121633940193679","date":"20261127"}""").jsonObject, pace)!!
        assertTrue(check(library, facts(races = listOf(race))).single().let { it.level == Level.SOFT && it.text.startsWith("Séance de la bibliothèque à J-2 de Jean Moulin") })
        assertTrue(check(library.copy(date = LocalDate.of(2026, 11, 20)), facts(races = listOf(race))).isEmpty())
        // Bibliothèque au nom explicite : bloquée comme une autre ; nom qui mêle léger et jambes : vigilance.
        fun named(name: String) = PlanRules.parse(
            "scheduleWorkout", Json.parseToJsonElement("""{"workoutId":"481121633940193679","date":"20261127"}""").jsonObject, pace, mapOf("481121633940193679" to name),
        )!!
        assertTrue(check(named("Muscu jambes"), facts(races = listOf(race))).any { it.level == Level.HARD && it.text.startsWith("Muscu jambes lourde à J-2 de Jean Moulin") })
        assertTrue(check(named("Mobilité jambes"), facts(races = listOf(race))).none { it.level == Level.HARD })
        assertTrue(check(named("Haut du corps"), facts(races = listOf(race))).isEmpty())
        // J-7, gainage, course C ou course à pied : rien.
        assertTrue(check(strength("20261122", "Muscu jambes"), facts(races = listOf(race))).isEmpty())
        assertTrue(check(strength("20261126", "Gainage 20'"), facts(races = listOf(race))).isEmpty())
        assertTrue(check(strength("20261126", "Renfo gainage"), facts(races = listOf(race))).isEmpty())
        assertTrue(check(strength("20261126", "Muscu jambes"), facts(races = listOf(race.copy(priority = RacePriority.C)))).isEmpty())
        assertFalse(PlanRules.parse("createScheduledWorkout", args("20261126", "Force côtes", easyMin(45)), pace)!!.strength)
    }

    private fun strength(date: String, name: String, idInPlan: String? = null) =
        PlanRules.parse(if (idInPlan == null) "createScheduledWorkout" else "updateScheduledWorkout", args(date, name, easyMin(45), idInPlan = idInPlan, sport = 4), pace)!!

    private fun legs(v: List<PlanRules.Violation>) = v.filter { "jambes" in it.text || "charge les jambes" in it.text }

    @Test
    fun `muscu jambes la veille d'une seance cle, vigilance seulement`() {
        // Seuil 2 x 15' prévu le jeudi 5/11. Signalé seulement (choix de l'athlète du 02/12/2026).
        val v = legs(check(strength("20261104", "Muscu jambes")))
        assertEquals(listOf(Level.SOFT), v.map { it.level })
        assertTrue(v.single().text, v.single().text.startsWith("Muscu jambes la veille de « Seuil 2 x 15' » (jeudi 5 nov.)"))
        assertTrue(v.single().text.contains("dommages musculaires"))
        assertEquals(true, strength("20261104", "Squat 5x5").legs)
        assertEquals(listOf(Level.SOFT), legs(check(strength("20261104", "Squat 5x5"))).map { it.level })
        // Séance déjà prévue qu'on déplace : vigilance.
        assertEquals(listOf(Level.SOFT), legs(check(strength("20261104", "Muscu jambes", idInPlan = "999"))).map { it.level })
        // Nom ambigu : vigilance ; haut du corps : rien.
        val vague = check(strength("20261104", "Muscu"))
        assertEquals(listOf(Level.SOFT), vague.map { it.level })
        assertTrue(vague.single().text.startsWith("Séance « Muscu » (si elle charge les jambes) la veille de"))
        assertTrue(check(strength("20261104", "Muscu haut du corps")).isEmpty())
        // Bibliothèque : nom lu ; course à pied de la bibliothèque, pas concernée.
        val names = mapOf("481121633940193680" to "Muscu jambes", "481121633940193681" to "Seuil 3 x 10'")
        val lib = PlanRules.parse("scheduleWorkout", library("20261104", "481121633940193680"), pace, names)!!
        assertEquals(listOf(Level.SOFT), legs(check(lib)).map { it.level })
        assertTrue(check(PlanRules.parse("scheduleWorkout", library("20261104", "481121633940193681"), pace, names)!!).isEmpty())
        // Bibliothèque au nom inconnu : vigilance.
        assertEquals(listOf(Level.SOFT), check(PlanRules.parse("scheduleWorkout", library("20261104"), pace)!!).map { it.level })
        // Veille d'une séance clé proposée dans le même tour.
        val key = proposed("20261031", "VMA 6 x 1000", intervals)
        assertEquals(listOf(Level.SOFT), legs(check(strength("20261030", "Muscu jambes"), others = listOf(key))).map { it.level })
    }

    @Test
    fun `muscu jambes la veille d'une sortie longue en endurance, vigilance seulement`() {
        // Sortie longue prévue le dimanche 1/11.
        val v = check(strength("20261031", "Muscu jambes"))
        assertEquals(listOf(Level.SOFT), v.map { it.level })
        assertTrue(v.single().text, v.single().text.startsWith("Muscu jambes la veille de « Sortie longue » (dimanche 1 nov.) : sortie en endurance"))
        // Sortie longue avec de l'allure : séance clé intense, signalée elle aussi (plus de blocage la veille).
        val pace = facts().planned!!.map { if (it.idInPlan == 202) it.copy(title = "SL 1h30 dont 3 x 10' allure semi") else it }
        val paced = check(strength("20261031", "Muscu jambes"), facts(planned = pace))
        assertEquals(listOf(Level.SOFT), paced.map { it.level })
        assertTrue(paced.single().text, paced.single().text.contains("dommages musculaires"))
    }

    @Test
    fun `muscu jambes le meme jour qu'une seance cle, vigilance, apres la seance`() {
        val v = check(strength("20261105", "Muscu jambes"))
        assertEquals(listOf(Level.SOFT), v.map { it.level })
        assertTrue(v.single().text, v.single().text.startsWith("Muscu jambes le même jour que « Seuil 2 x 15' » : après la séance clé, au moins 3 h d'écart"))
    }

    @Test
    fun `veille de course A, la regle d'affutage seule, sans doublon`() {
        val race = RaceEntity(name = "Jean Moulin", date = "2026-11-29", priority = RacePriority.A)
        val v = check(strength("20261128", "Muscu jambes"), facts(races = listOf(race)))
        assertEquals(listOf(Level.HARD), v.map { it.level })
        assertTrue(v.single().text.startsWith("Muscu jambes lourde à J-1 de Jean Moulin"))
    }

    @Test
    fun `seance cle la veille d'une course ecartee - pas de blocage`() {
        // Course écartée par l'athlète le samedi 31/10 : la VMA du vendredi n'est plus « la veille d'une course ».
        val race = RaceEntity(name = "Cross du quartier", date = "2026-10-31", priority = RacePriority.C)
        val vma = proposed("20261030", "VMA 6 x 1000", intervals)
        assertTrue(check(vma, facts(races = listOf(race))).any { it.level == Level.HARD && it.text.startsWith("Séance clé la veille de Cross du quartier") })
        assertTrue(check(vma, facts(races = listOf(race.copy(dismissed = true)))).none { it.text.startsWith("Séance clé la veille de Cross du quartier") })
    }

    @Test
    fun `seance cle sur des jambes chargees, faites ou prevues la veille, vigilance`() {
        val loaded = listOf(
            MuscleFreshness.ZoneState(MuscleFreshness.Zone.QUADS, LocalDate.of(2026, 10, 31), "Squat : 5 séries, lourd (mer.)"),
            MuscleFreshness.ZoneState(MuscleFreshness.Zone.POSTERIOR, null, null),
            MuscleFreshness.ZoneState(MuscleFreshness.Zone.CALVES, null, null),
            MuscleFreshness.ZoneState(MuscleFreshness.Zone.UPPER, null, null),
        )
        val f = facts().copy(freshness = loaded)
        val friday = legs(check(proposed("20261030", "VMA 6 x 1000", intervals), f))
        assertEquals(listOf(Level.SOFT), friday.map { it.level })
        assertTrue(friday.single().text, friday.single().text.startsWith("Séance clé sur des jambes chargées : quadriceps encore chargés (Squat"))
        // Jambes fraîches le samedi ; sortie longue en endurance ou footing : pas concernés.
        assertTrue(legs(check(proposed("20261031", "VMA 6 x 1000", intervals), f)).isEmpty())
        assertTrue(legs(check(proposed("20261030", "Sortie longue", easyMin(80)), f)).isEmpty())
        assertTrue(legs(check(proposed("20261030", "EF 40'", easyMin(40)), f)).isEmpty())
        // Haut du corps chargé seulement : rien.
        val upper = facts().copy(freshness = listOf(MuscleFreshness.ZoneState(MuscleFreshness.Zone.UPPER, LocalDate.of(2026, 10, 31), "Bench")))
        assertTrue(legs(check(proposed("20261030", "VMA 6 x 1000", intervals), upper)).isEmpty())
        // Muscu jambes prévue la veille (calendrier, ou proposée) : chargées.
        val planned = facts().planned!! + row("2026-10-29", "Muscu jambes", 0.0, 40, 210)
        val withRow = legs(check(proposed("20261030", "VMA 6 x 1000", intervals), facts(planned = planned)))
        assertEquals(listOf(Level.SOFT), withRow.map { it.level })
        assertTrue(withRow.single().text.contains("« Muscu jambes » prévue"))
        val withProposal = legs(check(proposed("20261030", "VMA 6 x 1000", intervals), others = listOf(strength("20261029", "Squat lourd"))))
        assertEquals(listOf(Level.SOFT), withProposal.map { it.level })
        // Prévue le même jour : supposée faite après, rappel de l'ordre.
        val sameDay = facts().planned!! + row("2026-10-30", "Muscu jambes", 0.0, 40, 211)
        val same = legs(check(proposed("20261030", "VMA 6 x 1000", intervals), facts(planned = sameDay)))
        assertEquals(listOf(Level.SOFT), same.map { it.level })
        assertTrue(same.single().text.startsWith("Muscu jambes prévue le même jour"))
    }

    private fun library(date: String, id: String = "481121633940193679") =
        Json.parseToJsonElement("""{"workoutId":"$id","date":"$date"}""").jsonObject

    @Test
    fun `natation de la bibliotheque reconnue par son nom, jamais bloquee, vigilance la veille d'une course A ou B`() {
        val race = RaceEntity(name = "Jean Moulin", date = "2026-11-29", priority = RacePriority.A)
        val names = mapOf("481121633940193679" to "Natation S2", "481121633940193680" to "Muscu haut du corps")
        val swim = PlanRules.parse("scheduleWorkout", library("20261128"), pace, names)!!
        assertEquals(PlanRules.Sport.SWIM, swim.sport)
        assertEquals("Natation S2", swim.name)
        assertFalse(swim.strength)
        assertEquals(
            listOf(Level.SOFT to "Natation la veille de Jean Moulin : séance courte et facile, ou repos."),
            check(swim, facts(races = listOf(race))).map { it.level to it.text },
        )
        // À J-2, plus rien (une séance de bibliothèque inconnue aurait la vigilance muscu) ; course C : rien.
        assertTrue(check(swim.copy(date = LocalDate.of(2026, 11, 27)), facts(races = listOf(race))).isEmpty())
        assertTrue(check(swim, facts(races = listOf(race.copy(priority = RacePriority.C)))).isEmpty())
        // Muscu haut du corps de la bibliothèque (nom lu) : libre avant une course.
        val muscu = PlanRules.parse("scheduleWorkout", library("20261127", "481121633940193680"), pace, names)!!
        assertNull(muscu.sport)
        assertTrue(check(muscu, facts(races = listOf(race))).isEmpty())
    }

    @Test
    fun `bibliotheque sans nom disponible, comportement actuel`() {
        val race = RaceEntity(name = "Jean Moulin", date = "2026-11-29", priority = RacePriority.A)
        val unknown = PlanRules.parse("scheduleWorkout", library("20261127"), pace, mapOf("999999999999" to "Natation S1"))!!
        assertNull(unknown.sport)
        assertEquals("", unknown.name)
        assertTrue(check(unknown, facts(races = listOf(race))).single().let { it.level == Level.SOFT && it.text.startsWith("Séance de la bibliothèque") })
    }

    @Test
    fun `seance creee au nom de natation, hors volume de course et jamais cle`() {
        val swim = PlanRules.parse("createScheduledWorkout", args("20261104", "Natation 10 x 100 m", "$intervals,${easyM(20000)}", sport = 0), pace)!!
        assertEquals(PlanRules.Sport.SWIM, swim.sport)
        assertFalse(swim.key)
        assertEquals(PlanRules.Sport.SWIM, PlanRules.parse("createScheduledWorkout", args("20261104", "Piscine", easyM(1500), sport = 3), pace)!!.sport)
        // 26 km « nagés » : ni sortie trop longue ni hausse de volume.
        assertTrue(check(swim, facts(chronicTl = 100.0)).isEmpty())
        val run = proposed("20261104", "EF 50'", easyMin(50))
        assertEquals(check(run), check(run, others = listOf(swim)))
    }

    @Test
    fun `noms de la bibliotheque COROS par workoutId, en JSON ou en texte`() {
        assertEquals(
            mapOf("481121633940193679" to "Natation S1", "481121633940193680" to "Muscu"),
            PlanRules.libraryNames("""{"workouts":[{"id":"481121633940193679","name":"Natation S1"},{"workoutId":481121633940193680,"workoutName":"Muscu"}]}"""),
        )
        val blocks = """
            Workout Library
            ==========

            Natation S1
            Workout ID: 481121633940193679
            Sport: Pool Swim

            Name: Muscu haut du corps
            ID: 481121633940193680
        """.trimIndent()
        assertEquals(
            mapOf("481121633940193679" to "Natation S1", "481121633940193680" to "Muscu haut du corps"),
            PlanRules.libraryNames(blocks),
        )
        val list = """
            Workouts:
            1. Natation S3 (ID: 481121633940193681)
            2. Renfo gainage - workoutId 481121633940193682
        """.trimIndent()
        assertEquals(
            mapOf("481121633940193681" to "Natation S3", "481121633940193682" to "Renfo gainage"),
            PlanRules.libraryNames(list),
        )
        assertTrue(PlanRules.libraryNames("Aucune séance").isEmpty())
        // Format réel du MCP officiel (sonde du 24/11/2026) : la natation doit rester reconnaissable par son nom.
        val real = """
            Workout Library
            ========================
            Total workouts: 2

            1. Haut du corps 2 [Strength] [custom]
               Workout ID: 481121694069735525
               Estimated Time: 46:34
               Sets: 26
               Created: 2026-10-18 10:06:19 | Updated: 2026-10-18 10:06:19

            2. Natation S1 - Éducatifs + 6x60 crawl [Swimming] [custom]
               Workout ID: 481121694069735526
               Estimated Time: 32:00
        """.trimIndent()
        val names = PlanRules.libraryNames(real)
        assertTrue(names.toString(), names["481121694069735525"]!!.startsWith("Haut du corps 2"))
        assertTrue(names.toString(), names["481121694069735526"]!!.startsWith("Natation S1"))
    }

    @Test
    fun `velo - sortie intense ou de 2 h la veille d'une seance cle signalee, jamais bloquee`() {
        fun bike(name: String, min: Int) = PlanRules.parse("createScheduledWorkout", args("20261104", name, easyMin(min), sport = 2), pace)!!
        // Seuil prévu le jeudi 5/11 : vélo le mercredi 4/11.
        listOf(bike("Vélo fractionné 5 x 4'", 60), bike("Vélo endurance", 130)).forEach { p ->
            val v = check(p)
            assertEquals(p.name, listOf(Level.SOFT), v.map { it.level })
            assertTrue(v.first().text, v.first().text.contains("la veille de « Seuil 2 x 15' »"))
        }
        assertEquals(emptyList<PlanRules.Violation>(), check(bike("Vélo tranquille", 60)))
        // Semaine de récup de la charpente : 1 h 30 au plus, facile.
        val recovery = facts(planned = emptyList()).copy(
            frame = listOf(FrameWeekEntity(frameId = 1, weekStart = "2026-11-02", phase = "BASE", deload = true, targetKm = 24.0, longRunMaxMin = 70, keys = "THRESHOLD,LONG", why = "")),
        )
        assertEquals(emptyList<PlanRules.Violation>(), check(bike("Vélo endurance", 90), recovery))
        listOf(bike("Vélo endurance", 91), bike("Vélo fractionné 5 x 4'", 60)).forEach { p ->
            assertEquals(p.name, listOf(PlanRules.Violation(Level.SOFT, "Semaine de récup : vélo facile, 1 h 30 au plus.")), check(p, recovery))
        }
        // Séance clé de course le lendemain d'une sortie vélo intense déjà prévue : vigilance seulement.
        val planned = facts().planned!! + row("2026-11-04", "Vélo fractionné 4 x 8'", 30.0, 90, 401)
        val seuil = proposed("20261105", "Seuil 3 x 10'", intervals, idInPlan = "302")
        val v = check(seuil, facts(planned = planned))
        assertTrue(v.toString(), v.any { it.level == Level.SOFT && it.text.contains("lendemain de « Vélo fractionné 4 x 8' » (vélo)") })
        assertFalse(v.toString(), v.any { it.level == Level.HARD && it.text.contains("Vélo") })
    }

    @Test
    fun `sport non reconnu - jamais valide en silence`() {
        val yoga = PlanRules.parse("createScheduledWorkout", args("20261104", "Yoga", easyMin(45), sport = 99), pace)!!
        assertEquals(listOf(PlanRules.Violation(Level.SOFT, PlanRules.UNKNOWN_SPORT)), check(yoga))
    }

    @Test
    fun `30-30 et 15-15 - du fractionne, pas des lignes droites`() {
        fun group(effort: Int, recovery: Int, repeats: Int) = """{"intervalGroup":true,"repeats":$repeats,"sets":[
            {"sectionType":2,"targetType":2,"targetValue":$effort,"intensityType":2,"intensityValueStart":200,"intensityValueEnd":210},
            {"sectionType":3,"targetType":2,"targetValue":$recovery,"intensityType":2,"sectionIntensity":1}]}"""
        assertTrue(proposed("20261104", "Footing et 30/30", "${easyMin(20)},${group(30, 30, 10)}").key)
        assertTrue(proposed("20261104", "Footing et 15/15", "${easyMin(20)},${group(15, 15, 16)}").key)
        // Lignes droites : 6 × 20 s, 1 min de récupération ; plus de 10 répétitions, du fractionné même bien récupéré.
        assertFalse(proposed("20261104", "Footing et lignes droites", "${easyMin(40)},${group(20, 60, 6)}").key)
        assertTrue(proposed("20261104", "Footing et accélérations", "${easyMin(40)},${group(20, 60, 12)}").key)
        // Séance clé : bloquée la veille d'une course, comme tout fractionné.
        val race = RaceEntity(name = "10 km de test", date = "2026-11-05", priority = RacePriority.B)
        val v = check(proposed("20261104", "Footing et 30/30", "${easyMin(20)},${group(30, 30, 10)}"), facts(races = listOf(race)))
        assertTrue(v.toString(), v.any { it.level == Level.HARD && it.text.startsWith("Séance clé la veille de 10 km de test") })
    }

    @Test
    fun `semaine d'une course A - la course n'entre pas dans le volume de la semaine`() {
        val week = FrameWeekEntity(frameId = 1, weekStart = "2026-11-02", phase = "TAPER", targetKm = 20.0, longRunMaxMin = 60, keys = "RACE", why = "")
        val planned = listOf(
            row("2026-10-29", "EF 50'", 8.0, 60, 201),
            row("2026-11-03", "EF 45'", 8.0, 60, 301),
            row("2026-11-08", "Semi de Lyon", 21.1, 250, 303),
        )
        val race = RaceEntity(name = "Semi de Lyon", date = "2026-11-08", priority = RacePriority.A)
        val footing = proposed("20261105", "EF 40'", easyM(7000))
        val withRace = facts(planned = planned, races = listOf(race)).copy(frame = listOf(week))
        assertEquals(emptyList<Level>(), check(footing, withRace).filter { it.text.contains("Volume") }.map { it.level })
        // Même calendrier sans course A déclarée : les 21 km comptent, la cible de 20 km est dépassée.
        val noRace = facts(planned = planned).copy(frame = listOf(week))
        assertTrue(check(footing, noRace).any { it.level == Level.HARD && it.text.startsWith("Volume de course de la semaine") })
    }

    @Test
    fun `reprise - sans course depuis 30 jours, sortie plafonnee a la moitie de la plus longue des 90 jours`() {
        // Dernière course il y a 40 jours : hors des 30 jours, la règle des 10 % n'a plus de référence.
        val idle = facts(planned = emptyList()).copy(done = listOf(PlanRules.Done(today.minusDays(40), run = true, km = 20.0, key = true)), longRun90Km = 20.0)
        val long = proposed("20261101", "Sortie longue", easyM(12_000))
        val v = check(long, idle)
        assertTrue(v.toString(), v.any {
            it.level == Level.HARD && it.text == "Sortie de 12,0 km sans course depuis 30 jours : en reprise, reste sous 10,0 km " +
                "(la moitié de la plus longue sortie des 90 derniers jours, 20,0 km)."
        })
        // À la moitié exactement, ou en dessous : rien à redire.
        assertTrue(check(proposed("20261101", "Footing", easyM(10_000)), idle).none { it.text.contains("en reprise") })
        assertTrue(check(proposed("20261101", "Footing", easyM(6_000)), idle).none { it.text.contains("en reprise") })
    }

    @Test
    fun `reprise - aucune course sur 90 jours, sortie plafonnee a 8 km`() {
        val never = facts(planned = emptyList()).copy(done = emptyList(), longRun90Km = null)
        val v = check(proposed("20261101", "Sortie longue", easyM(9_000)), never)
        assertTrue(v.toString(), v.any {
            it.level == Level.HARD && it.text == "Sortie de 9,0 km sans course depuis 30 jours : en reprise, reste sous 8,0 km (aucune course sur les 90 derniers jours)."
        })
        assertTrue(check(proposed("20261101", "Footing", easyM(8_000)), never).none { it.text.contains("en reprise") })
    }

    @Test
    fun `reprise - plafond qui monte de 10 pourcent par semaine pour une seance ecrite d'avance`() {
        val idle = facts(planned = emptyList()).copy(done = emptyList(), longRun90Km = 20.0)
        fun inDays(days: Long, m: Int) = proposed(today.plusDays(days).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), "Sortie longue", easyM(m))
        // Dans 3 semaines : 10 km × 1,1³ = 13,3 km. 13 km passe, 14 km non.
        assertTrue(check(inDays(21, 13_000), idle).none { it.text.contains("en reprise") })
        val v = check(inDays(21, 14_000), idle)
        assertTrue(v.toString(), v.any { it.level == Level.HARD && it.text.contains("reste sous 13,3 km") && it.text.endsWith(", +10 % par semaine d'ici là).") })
        // La même sortie cette semaine reste bloquée à 10 km.
        assertTrue(check(inDays(3, 13_000), idle).any { it.level == Level.HARD && it.text.contains("reste sous 10,0 km") })
    }

    @Test
    fun `reprise - journal d'activites vide, plafond signale sans bloquer`() {
        // Installation récente, COROS jamais lu : « aucune course » n'est pas un fait, seulement une absence de données.
        val unread = facts(planned = emptyList()).copy(done = emptyList(), longRun90Km = null, activitiesKnown = false)
        val v = check(proposed("20261101", "Sortie longue", easyM(9_000)), unread)
        assertTrue(v.toString(), v.none { it.level == Level.HARD && it.text.contains("en reprise") })
        assertTrue(v.toString(), v.any { it.level == Level.SOFT && it.text.contains("en reprise, reste sous 8,0 km") && it.text.endsWith("plafond à confirmer une fois COROS lu.") })
    }

    @Test
    fun `reprise - plus longue course lue dans le journal d'activites, hors aujourd'hui et hors autres sports`() {
        fun activity(id: String, date: LocalDate, sport: String, km: Double?) =
            com.timot.coroscoach.data.db.ActivityLogEntity(id, date.toString(), sport, "t", 3000, km)
        val log = listOf(
            activity("1", today.minusDays(60), "Outdoor Run", 18.0),
            activity("2", today.minusDays(45), "Outdoor Run", 12.0),
            activity("3", today.minusDays(50), "Road Bike", 80.0),
            activity("4", today, "Outdoor Run", 25.0),
            activity("5", today.minusDays(40), "Outdoor Run", null),
        )
        assertEquals(18.0, longestRun(log, today)!!, 0.0)
        assertEquals(null, longestRun(log.filter { it.sport == "Road Bike" }, today))
        assertEquals(null, longestRun(emptyList(), today))
    }

    @Test
    fun `reprise - une course recente suffit, pas de plafond de reprise pour une seance lointaine`() {
        // Course il y a 20 jours, séance proposée dans 25 jours : sa fenêtre de 30 jours est vide, mais l'athlète court.
        val active = facts(planned = emptyList()).copy(done = listOf(PlanRules.Done(today.minusDays(20), run = true, km = 14.0, key = true)), longRun90Km = 14.0)
        val far = proposed(today.plusDays(25).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), "Sortie longue", easyM(15_000))
        assertTrue(check(far, active).none { it.text.contains("en reprise") })
    }

    @Test
    fun `reprise - volume de la semaine sans reference signale des la deuxieme sortie`() {
        val idle = facts(planned = emptyList()).copy(done = emptyList(), longRun90Km = 20.0)
        val first = proposed("20261101", "Footing", easyM(5_000))
        assertTrue(check(first, idle).none { it.text.contains("sans référence") })
        val v = PlanRules.check(first, listOf(proposed("20261031", "Footing", easyM(5_000))), idle)
        assertTrue(v.toString(), v.any { it.level == Level.SOFT && it.text.contains("volume sans référence donc non contrôlé") })
    }
}
