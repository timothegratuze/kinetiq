package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Correcteur des écritures COROS, sans IA : chaque séance proposée (par le coach ou par Argon) est lue dans ses
 * arguments, puis confrontée à ce qui a été fait et à ce qui est déjà prévu.
 * - Bloquant (renvoyé à l'IA, pas de carte) : date hors du calendrier modifiable, séance clé la veille d'une course ou
 *   collée à une autre séance clé (sauf, charpente ultra, deux sorties longues en endurance enchaînées la semaine où
 *   elle les prévoit ; jamais trois jours de suite ; une simulation de backyard peut compter une boucle de plus que
 *   la plus longue sortie et aller jusqu'à 6 boucles au-delà du plafond de sortie longue), sortie de plus de 10 % au-dessus de la plus longue des 30 jours (Frandsen 2025,
 *   BJSM).
 * - Charpente (semaine de la proposition, telle qu'ajustée par Argon) : séance au-delà du plafond de sortie longue, ou
 *   volume de la semaine au-delà de la cible de plus de 10 %, bloqués ; un ajustement passe d'abord par
 *   `adjust_week_targets`, borné par [AdjustTargets]. Allure de plus de 15 % plus rapide que le seuil sur une fraction
 *   de plus de 200 m ou 30 s : bloquée (allure inventée).
 * - Vigilance (bandeau sur la carte) : volume à plus de 10 % (et à plus de 20 %, limite rappelée), charge à 1,3
 *   (et à 1,5) : choix de l'athlète du 02/12/2026, ces seuils n'ayant pas d'appui solide (ratio aigu/chronique de
 *   Gabbett 2016 critiqué par Impellizzeri 2020 ; hausses de volume associées aux blessures surtout chez le débutant,
 *   Nielsen 2014) ; deux hausses la même semaine (volume,
 *   sortie longue, intensité), 4e semaine de hausse de suite (cycle 3:1), distance non vérifiable, échauffement ou
 *   récupération plus rapide que l'endurance, cibles ajustées par Argon (avec sa raison).
 * - Muscu jambes lourde (nom lu par [MuscleFreshness.legsOf]) à moins de [STRENGTH_TAPER_DAYS_A] + 1 jours d'une course
 *   A, ou de [STRENGTH_TAPER_DAYS_B] + 1 jours d'une course B : bloquée. Aucune source ne chiffre ce délai : choix de
 *   l'athlète du 02/12/2026. Haut du corps, gainage et mobilité : libres. Séance déjà prévue qu'on déplace ou modifie,
 *   nom ambigu (« Muscu ») ou séance de la bibliothèque (contenu inconnu) : vigilance.
 * - Muscu jambes la veille d'une séance clé : vigilance (choix de l'athlète du 02/12/2026). La méta-analyse de Burt,
 *   Doma et Connor (Science & Sports, en ligne en 2022) montre une course au-dessus de 75 % de VO2max dégradée 24 à 48 h
 *   après des protocoles de dommages musculaires, pas après une séance de force classique. Le même jour qu'une séance
 *   clé : vigilance, à faire après elle (au moins 3 h, Schumann 2022 ; 6 h si possible). Séance clé intense sur des
 *   jambes chargées (muscu faite, [Facts.freshness], ou prévue avant) : vigilance, le ressenti prime.
 * - Natation (nom de séance, retrouvé dans la bibliothèque COROS par le workoutId pour `scheduleWorkout`, ou sport
 *   COROS 3) : jamais bloquée ni comptée dans le volume de course ; vigilance la veille d'une course A ou B.
 * Seule la hausse apportée par la proposition compte : une séance qui allège n'est jamais bloquée.
 */
object PlanRules {
    enum class Level { HARD, SOFT }

    data class Violation(val level: Level, val text: String)

    enum class Sport { RUN, BIKE, SWIM }

    /** Séance proposée, lue dans les arguments d'une écriture datée. */
    data class Proposed(
        val tool: String,
        val date: LocalDate,
        val name: String = "",
        /** null : séance de la bibliothèque au nom inconnu ou sport non vérifié (muscu…). */
        val sport: Sport? = null,
        val seconds: Int? = null,
        val km: Double? = null,
        val key: Boolean = false,
        /** idInPlan de la séance remplacée (mise à jour). */
        val replaces: String? = null,
        /** Section libre, au dénivelé ou allure inconnue : durée ou distance incomplète. */
        val partial: Boolean = false,
        /** Allure absolue la plus rapide (s/km) d'une section de travail, lignes droites exclues. */
        val fastestSec: Int? = null,
        /** Allure absolue la plus rapide d'un échauffement, d'une récupération ou d'un retour au calme. */
        val easyFastestSec: Int? = null,
        /** Séance de muscu (sport COROS 4 ou nom de séance de force). */
        val strength: Boolean = false,
        /** Fractions ou section intense : pas une simple sortie en endurance. */
        val intense: Boolean = false,
        /**
         * Muscu (ou séance de la bibliothèque) d'après son nom : vrai si elle charge les jambes, faux sinon, null si le
         * nom ne le dit pas ([MuscleFreshness.legsOf]). Null pour une séance d'endurance.
         */
        val legs: Boolean? = null,
    )

    /** Séance faite (journal des activités). */
    data class Done(val date: LocalDate, val run: Boolean, val km: Double, val key: Boolean, val tl: Int? = null)

    data class Facts(
        val today: LocalDate,
        val done: List<Done>,
        /** Séances du calendrier COROS à partir d'aujourd'hui ; null s'il n'a pas pu être lu. */
        val planned: List<PlanRow>?,
        val races: List<RaceEntity>,
        /** Dernier jour du calendrier COROS vraiment lu, quand une relecture plus loin a échoué ; null : tout est lu. */
        val plannedUntil: LocalDate? = null,
        /** Allure moyenne des courses des 4 dernières semaines (s/km), pour les sections au temps. */
        val runPaceSec: Double? = null,
        /** Charge COROS par minute de course, pour estimer celle d'une séance proposée. */
        val tlPerMin: Double? = null,
        /** Charge COROS hebdo moyenne des 4 dernières semaines. */
        val chronicTl: Double? = null,
        /** Plus longue sortie (km) des [RETURN_HISTORY_DAYS] jours avant aujourd'hui ; null sans aucune course. */
        val longRun90Km: Double? = null,
        /** Faux quand le journal d'activités est vide sur cette période : rien n'a peut-être encore été lu dans COROS. */
        val activitiesKnown: Boolean = true,
        /** Semaines de la charpente active. */
        val frame: List<com.timot.coroscoach.data.db.FrameWeekEntity> = emptyList(),
        val paces: PaceCalibration.PaceSet? = null,
        /** Fraîcheur musculaire du jour (muscu faite), pour les séances clés sur des jambes chargées. */
        val freshness: List<MuscleFreshness.ZoneState> = emptyList(),
    )

    /** Marge sur le plafond de sortie longue (durées estimées) et sur la cible de volume de la charpente. */
    const val LONG_CAP_MARGIN_MIN = 5
    const val FRAME_VOLUME_TOLERANCE = 1.10
    const val FRAME_VOLUME_SLACK_KM = 2.0

    /** Allure plus rapide que 85 % du temps au km au seuil sur une vraie fraction : invraisemblable. */
    const val FASTEST_RATIO = 0.85
    /**
     * Bas de la zone facile : 122 % du temps au km au seuil, au-dessus du bas de l'endurance de Friel (114 %) pour
     * caler le facile sur ~70 % de la FC max. Repère commun au classement de l'intensité ([IntensityMix]), au footing
     * de remplacement ([LegSwitch]) et à l'alerte du plan ; [FrameFlow.EASY_RATIO] en est le milieu de zone.
     */
    const val EASY_RATIO = 1.22

    const val MAX_DAYS_AHEAD = 90L
    const val LONG_RUN_RISE = 1.10

    /** Semaines avec une course prévue, dans les 30 jours avant une séance lointaine, à partir desquelles le calendrier dit la progression. */
    private const val PLANNED_WEEKS = 3

    /** Reprise (aucune course depuis 30 jours) : historique regardé pour retrouver une référence. */
    const val RETURN_HISTORY_DAYS = 90L

    /** Reprise : part de la plus longue sortie de l'historique à ne pas dépasser. */
    const val RETURN_LONG_SHARE = 0.5

    /** Reprise sans aucune course dans l'historique : sortie plafonnée à cette distance. */
    const val RETURN_LONG_KM = 8.0
    const val VOLUME_HARD = 1.20
    const val VOLUME_SOFT = 1.10

    /** Petits volumes : quelques km de plus ne sont pas un pic. */
    const val VOLUME_SLACK_KM = 3.0

    /** Semaines de hausse de suite avant une semaine allégée (cycle 3:1). */
    const val RISING_WEEKS = 4

    /**
     * Lignes droites : effort court (au plus [STRIDE_SECONDS] ou [STRIDE_METERS]), peu répété ([STRIDE_MAX_REPEATS]
     * au plus) et récupération nettement plus longue que l'effort (plus de [STRIDE_RECOVERY_RATIO] fois). Un 30/30 ou
     * un 15/15 (récupération égale à l'effort) est du fractionné : séance clé, soumise aux règles de veille de course et
     * de séances clés collées (choix à valider). La règle d'allure reste réservée aux efforts plus longs : un 30/30 se
     * court à VMA, plus vite que le seuil + 15 %.
     */
    private const val STRIDE_SECONDS = 30
    private const val STRIDE_METERS = 200
    private const val STRIDE_MAX_REPEATS = 10
    private const val STRIDE_RECOVERY_RATIO = 1.5

    /** Sortie vélo longue : signalée la veille d'une séance clé de course (choix de l'athlète du 02/12/2026). */
    const val BIKE_LONG_SECONDS = 2 * 3600

    const val UNKNOWN_SPORT = "Sport non contrôlé par le correcteur de l'app (ni course, ni vélo, ni natation, ni muscu reconnus) : " +
        "relis la séance avant de valider."

    /** Répétition assez longue pour être de l'endurance découpée (une boucle de backyard fait 6,7 km). */
    private const val LONG_REPEAT_METERS = 5_000
    private const val LONG_REPEAT_SECONDS = 30 * 60

    /** Marge sur « une boucle de plus » : la plus longue sortie est mesurée au GPS, pas au mètre près. */
    private const val SIMULATION_SLACK_KM = 0.5

    /** Nom d'une simulation de backyard : boucles en repartant à l'heure pile. */
    private val SIMULATION = Regex("""\b(simulation|backyard|boucles?)\b""", RegexOption.IGNORE_CASE)

    /** Zone COROS (seuil = 4) et pourcentage du seuil (FC ou vitesse) à partir desquels une section est intense. */
    private const val HARD_ZONE = 4
    private const val HARD_PERCENT = 90

    private const val LIBRARY = "scheduleWorkout"

    /** Code de sport COROS de la natation. */
    private const val SWIM_TYPE = 3
    private val DATED = setOf("createScheduledWorkout", "updateScheduledWorkout", LIBRARY)

    /** Muscu jambes lourde : pas dans les [STRENGTH_TAPER_DAYS_A] jours avant une course A (J-6 permis) ; choix de l'athlète. */
    const val STRENGTH_TAPER_DAYS_A = 5L

    /** Muscu jambes lourde : pas dans les [STRENGTH_TAPER_DAYS_B] jours avant une course B (J-3 permis) ; choix de l'athlète. */
    const val STRENGTH_TAPER_DAYS_B = 2L
    private val STRENGTH_TYPES = setOf(4, 402)
    private val STRENGTH = Regex("""\b(muscu\w*|renfo\w*|strength|ppg|squats?|soulev[ée]|deadlift|fentes?|pliom[ée]trie|plyo\w*)\b""", RegexOption.IGNORE_CASE)

    /** Mot d'une séance lourde : un nom mixte (« Renfo jambes + gainage ») reste lourd. */
    private val HEAVY_STRENGTH = Regex("""\b(muscu\w*|strength|squats?|soulev[ée]|deadlift|fentes?|pliom[ée]trie|plyo\w*|jambes|force|lourde?s?|presse|halt[ée]ro\w*)\b""", RegexOption.IGNORE_CASE)
    private val LIGHT_STRENGTH = Regex("""\b(gainage|core|mobilit[ée]|[ée]tirements?|stretching|souplesse|activation|pr[ée]vention|proprioception|yoga|l[ée]g[eè]re?)\b""", RegexOption.IGNORE_CASE)
    private val COROS_DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)

    fun dated(tool: String): Boolean = tool in DATED

    fun monday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonElement.int(): Int? = (this as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.roundToInt() }

    private class Totals {
        var seconds = 0.0
        var meters = 0.0

        /** Distance prêtée aux récupérations au temps (supposées trottinées). */
        var recoveryMeters = 0.0
        var partial = false
        var intervals = false

        /** Répétitions courtes ou intenses : de vraies fractions, pas les boucles en endurance d'une simulation. */
        var fractions = false
        var hard = false
        var fastest: Int? = null
        var easyFastest: Int? = null
    }

    /**
     * Séance lue dans les arguments d'une écriture datée ; null sans date lisible (COROS refusera l'écriture lui-même).
     * Durée et distance additionnent les sections, répétitions comprises ; une section au temps est convertie en
     * distance à son allure absolue, sinon à [runPaceSec].
     */
    fun parse(tool: String, args: JsonObject, runPaceSec: Double?, library: Map<String, String> = emptyMap()): Proposed? {
        if (tool !in DATED) return null
        val date = args["date"]?.text()?.let { runCatching { LocalDate.parse(it, COROS_DATE) }.getOrNull() } ?: return null
        val replaces = args["idInPlan"]?.text()
        val course = args["course"] as? JsonObject
        if (course == null) {
            // Séance de la bibliothèque : seul son nom, retrouvé par le workoutId, dit si c'est de la natation.
            val name = args["workoutId"]?.text()?.let { library[it] }?.trim().orEmpty()
            val swimming = swim(name)
            return Proposed(tool, date, name = name, sport = Sport.SWIM.takeIf { swimming }, replaces = replaces, legs = if (swimming) null else MuscleFreshness.legsOf(name))
        }
        val name = course["courseName"]?.text().orEmpty()
        val sport = when (course["sportType"]?.int()) {
            1, 5 -> Sport.RUN
            2 -> Sport.BIKE
            SWIM_TYPE -> Sport.SWIM
            else -> Sport.SWIM.takeIf { swim(name) }
        }
        val strength = sport == null && (course["sportType"]?.int() in STRENGTH_TYPES || STRENGTH.containsMatchIn(name))
        val t = Totals()
        val sections = course["sections"] as? JsonArray
        if (sections.isNullOrEmpty()) t.partial = true else walk(sections, 1, runPaceSec.takeIf { sport == Sport.RUN }, t)
        val seconds = t.seconds.roundToInt().takeIf { it > 0 }
        val key = (sport == Sport.RUN || sport == Sport.BIKE) && (KeySession.matches(name, seconds, runOrBike = true) || t.intervals || t.hard)
        // Simulation de backyard : la pause entre deux boucles se passe à l'arrêt, elle ne compte pas en distance.
        val meters = if (SIMULATION.containsMatchIn(name) && !t.fractions && !t.hard) t.meters - t.recoveryMeters else t.meters
        return Proposed(
            tool = tool,
            date = date,
            name = name,
            sport = sport,
            seconds = seconds,
            km = (meters / 1000).takeIf { it > 0 && !t.partial },
            key = key,
            replaces = replaces,
            partial = t.partial,
            fastestSec = t.fastest,
            easyFastestSec = t.easyFastest,
            strength = strength,
            intense = t.fractions || t.hard,
            legs = if (strength) MuscleFreshness.legsOf(name) else null,
        )
    }

    /** Nom de séance de muscu (mots du correcteur : squat, soulevé, fentes, renfo…). */
    fun strengthName(name: String): Boolean = STRENGTH.containsMatchIn(name)

    /** Séance du calendrier COROS lue comme de la muscu : catégorie de l'onglet Plan, ou nom de séance de force. */
    fun strengthRow(row: PlanRow): Boolean = strengthTitle(row.title)

    /** Comme [strengthRow], d'après le seul nom : accueil, widget et Plan proposent « Démarrer » pour les mêmes séances. */
    fun strengthTitle(title: String): Boolean = PlanView.category(title) == DashboardStats.SportCategory.STRENGTH || strengthName(title)

    /**
     * Charge projetée de la muscu jambes prévue : séances du calendrier ([rows], datées) et propositions en attente
     * ([proposals]) lues par leur nom ([MuscleFreshness.plannedLoads]).
     */
    fun plannedLegLoads(rows: List<PlanRow>, proposals: List<Proposed> = emptyList()): List<MuscleFreshness.Load> =
        rows.filter(::strengthRow).flatMap { r ->
            val date = r.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@flatMap emptyList()
            MuscleFreshness.plannedLoads(r.title, date)
        } + proposals.filter { (it.strength || it.tool == LIBRARY) && it.legs == true }.flatMap { MuscleFreshness.plannedLoads(it.name, it.date) }

    /** Nom de séance de natation, d'après les mêmes mots que l'onglet Plan. */
    fun swim(name: String): Boolean =
        name.isNotBlank() && PlanView.category(PlanRow(name, null, "")) == DashboardStats.SportCategory.SWIM

    private val LIBRARY_ID = Regex("""\b\d{9,}\b""")
    private val LIBRARY_ID_KEYS = listOf("workoutId", "id", "programId")
    private val LIBRARY_NAME_KEYS = listOf("name", "workoutName", "title", "courseName")
    private val NAME_LINE = Regex("""^(?:workout\s*)?(?:name|nom|title)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val ID_LABEL = Regex("""\b(?:workout\s*id|workoutId|id)\s*[:=#]?\s*(?=\d{9,})""", RegexOption.IGNORE_CASE)
    private val LIST_MARK = Regex("""^(\d+[.)]|[-*•])\s+""")
    private val EMPTY_BRACKETS = Regex("""\(\s*\)|\[\s*]""")
    private val SPACES = Regex("""\s+""")

    /** Ligne `Clé: valeur` sans nom (identifiant, sport, durée…) : jamais prise pour un nom. */
    private val FIELD_LINE = Regex(
        """^(?:workout\s*id|workoutId|id|sport(?:\s*type)?|duration|distance|load|estimated time|editable via mcp|type)\s*[:=].*$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Noms des séances de la bibliothèque COROS (réponse de `queryWorkoutLibrary`), par workoutId. Réponse JSON : objets
     * portant un identifiant et un nom. Réponse texte : blocs séparés par des lignes vides, nom en ligne `Name:` ou
     * première ligne du bloc ; une ligne par séance quand un bloc en liste plusieurs. Vide si rien n'est lisible.
     */
    fun libraryNames(text: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.getOrNull()
        if (root is JsonObject || root is JsonArray) {
            libraryJson(root, out)
            return out
        }
        val blocks = text.lines().map { it.trim() }
            .fold(mutableListOf(mutableListOf<String>())) { acc, line ->
                if (line.isEmpty()) acc.add(mutableListOf()) else acc.last().add(line)
                acc
            }
            .filter { it.isNotEmpty() }
        for (block in blocks) {
            val ids = block.flatMap { line -> LIBRARY_ID.findAll(line).map { it.value }.toList() }.distinct()
            if (ids.size == 1) {
                val name = block.firstNotNullOfOrNull { NAME_LINE.find(it)?.groupValues?.get(1)?.trim() }
                    ?: block.firstNotNullOfOrNull { line -> cleanName(line).takeIf { it.isNotEmpty() } }
                name?.let { out.putIfAbsent(ids.single(), it) }
            } else if (ids.size > 1) {
                block.forEach { line ->
                    val id = LIBRARY_ID.findAll(line).map { it.value }.toList().singleOrNull() ?: return@forEach
                    cleanName(line).takeIf { it.isNotEmpty() }?.let { out.putIfAbsent(id, it) }
                }
            }
        }
        return out
    }

    private fun libraryJson(e: JsonElement, out: MutableMap<String, String>) {
        when (e) {
            is JsonObject -> {
                val id = LIBRARY_ID_KEYS.firstNotNullOfOrNull { e[it]?.text() }
                val name = LIBRARY_NAME_KEYS.firstNotNullOfOrNull { e[it]?.text() }
                if (id != null && name != null) out.putIfAbsent(id, name.trim())
                e.values.forEach { libraryJson(it, out) }
            }
            is JsonArray -> e.forEach { libraryJson(it, out) }
            else -> Unit
        }
    }

    /** Ligne d'une séance sans son identifiant, ses étiquettes ni sa ponctuation de liste ; vide pour une ligne de champ. */
    private fun cleanName(line: String): String {
        if (FIELD_LINE.matches(line)) return ""
        return line.replace(ID_LABEL, " ").replace(LIBRARY_ID, " ").replace(LIST_MARK, "").replace(EMPTY_BRACKETS, " ")
            .replace(SPACES, " ").trim(' ', '-', '–', '|', ':', '·', '•', '*', ',', ';')
    }

    private fun walk(sections: JsonArray, times: Int, pace: Double?, t: Totals) {
        for (element in sections) {
            val s = element as? JsonObject ?: continue
            val sets = s["sets"] as? JsonArray
            if (sets != null || (s["intervalGroup"] as? JsonPrimitive)?.booleanOrNull == true) {
                val repeats = s["repeats"]?.int() ?: 1
                val children = sets.orEmpty().filterIsInstance<JsonObject>()
                walk(sets ?: JsonArray(emptyList()), times * repeats, pace, t)
                // Efforts courts : lignes droites, sauf en fractionné court (30/30, 15/15), qui fait une séance clé.
                val strides = strideGroup(children, repeats)
                val work = if (repeats >= 2) children.filter { isWork(it) && !(strides && isStride(it)) } else emptyList()
                if (work.isNotEmpty()) t.intervals = true
                // Longues répétitions en endurance (boucles d'une simulation de backyard) : pas des fractions.
                if (work.any { !isLongEasy(it) }) t.fractions = true
                continue
            }
            val value = s["targetValue"]?.int()
            val own = ownPace(s) ?: pace
            when {
                value == null || value <= 0 -> t.partial = true
                s["targetType"]?.int() == 1 -> {
                    t.meters += value.toDouble() * times
                    if (own != null) t.seconds += value / 1000.0 * own * times else t.partial = true
                }
                s["targetType"]?.int() == 2 -> {
                    t.seconds += value.toDouble() * times
                    if (own != null) {
                        val meters = value / own * 1000 * times
                        t.meters += meters
                        if (s["sectionType"]?.int() == 3) t.recoveryMeters += meters
                    } else {
                        t.partial = true
                    }
                }
                else -> t.partial = true
            }
            if (isWork(s) && intense(s)) t.hard = true
            absolutePace(s)?.let { pace ->
                when (s["sectionType"]?.int()) {
                    2 -> if (!isStride(s)) t.fastest = minOf(t.fastest ?: pace, pace)
                    1, 3, 4 -> t.easyFastest = minOf(t.easyFastest ?: pace, pace)
                }
            }
        }
    }

    private fun isWork(s: JsonObject) = s["sectionType"]?.int() == 2

    /** Répétition d'au moins [LONG_REPEAT_METERS] ou [LONG_REPEAT_SECONDS], hors zone intense : de l'endurance découpée. */
    private fun isLongEasy(s: JsonObject): Boolean {
        val value = s["targetValue"]?.int() ?: return false
        val long = when (s["targetType"]?.int()) {
            1 -> value >= LONG_REPEAT_METERS
            2 -> value >= LONG_REPEAT_SECONDS
            else -> false
        }
        return long && !intense(s)
    }

    /**
     * Groupe répété dont les efforts courts restent des lignes droites : au plus [STRIDE_MAX_REPEATS] répétitions et
     * aucune récupération du groupe (même unité) au plus [STRIDE_RECOVERY_RATIO] fois l'effort.
     */
    private fun strideGroup(children: List<JsonObject>, repeats: Int): Boolean {
        if (repeats > STRIDE_MAX_REPEATS) return false
        val recoveries = children.filter { it["sectionType"]?.int() == 3 }
        return children.filter(::isWork).none { w ->
            val type = w["targetType"]?.int()
            val effort = w["targetValue"]?.int()?.takeIf { it > 0 } ?: return@none false
            recoveries.any { r -> r["targetType"]?.int() == type && (r["targetValue"]?.int() ?: Int.MAX_VALUE) <= effort * STRIDE_RECOVERY_RATIO }
        }
    }

    private fun isStride(s: JsonObject): Boolean {
        val value = s["targetValue"]?.int() ?: return false
        return when (s["targetType"]?.int()) {
            1 -> value <= STRIDE_METERS
            2 -> value <= STRIDE_SECONDS
            else -> false
        }
    }

    /** Allure absolue de la section (s/km), milieu de la fourchette. */
    private fun ownPace(s: JsonObject): Double? {
        if (s["intensityType"]?.int() != 2) return null
        val a = s["intensityValueStart"]?.int() ?: return null
        val b = s["intensityValueEnd"]?.int() ?: a
        return (a + b) / 2.0
    }

    /** Allure absolue la plus rapide de la section (s/km). */
    private fun absolutePace(s: JsonObject): Int? {
        if (s["intensityType"]?.int() != 2) return null
        return listOfNotNull(s["intensityValueStart"]?.int(), s["intensityValueEnd"]?.int()).filter { it > 0 }.minOrNull()
    }

    private fun intense(s: JsonObject): Boolean {
        if (s["intensityType"]?.int() !in setOf(1, 2, 3)) return false
        val zone = s["sectionIntensity"]?.int()
        val percent = listOfNotNull(s["intensityPercentStart"]?.int(), s["intensityPercentEnd"]?.int()).minOrNull()
        return (zone != null && zone >= HARD_ZONE) || (percent != null && percent >= HARD_PERCENT)
    }

    /**
     * Muscu jambes lourde à moins de [STRENGTH_TAPER_DAYS_A] + 1 jours d'une course A ou [STRENGTH_TAPER_DAYS_B] + 1 jours
     * d'une course B : bloquée, séance de la bibliothèque COROS comprise quand son nom le dit. Haut du corps, gainage et
     * mobilité passent. Séance déjà prévue (déplacée, modifiée), nom ambigu ou séance de la bibliothèque au contenu
     * inconnu : vigilance.
     */
    private fun strength(p: Proposed, f: Facts): List<Violation> {
        val library = !p.strength
        if (LIGHT_STRENGTH.containsMatchIn(p.name) && !HEAVY_STRENGTH.containsMatchIn(p.name)) return emptyList()
        // Haut du corps (nom lisible) : libre avant une course.
        if (p.legs == false) return emptyList()
        return f.races.filter { it.priority != RacePriority.C && !it.dismissed }.mapNotNull { race ->
            val raceDate = runCatching { LocalDate.parse(race.date) }.getOrNull() ?: return@mapNotNull null
            val before = java.time.temporal.ChronoUnit.DAYS.between(p.date, raceDate)
            val window = if (race.priority == RacePriority.A) STRENGTH_TAPER_DAYS_A else STRENGTH_TAPER_DAYS_B
            if (before !in 0..window) return@mapNotNull null
            val whenText = if (before == 0L) "le jour de ${race.name}" else "à J-$before de ${race.name}"
            val rule = "dernière muscu jambes lourde au moins ${STRENGTH_TAPER_DAYS_A + 1} jours avant une course A, " +
                "${STRENGTH_TAPER_DAYS_B + 1} jours avant une course B (choix de l'athlète) ; haut du corps, gainage et mobilité restent possibles."
            when {
                // Nom qui le dit clairement (« Muscu jambes ») : bloquée comme une autre ; sinon le contenu reste inconnu.
                library && (p.legs != true || LIGHT_STRENGTH.containsMatchIn(p.name)) -> soft("Séance de la bibliothèque $whenText : si c'est de la muscu jambes lourde, $rule")
                p.replaces != null -> soft("Muscu jambes lourde $whenText (séance déjà prévue, déplacée ou modifiée) : $rule")
                p.legs == null -> soft("Séance « ${p.name} » $whenText : si elle charge les jambes, $rule")
                else -> hard("Muscu jambes lourde $whenText : $rule")
            }
        }
    }

    /**
     * Muscu jambes et séance clé le même jour : au moins 3 h d'écart (Schumann 2022, méta-analyse), 6 h si possible
     * (Robineau 2016, étude isolée), course avant la muscu (Doma et Deakin 2013, étude isolée).
     */
    private const val SAME_DAY = "après la séance clé, au moins 3 h d'écart (6 h si possible) : courir d'abord, la muscu ensuite."

    private fun raceOn(date: LocalDate, f: Facts) = f.races.any { it.date == date.toString() && it.priority != RacePriority.C && !it.dismissed }

    /** Séances clés de course du [date] (calendrier et propositions), toutes des sorties longues en endurance. */
    private fun easyLongOnly(date: LocalDate, planned: List<PlanRow>, proposals: List<Proposed>): Boolean {
        val rows = planned.filter { it.isoDate == date.toString() && isRun(it) && PlanView.isKey(it) }.map { LegSwitch.longEasy(it.title) }
        val proposed = proposals.filter { it.date == date && it.sport == Sport.RUN && it.key }.map { !it.intense && plainLong(it.name) }
        return (rows + proposed).let { it.isNotEmpty() && it.all { easy -> easy } }
    }

    /**
     * Muscu jambes face aux séances clés (lues par [hardDay]) :
     * - la veille d'une séance clé : vigilance (choix de l'athlète) ; la source (Burt, Doma et Connor, méta-analyse en
     *   ligne en 2022) porte sur des protocoles de dommages musculaires : course au-dessus de 75 % de VO2max dégradée 24 à
     *   48 h après ;
     * - le même jour : vigilance, à faire après la séance clé ([SAME_DAY]).
     * - la veille d'une sortie longue en endurance (seule séance clé du lendemain) : vigilance seulement, sous 75 % de
     *   VO2max la course n'est pas celle que cette méta-analyse montre dégradée (choix à valider, cohérent avec [LegSwitch]).
     * La veille ou le jour d'une course A ou B, la règle d'affûtage ([strength]) s'applique déjà.
     */
    private fun strengthLegs(p: Proposed, f: Facts, planned: List<PlanRow>, others: List<Proposed>): List<Violation> {
        val legs = p.legs
        if (legs == false) return emptyList()
        // Séance de la bibliothèque au nom lisible qui n'est pas de la muscu (course, vélo…) : pas concernée.
        if (!p.strength && legs == null && p.name.isNotBlank() && !strengthName(p.name)) return emptyList()
        val what = if (legs == true) "Muscu jambes" else "Séance « ${p.name.ifBlank { "de la bibliothèque" }} » (si elle charge les jambes)"
        val out = mutableListOf<Violation>()
        val next = p.date.plusDays(1)
        if (!raceOn(next, f)) {
            hardDay(next, f, planned, others)?.let { key ->
                if (easyLongOnly(next, planned, others)) {
                    out += soft("$what la veille de $key (${day(next)}) : sortie en endurance, sans dégradation établie sous 75 % de VO2max ; à surveiller au ressenti.")
                    return@let
                }
                // Vigilance seulement (choix de l'athlète) : la carte s'affiche, l'athlète décide.
                out += soft(
                    "$what la veille de $key (${day(next)}) : la qualité risque d'en pâtir le lendemain (dégradation montrée 24 à 48 h " +
                        "après des dommages musculaires). Mieux : le jour de la séance clé, $SAME_DAY",
                )
            }
        }
        if (!raceOn(p.date, f)) {
            hardDay(p.date, f, planned, others)?.let { key -> out += soft("$what le même jour que $key : $SAME_DAY") }
        }
        return out
    }

    /**
     * Séance clé intense (hors sortie longue en endurance) sur des jambes chargées par la muscu faite ([Facts.freshness])
     * ou prévue avant elle : vigilance, le ressenti de l'athlète prime (et une règle bloquante empêcherait l'échange de
     * jours). Muscu jambes prévue le même jour : vigilance, à faire après la séance clé.
     */
    private fun loadedLegs(p: Proposed, f: Facts, planned: List<PlanRow>, others: List<Proposed>): List<Violation> {
        if (!p.key || (!p.intense && plainLong(p.name))) return emptyList()
        val projected = plannedLegLoads(planned, others)
        val out = mutableListOf<Violation>()
        val loaded = MuscleFreshness.legsLoadedOn(p.date, f.freshness, projected)
        MuscleFreshness.keySessionAdvice(loaded, p.date)?.let { out += soft("Séance clé sur des jambes chargées : $it") }
        projected.firstOrNull { it.date == p.date }?.let { out += soft("Muscu jambes prévue le même jour (${it.reason}) : $SAME_DAY") }
        return out
    }

    /** Natation : jamais bloquée ; la veille d'une course A ou B, vigilance. */
    private fun swimCheck(p: Proposed, f: Facts): List<Violation> =
        f.races.filter { it.priority != RacePriority.C && !it.dismissed && it.date == p.date.plusDays(1).toString() }.map {
            soft("Natation la veille de ${it.name} : séance courte et facile, ou repos.")
        }

    private fun day(date: LocalDate): String = date.format(DAY)

    private fun hard(text: String) = Violation(Level.HARD, text)

    private fun soft(text: String) = Violation(Level.SOFT, text)

    private fun isRun(row: PlanRow) = PlanView.category(row) == DashboardStats.SportCategory.RUN

    private fun rowKm(row: PlanRow, f: Facts): Double =
        PlanView.km(row) ?: KeyWeather.estimatedSeconds(row)?.let { s -> f.runPaceSec?.let { s / it } } ?: 0.0

    private fun rowTl(row: PlanRow, f: Facts): Double =
        PlanView.load(row)?.toDouble() ?: KeyWeather.estimatedSeconds(row)?.let { s -> f.tlPerMin?.let { s / 60.0 * it } } ?: 0.0

    private fun proposedTl(p: Proposed, f: Facts): Double = (p.seconds ?: 0) / 60.0 * (f.tlPerMin ?: 0.0)

    /**
     * Semaine du lundi [week] : faits avant aujourd'hui, prévus ensuite (calendrier non remplacé et propositions).
     * Volume et sortie la plus longue sans le jour d'une course A : la cible de la charpente ne compte pas la course
     * visée ([FramePlanner], semaine de course), sinon un semi ou un marathon bloquerait les footings de sa semaine.
     */
    private class Week(val week: LocalDate, f: Facts, planned: List<PlanRow>, proposals: List<Proposed>) {
        private val end = week.plusDays(7)
        private fun inWeek(d: LocalDate) = !d.isBefore(week) && d.isBefore(end)
        private val done = f.done.filter { it.date.isBefore(f.today) && inWeek(it.date) }
        private val rows = planned.filter { r -> r.isoDate?.let { inWeek(LocalDate.parse(it)) } == true }
        private val proposed = proposals.filter { inWeek(it.date) }
        private val raceDays = f.races.filter { !it.dismissed && it.priority == RacePriority.A }.map { it.date }.toSet()
        private val runDone = done.filter { it.run && it.date.toString() !in raceDays }
        private val runRows = rows.filter { isRun(it) && it.isoDate !in raceDays }
        private val runProposed = proposed.filter { it.sport == Sport.RUN && it.date.toString() !in raceDays }

        val runKm = runDone.sumOf { it.km } + runRows.sumOf { rowKm(it, f) } + runProposed.sumOf { it.km ?: 0.0 }
        val keys = done.count { it.run && it.key } + rows.count { isRun(it) && PlanView.isKey(it) } +
            proposed.count { it.sport == Sport.RUN && it.key }
        val longest = (runRows.map { rowKm(it, f) } + runProposed.mapNotNull { it.km }).maxOrNull() ?: 0.0
        val tl = done.sumOf { it.tl ?: 0 }.toDouble() + rows.sumOf { rowTl(it, f) } + proposed.sumOf { proposedTl(it, f) }
    }

    /**
     * Vélo face aux séances clés de course : une sortie intense (nommée comme telle, fractions ou zone intense) ou
     * longue ([BIKE_LONG_SECONDS]) la veille d'une séance clé ou d'une course A ou B est signalée, jamais bloquée
     * (choix de l'athlète du 02/12/2026). Semaine de récup : sortie intense ou trop longue signalée aussi.
     */
    private fun bikeCheck(p: Proposed, f: Facts, planned: List<PlanRow>, others: List<Proposed>): List<Violation> {
        val recovery = listOfNotNull(recoveryBike(p, f))
        if (!hardBike(p)) return recovery
        val next = p.date.plusDays(1)
        val target = hardDay(next, f, planned, others) ?: return recovery
        return recovery + listOf(soft("${bikeLabel(p.intense || KeySession.matches(p.name, null, runOrBike = true))} la veille de $target ${day(next)} : jambes moins fraîches pour la course, vigilance."))
    }

    private fun recoveryBike(p: Proposed, f: Facts): Violation? {
        if (f.frame.none { it.deload && it.weekStart == monday(p.date).toString() }) return null
        val intense = p.intense || KeySession.matches(p.name, null, runOrBike = true)
        if (!intense && (p.seconds ?: 0) <= RecoveryWeek.BIKE_MAX_MIN * 60) return null
        return soft("Semaine de récup : vélo facile, ${RecoveryWeek.text(RecoveryWeek.BIKE_MAX_MIN)} au plus.")
    }

    private fun bikeLabel(intense: Boolean) = if (intense) "Sortie vélo intense" else "Sortie vélo longue (2 h et plus)"

    private fun hardBike(p: Proposed): Boolean =
        p.sport == Sport.BIKE && (p.intense || KeySession.matches(p.name, null, runOrBike = true) || (p.seconds ?: 0) >= BIKE_LONG_SECONDS)

    /** Sortie vélo intense ou longue le [date] (calendrier ou propositions), décrite ; null sinon. */
    private fun hardBike(date: LocalDate, planned: List<PlanRow>, proposals: List<Proposed>): String? {
        planned.firstOrNull { r ->
            r.isoDate == date.toString() && PlanView.category(r) == DashboardStats.SportCategory.BIKE &&
                (KeySession.matches(r.title, null, runOrBike = true) || (KeyWeather.estimatedSeconds(r) ?: 0) >= BIKE_LONG_SECONDS)
        }?.let { return "« ${it.title} » (vélo)" }
        return proposals.firstOrNull { it.date == date && hardBike(it) }?.let { "« ${it.name} » (vélo, proposée)" }
    }

    /** Séance clé de course (ou course A/B) le [date], hors [p] ; null si le jour est facile. */
    private fun hardDay(date: LocalDate, f: Facts, planned: List<PlanRow>, proposals: List<Proposed>): String? {
        f.races.firstOrNull { it.date == date.toString() && it.priority != RacePriority.C }?.let { return "course ${it.name}" }
        if (date.isBefore(f.today)) return f.done.firstOrNull { it.date == date && it.run && it.key }?.let { "séance clé faite" }
        planned.firstOrNull { it.isoDate == date.toString() && isRun(it) && PlanView.isKey(it) }?.let { return "« ${it.title} »" }
        return proposals.firstOrNull { it.date == date && it.sport == Sport.RUN && it.key }?.let { "« ${it.name} » (proposée)" }
    }

    /**
     * Simulation de backyard : séance nommée comme telle, sans fraction ni section intense, avec un backyard à
     * venir. Choix de l'athlète : elle peut compter une boucle de plus que la plus longue sortie des 30 jours (au lieu
     * de 10 %), et dépasser le plafond de sortie longue ([capLifted]).
     */
    private fun simulation(p: Proposed, f: Facts): Boolean =
        !p.intense && SIMULATION.containsMatchIn(p.name) &&
            f.races.any { !it.dismissed && it.date >= f.today.toString() && Backyard.isBackyard(it) }

    /** Jusqu'à [Backyard.SIM_MAX_LOOPS] boucles, la semaine où la charpente ultra prévoit ses sorties longues enchaînées. */
    private fun capLifted(p: Proposed, week: com.timot.coroscoach.data.db.FrameWeekEntity, f: Facts): Boolean =
        simulation(p, f) && RaceModels.Slot.LONG_DOUBLE in FrameText.effectiveSlots(week)

    /** Sortie en endurance d'après son nom : footing ou sortie longue, sans séance de qualité. */
    private fun plainLong(title: String): Boolean = SessionWhy.slot(title).let { it == null || it == RaceModels.Slot.LONG }

    /**
     * Ultra : la charpente prévoit cette semaine deux sorties longues enchaînées ([RaceModels.Slot.LONG_DOUBLE]),
     * le samedi et le dimanche. Vrai : [p] et l'autre jour du week-end sont deux sorties en endurance, sans séance
     * clé collée avant ni après. Null : l'autre sortie est déjà faite, son intensité ne se vérifie pas. Faux sinon.
     * Une séance du calendrier n'a pas de structure lisible : elle doit porter le nom d'une sortie longue ou d'une
     * simulation de backyard.
     */
    private fun doubleLong(p: Proposed, f: Facts, planned: List<PlanRow>, others: List<Proposed>): Boolean? {
        if (p.intense || !plainLong(p.name)) return false
        val (other, outside) = when (p.date.dayOfWeek) {
            DayOfWeek.SATURDAY -> p.date.plusDays(1) to p.date.minusDays(1)
            DayOfWeek.SUNDAY -> p.date.minusDays(1) to p.date.plusDays(1)
            else -> return false
        }
        val week = f.frame.firstOrNull { it.weekStart == monday(p.date).toString() } ?: return false
        if (RaceModels.Slot.LONG_DOUBLE !in FrameText.effectiveSlots(week)) return false
        if (hardDay(outside, f, planned, others) != null) return false
        if (f.races.any { it.date == other.toString() && it.priority != RacePriority.C }) return false
        if (other.isBefore(f.today)) return null
        planned.firstOrNull { it.isoDate == other.toString() && isRun(it) && PlanView.isKey(it) }
            ?.let { return SessionWhy.slot(it.title).let { slot -> slot == RaceModels.Slot.LONG || slot == null && SIMULATION.containsMatchIn(it.title) } }
        return others.firstOrNull { it.date == other && it.sport == Sport.RUN && it.key }?.let { !it.intense && plainLong(it.name) } ?: false
    }

    /** Sortie longue de référence d'une séance : [km], prévue le [plannedOn] (null : déjà courue), hausse permise [rise]. */
    private class LongReference(val km: Double, val plannedOn: LocalDate?, val rise: Double)

    /**
     * Plus longue course avant la séance du [date] : celles des 30 derniers jours, et celles prévues d'ici là, dans les
     * 30 jours qui la précèdent (à cette date, elles auront été courues : un plan qui monte de 10 % par semaine n'est
     * pas jugé sur la seule semaine faite). Séance à plus de 30 jours dont les semaines d'avant ne sont pas encore
     * planifiées (moins de [PLANNED_WEEKS] avec une course) : +10 % par semaine d'ici là, comme en reprise. Un footing
     * prévu seul ne dit rien de la progression à venir. Une compétition à venir ne sert jamais de référence : un marathon
     * au calendrier ne relève pas le plafond des sorties qui le suivent. Null sans course depuis 30 jours (reprise).
     */
    private fun longReference(date: LocalDate, f: Facts, planned: List<PlanRow>, others: List<Proposed>): LongReference? {
        val done = f.done.filter { it.run && !it.date.isBefore(f.today.minusDays(30)) && it.date.isBefore(f.today) }
            .maxOfOrNull { it.km }?.takeIf { it > 0 } ?: return null
        val from = maxOf(f.today, date.minusDays(30))
        val ahead = planned.filter(::isRun).mapNotNull { r -> r.isoDate?.let { LocalDate.parse(it) to rowKm(r, f) } } +
            others.filter { it.sport == Sport.RUN }.map { it.date to (it.km ?: 0.0) }
        val before = ahead.filter { (d, km) -> !d.isBefore(from) && d.isBefore(date) && km > 0 }
        val next = before.filterNot { (d, _) -> f.races.any { !it.dismissed && it.date == d.toString() } }.maxByOrNull { it.second }
        if (from.isAfter(f.today) && before.distinctBy { monday(it.first) }.size < PLANNED_WEEKS) {
            val weeks = (java.time.temporal.ChronoUnit.DAYS.between(f.today, date) / 7).toInt()
            val steady = LongReference(done, null, LONG_RUN_RISE.pow(weeks))
            return next?.let { LongReference(it.second, it.first, LONG_RUN_RISE) }?.takeIf { it.km * it.rise > steady.km * steady.rise } ?: steady
        }
        return if (next != null && next.second > done) LongReference(next.second, next.first, LONG_RUN_RISE) else LongReference(done, null, LONG_RUN_RISE)
    }

    /** Règles appliquées à [p], les [others] propositions en attente comptant comme déjà prévues. HARD d'abord. */
    fun check(p: Proposed, others: List<Proposed>, f: Facts): List<Violation> {
        val date = p.date
        val last = f.today.plusDays(MAX_DAYS_AHEAD)
        if (date.isBefore(f.today) || date.isAfter(last)) {
            return listOf(hard("Date ${day(date)} hors du calendrier modifiable (d'aujourd'hui au ${day(last)})."))
        }
        val all = others + p
        val replaced = all.mapNotNull { it.replaces }.toSet()
        val replacedRow = p.replaces?.let { id -> f.planned.orEmpty().firstOrNull { it.idInPlan?.toString() == id } }
        val planned = f.planned.orEmpty().filter { r -> !LocalDate.parse(r.isoDate ?: return@filter false).isBefore(f.today) && r.idInPlan?.toString() !in replaced }
        if (p.sport == Sport.SWIM) return swimCheck(p, f)
        if (p.strength || p.tool == LIBRARY) return (strength(p, f) + strengthLegs(p, f, planned, others)).sortedBy { it.level }
        if (p.sport == Sport.BIKE) return bikeCheck(p, f, planned, others)
        // Type de sport absent ou inconnu : jamais validée en silence (même règle qu'une séance non datée, PlanGuard).
        if (p.sport != Sport.RUN) return listOf(soft(UNKNOWN_SPORT))
        val out = mutableListOf<Violation>()
        if (f.planned == null) out += soft("Calendrier COROS non lu : les séances déjà prévues ne sont pas comptées.")
        f.plannedUntil?.takeIf { date.isAfter(it) }?.let { out += soft("Calendrier COROS lu jusqu'au ${day(it)} seulement : les séances prévues après ne sont pas comptées.") }
        if (p.km == null) out += soft("Distance non vérifiable (section libre, au dénivelé ou sans allure) : volume et sortie longue non contrôlés.")

        if (p.key) {
            f.races.firstOrNull { it.date == date.plusDays(1).toString() && !it.dismissed }?.let {
                out += hard("Séance clé la veille de ${it.name} : la veille d'une course, footing court ou repos.")
            }
            f.races.firstOrNull { it.date == date.toString() && it.priority != RacePriority.C }?.let {
                out += hard("Séance clé le jour de ${it.name}.")
            }
            hardBike(date.minusDays(1), planned, others)?.let {
                out += soft("Séance clé le lendemain de $it ${day(date.minusDays(1))} : jambes déjà sollicitées, vigilance.")
            }
            val neighbours = listOf(date.minusDays(1), date.plusDays(1)).mapNotNull { d -> hardDay(d, f, planned, others)?.let { "$it ${day(d)}" } }
            val pair = if (neighbours.isEmpty()) true else doubleLong(p, f, planned, others)
            if (pair != true) {
                val text = "Deux séances clés de suite (${neighbours.joinToString(", ")}) : garde au moins un jour facile entre deux séances clés."
                out += when {
                    pair == null -> soft("$text La charpente prévoit deux sorties longues enchaînées : valable si celle de la veille était en endurance.")
                    // Déjà le cas avant la proposition (séance clé remplacée le même jour) : signalé sans bloquer.
                    replacedRow != null && PlanView.isKey(replacedRow) -> soft(text)
                    else -> hard(text)
                }
            }
        }

        val km = p.km
        val replacedKm = replacedRow?.let { rowKm(it, f) } ?: 0.0
        val reference = longReference(date, f, planned, others)
        if (km != null && reference != null && km > replacedKm) {
            val known = reference.plannedOn?.let { "la plus longue prévue d'ici là (${reference.km.fr(1)} km le ${day(it)})" }
            if (simulation(p, f)) {
                // Simulation de backyard : une boucle de plus que la plus longue sortie, au lieu de 10 %.
                val limit = max(reference.km * reference.rise, reference.km + Backyard.LOOP_KM + SIMULATION_SLACK_KM)
                if (km > limit) {
                    out += hard(
                        "Simulation de ${km.fr(1)} km : plus d'une boucle au-dessus de " +
                            (known ?: "la plus longue sortie des 30 derniers jours (${reference.km.fr(1)} km)") +
                            ". Reste sous ${limit.fr(1)} km, soit une boucle de plus à la fois.",
                    )
                }
            } else if (km > reference.km * reference.rise) {
                val later = if (reference.rise > LONG_RUN_RISE) " par semaine d'ici là" else ""
                out += hard(
                    "Sortie de ${km.fr(1)} km : plus de 10 %$later au-dessus de " +
                        (known ?: "la plus longue des 30 derniers jours (${reference.km.fr(1)} km)") +
                        ", le pic le plus lié aux blessures (Frandsen 2025). Reste sous ${(reference.km * reference.rise).fr(1)} km.",
                )
            }
        } else if (km != null && km > replacedKm && f.done.none { it.run && it.km > 0 && !it.date.isBefore(f.today.minusDays(30)) && it.date.isBefore(f.today) }) {
            // Reprise : aucune course dans les 30 jours avant aujourd'hui, la règle des 10 % n'a plus de référence
            // (à ne pas confondre avec une séance lointaine dont la fenêtre de 30 jours est encore vide). Plafond à la
            // moitié de la plus longue sortie des 90 derniers jours, ou fixe quand l'historique est vide.
            val history = f.longRun90Km?.takeIf { it > 0 }
            // Le plafond vaut pour aujourd'hui ; une séance plus lointaine suit la règle des 10 % par semaine d'ici là,
            // pour qu'un plan progressif écrit d'avance ne soit pas bloqué semaine après semaine.
            val weeks = (java.time.temporal.ChronoUnit.DAYS.between(f.today, date) / 7).toInt()
            val cap = (history?.let { it * RETURN_LONG_SHARE } ?: RETURN_LONG_KM) * LONG_RUN_RISE.pow(weeks)
            if (km > cap) {
                val why = if (history != null) "la moitié de la plus longue sortie des $RETURN_HISTORY_DAYS derniers jours, ${history.fr(1)} km"
                else "aucune course sur les $RETURN_HISTORY_DAYS derniers jours"
                val later = if (weeks > 0) ", +10 % par semaine d'ici là" else ""
                val text = "Sortie de ${km.fr(1)} km sans course depuis 30 jours : en reprise, reste sous ${cap.fr(1)} km ($why$later)."
                // Journal d'activités vide : l'historique n'a peut-être jamais été lu, on signale sans bloquer.
                out += if (history == null && !f.activitiesKnown) soft("$text Aucune activité connue de l'app : plafond à confirmer une fois COROS lu.") else hard(text)
            }
        }

        val start = monday(date)
        val weeks = (0..RISING_WEEKS).map { Week(start.minusWeeks(it.toLong()), f, planned, all) }
        val volume = weeks[0].runKm
        val ref = weeks.subList(1, 4).map { it.runKm }.average()
        val delta = (km ?: 0.0) - replacedKm
        if (delta > 0 && ref > 0) {
            val text = "Volume de course de la semaine du ${day(start)} : ${volume.fr()} km, ${((volume / ref - 1) * 100).roundToInt()} % au-dessus " +
                "de la moyenne des 3 semaines précédentes (${ref.fr()} km)."
            val limit = max(ref * VOLUME_HARD, ref + VOLUME_SLACK_KM)
            when {
                volume > limit -> out += soft("$text Au-delà de +20 % (${limit.fr()} km) : hausse brutale, à justifier.")
                volume > ref * VOLUME_SOFT -> out += soft("$text Hausse de plus de 10 %.")
            }
        }
        // Reprise : trois semaines vides, le pourcentage de hausse n'a pas de sens ; dit, au lieu de passer pour contrôlé.
        if (delta > 0 && ref <= 0 && volume > delta && f.done.none { it.run && it.km > 0 && !it.date.isBefore(f.today.minusDays(30)) && it.date.isBefore(f.today) }) {
            out += soft(
                "Semaine du ${day(start)} : ${volume.fr()} km après trois semaines sans course, volume sans référence donc non contrôlé. " +
                    "Garde des jours de repos entre les sorties et monte progressivement.",
            )
        }
        if (delta > 0 && weeks.zipWithNext().all { (a, b) -> b.runKm > 0 && a.runKm > b.runKm }) {
            out += soft(
                "${RISING_WEEKS}e semaine de hausse de suite (${weeks.reversed().joinToString(" → ") { it.runKm.fr() }} km) : " +
                    "une semaine allégée d'environ 25 % est recommandée (cycle 3:1).",
            )
        }
        val rises = buildList {
            if (ref > 0 && volume > ref * 1.05) add("volume")
            // Face aux semaines d'avant : une autre sortie prévue la même semaine n'efface pas la hausse.
            if (longReference(start, f, planned, others)?.let { weeks[0].longest > it.km } == true) add("sortie longue")
            if (weeks[0].keys > weeks.subList(1, 4).map { it.keys }.average()) add("intensité")
        }
        if (rises.size >= 2 && (delta > 0 || p.key)) {
            out += soft("Deux hausses la même semaine (${rises.joinToString(" et ")}) : n'en augmenter qu'une à la fois.")
        }

        // Charpente : plafond de sortie longue et cible de volume de la semaine, telles qu'ajustées par Argon.
        f.frame.firstOrNull { it.weekStart == start.toString() }?.let { w ->
            val minutes = (p.seconds ?: 0) / 60.0
            val replacedMinutes = replacedRow?.let { KeyWeather.estimatedSeconds(it) }?.div(60.0) ?: 0.0
            // Simulation de backyard : pauses comprises, jusqu'à 6 boucles au-delà du plafond de sortie longue.
            val simulationCap = Backyard.SIM_MAX_LOOPS * Backyard.LOOP_MIN
            val simulation = capLifted(p, w, f) && simulationCap > w.effectiveLongRunMin
            val cap = if (simulation) simulationCap else w.effectiveLongRunMin
            if (minutes > cap + LONG_CAP_MARGIN_MIN && minutes > replacedMinutes) {
                out += hard(
                    if (simulation) {
                        "Simulation de ${minutes.roundToInt()} min au-delà de ${Backyard.SIM_MAX_LOOPS} boucles ($cap min, pauses comprises) : raccourcis-la."
                    } else {
                        "Séance de ${minutes.roundToInt()} min au-delà du plafond de sortie longue de la charpente cette semaine " +
                            "(${w.effectiveLongRunMin} min) : raccourcis-la, ou déclare d'abord un ajustement (adjust_week_targets, +10 % au plus) avec sa raison."
                    },
                )
            }
            val limit = max(w.effectiveKm * FRAME_VOLUME_TOLERANCE, w.effectiveKm + FRAME_VOLUME_SLACK_KM)
            if (delta > 0 && volume > limit) {
                out += hard(
                    "Volume de course de la semaine (${volume.fr()} km) au-delà de la cible de la charpente (${w.effectiveKm.fr()} km, " +
                        "${limit.fr()} km au plus) : allège, ou ajuste d'abord la cible (adjust_week_targets, ±15 %) si la semaine d'avant le justifie.",
                )
            }
            w.adjustmentReason?.let { out += soft("Cibles de la semaine ajustées par le coach : $it") }
        }
        // Allures : face au seuil calibré (ou ajusté pour la semaine).
        f.paces?.let { set ->
            val threshold = f.frame.firstOrNull { it.weekStart == start.toString() }?.adjustedThresholdSec ?: set.thresholdSec
            p.fastestSec?.takeIf { it < threshold * FASTEST_RATIO }?.let {
                out += hard(
                    "Allure de ${Pace.format(it)}/km : plus de 15 % plus rapide que ton seuil (${Pace.format(threshold)}/km), invraisemblable " +
                        "au-delà de 200 m ou 30 s ; reprends les allures de référence.",
                )
            }
            p.easyFastestSec?.takeIf { it < threshold * EASY_RATIO }?.let {
                out += soft("Échauffement ou récupération à ${Pace.format(it)}/km, plus rapide que l'endurance (dès ${Pace.format(threshold * EASY_RATIO)}/km).")
            }
        }

        out += loadedLegs(p, f, planned, others)

        val chronic = f.chronicTl
        if (chronic != null && chronic > 0 && proposedTl(p, f) > (replacedRow?.let { rowTl(it, f) } ?: 0.0)) {
            val ratio = weeks[0].tl / chronic
            val text = "Charge COROS prévue la semaine du ${day(start)} : environ ${weeks[0].tl.fr()}, ${ratio.fr(2)} fois la moyenne " +
                "des 4 dernières semaines (${chronic.fr()})."
            when (LoadThresholds.acwr(ratio)) {
                LoadThresholds.Acwr.ALERT -> out += soft("$text Au-delà de 1,5 : hausse brutale, à croiser avec la fatigue et le ressenti.")
                LoadThresholds.Acwr.CAUTION -> out += soft("$text Vigilance dès 1,3.")
                else -> Unit
            }
        }
        return out.sortedBy { it.level }
    }
}
