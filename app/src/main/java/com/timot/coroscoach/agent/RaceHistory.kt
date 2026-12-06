package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Historique des courses (calculs purs, testables) : temps retenu (officiel, sinon montre), lecture des temps saisis,
 * équivalences sur les autres distances, records et meilleure performance.
 * - Route : formule de Riegel t2 = t1 × (d2/d1)^e, avec l'exposant personnel ([PredictionCheck]) s'il est connu,
 *   1,06 sinon, de 3 à 43 km. Riegel est correct jusqu'au semi, souvent optimiste au marathon chez l'amateur.
 * - Trail : même formule sur le km-effort de l'ITRA (km + D+/100), avec le D+ saisi ; un ordre de grandeur, ni le
 *   terrain, ni la technicité, ni la descente ne sont comptés, et l'ultra ralentit plus que Riegel ne le dit.
 * - Triathlon : ratios moyens entre formats, tirés des temps moyens d'amateurs (S ≈ 0,5 fois le M, L / 70.3 ≈ 2 fois,
 *   XL ≈ 4,2 fois) : un ordre de grandeur, le parcours vélo et le niveau en natation pèsent plus que la distance.
 */
object RaceHistory {
    const val SPORT_RUN = "run"
    const val SPORT_TRAIL = "trail"
    const val SPORT_TRIATHLON = "triathlon"
    const val SPORT_BACKYARD = Backyard.SPORT

    const val MIN_KM = 3.0
    const val MAX_KM = 43.0

    /** Trail : équivalences de 8 à 160 km-effort, vers ces repères (sauf ceux à moins de 25 % de la course). */
    const val TRAIL_MIN = 8.0
    const val TRAIL_MAX = 160.0
    val TRAIL_TARGETS = listOf(20, 40, 60, 100)
    private const val TRAIL_NEAR = 1.25

    private val TRIATHLON = Regex("""\btriathlon\b""", RegexOption.IGNORE_CASE)
    private val MULTISPORT = Regex("""\b(triathlon|duathlon|aquathlon|swimrun)\b""", RegexOption.IGNORE_CASE)
    private val TRAIL_NAME = Regex("""\b(trail|ultra|skyrace|vertical)\b""", RegexOption.IGNORE_CASE)
    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)

    /** Formats de triathlon ; [ratio] = temps moyen face au format M. */
    enum class TriFormat(val key: String, val label: String, val swimKm: Double, val bikeKm: Double, val runKm: Double, val ratio: Double) {
        XS("xs", "XS", 0.4, 10.0, 2.5, 0.25),
        S("s", "S (sprint)", 0.75, 20.0, 5.0, 0.5),
        M("m", "M (olympique)", 1.5, 40.0, 10.0, 1.0),
        L("l", "L / 70.3", 1.9, 90.0, 21.1, 2.0),
        XL("xl", "XL / Ironman", 3.8, 180.0, 42.2, 4.2),
        ;

        val totalKm: Double get() = swimKm + bikeKm + runKm

        companion object {
            fun of(key: String?): TriFormat? = entries.firstOrNull { it.key == key?.trim()?.lowercase() }
        }
    }

    /** Catégories de trail de l'ITRA, par km-effort. */
    enum class TrailSize(val label: String, val until: Double) {
        XXS("XXS (< 25 km-effort)", 25.0),
        XS("XS (25 à 44 km-effort)", 45.0),
        S("S (45 à 74 km-effort)", 75.0),
        M("M (75 à 114 km-effort)", 115.0),
        L("L (115 à 154 km-effort)", 155.0),
        XL("XL (155 à 209 km-effort)", 210.0),
        XXL("XXL (210 km-effort et plus)", Double.MAX_VALUE),
        ;

        companion object {
            fun of(effortKm: Double): TrailSize = entries.first { effortKm < it.until }
        }
    }

    /** Type de course : un mode du segment Passées de l'onglet Courses. */
    enum class Kind(val label: String) { ROAD("Route"), TRAIL("Trail"), TRIATHLON("Triathlon"), OTHER("Autre") }

    /** Durée la plus courte plausible par km (record arrondi) : départage « 1:36 » (h:mm) de « 41:12 » (mm:ss). */
    enum class Leg(val minSecPerKm: Double) { RUN(150.0), TRIATHLON(100.0), SWIM(500.0), BIKE(50.0), TRANSITION(0.0) }

    /** Temps retenu : officiel s'il est saisi, sinon celui de la montre. */
    fun time(race: RaceEntity): Int? = race.officialSeconds ?: race.resultSeconds

    fun km(race: RaceEntity): Double? = race.distanceKm ?: race.resultDistanceKm

    fun isTriathlon(race: RaceEntity): Boolean =
        race.sport == SPORT_TRIATHLON || race.triFormat != null || isTriathlon(race.name)

    fun isTriathlon(name: String): Boolean = TRIATHLON.containsMatchIn(name)

    /** Triathlon, duathlon, aquathlon, swimrun : pas une course sur route. */
    fun isMultisport(race: RaceEntity): Boolean = isTriathlon(race) || MULTISPORT.containsMatchIn(race.name)

    fun isBike(race: RaceEntity): Boolean =
        race.sport.contains("bike", true) || race.sport.contains("vélo", true) || race.sport.contains("cycl", true)

    /** Trail : sport « trail », ou nom de trail, d'ultra, de skyrace ou de kilomètre vertical. */
    fun isTrail(race: RaceEntity): Boolean =
        !isMultisport(race) && !isBike(race) && !Backyard.isBackyard(race) && isTrail(race.sport, race.name)

    fun isTrail(sport: String, name: String): Boolean = sport.contains("trail", true) || TRAIL_NAME.containsMatchIn(name)

    fun kind(race: RaceEntity): Kind = when {
        isTriathlon(race) -> Kind.TRIATHLON
        isTrail(race) -> Kind.TRAIL
        GoalSuggestion.isRoadRun(race) -> Kind.ROAD
        else -> Kind.OTHER
    }

    /** D+ plausible le plus haut (les plus longs ultras dépassent 20 000 m). */
    const val MAX_GAIN_M = 30_000

    /** D+ saisi (« 1500 », « 1 500 ») ; null s'il est vide, illisible ou hors de 0 à [MAX_GAIN_M]. */
    fun parseGain(text: String): Int? =
        text.filterNot { it == ' ' || it == ' ' || it == ' ' }.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?.toIntOrNull()?.takeIf { it in 0..MAX_GAIN_M }

    /** Km-effort de l'ITRA (km + D+/100) ; null sans distance ou sans D+. */
    fun effortKm(race: RaceEntity): Double? {
        val km = km(race) ?: return null
        val gain = race.elevationGainM ?: return null
        return km + gain / 100.0
    }

    /** Courses de l'historique : passées (ou du jour avec un temps), non ignorées, de la plus récente à la plus ancienne. */
    fun entries(races: List<RaceEntity>, today: LocalDate): List<RaceEntity> = races
        .filter { !it.dismissed && (it.date < today.toString() || (it.date == today.toString() && time(it) != null)) }
        .sortedByDescending { it.date }

    /**
     * Temps saisi → secondes : « 1:36:12 », « 1h36 », « 1h36'12 », « 41:12 », « 41'12 », « 45 min ».
     * « a:bb » est lu en mm:ss, sauf si l'allure obtenue sur [km] serait plus rapide que [leg] permet : h:mm.
     */
    fun parseTime(text: String, km: Double? = null, leg: Leg = Leg.RUN): Int? {
        val t = text.trim().lowercase().replace(" ", "").replace("’", "'")
        if (t.isEmpty()) return null
        Regex("""(\d{1,2}):([0-5]\d):([0-5]\d)""").matchEntire(t)?.let { m ->
            val (h, mi, s) = m.destructured
            return (h.toInt() * 3600 + mi.toInt() * 60 + s.toInt()).takeIf { it > 0 }
        }
        Regex("""(\d{1,2})h(?:([0-5]?\d)(?:(?:min|mn|m|'|:)([0-5]\d)(?:s|''|")?)?(?:min|mn|')?)?""").matchEntire(t)?.let { m ->
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toIntOrNull() ?: 0
            val s = m.groupValues[3].toIntOrNull() ?: 0
            return (h * 3600 + mi * 60 + s).takeIf { it > 0 }
        }
        Regex("""(\d{1,3})(?::|'|min|mn|m)([0-5]\d)(?:s|''|")?""").matchEntire(t)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val asMinutes = a * 60 + b
            val tooFast = km != null && leg.minSecPerKm > 0 && asMinutes < km * leg.minSecPerKm
            return (if (tooFast && a < 24) a * 3600 + b * 60 else asMinutes).takeIf { it > 0 }
        }
        Regex("""(\d{1,3})(?:min|mn|')""").matchEntire(t)?.let { return (it.groupValues[1].toInt() * 60).takeIf { s -> s > 0 } }
        return null
    }

    /** Distance qui départage h:mm et mm:ss d'un temps total : km-effort d'un trail, distance du format d'un triathlon. */
    fun parsingKm(race: RaceEntity): Double? = when {
        isTriathlon(race) -> TriFormat.of(race.triFormat)?.totalKm
        else -> effortKm(race) ?: km(race)
    }

    /** Durée rendue pour un champ de saisie (vide si absente). */
    fun field(seconds: Int?): String = seconds?.let(RaceResults::format).orEmpty()

    fun riegel(seconds: Int, fromKm: Double, toKm: Double, exponent: Double): Int = (seconds * (toKm / fromKm).pow(exponent)).roundToInt()

    data class Equivalent(val label: String, val seconds: Int)

    /** Temps équivalents sur les autres distances (route, trail en km-effort) ou les autres formats (triathlon). */
    fun equivalents(race: RaceEntity, exponent: Double = GoalSuggestion.RIEGEL): List<Equivalent> {
        val t = time(race) ?: return emptyList()
        return when (kind(race)) {
            Kind.TRIATHLON -> {
                val format = TriFormat.of(race.triFormat) ?: return emptyList()
                TriFormat.entries.filter { it != format }.map { Equivalent(it.label, round(t * it.ratio / format.ratio, 300)) }
            }
            Kind.TRAIL -> {
                val effort = effortKm(race)?.takeIf { it in TRAIL_MIN..TRAIL_MAX } ?: return emptyList()
                TRAIL_TARGETS.filter { abs(ln(it / effort)) > ln(TRAIL_NEAR) }
                    .map { Equivalent("$it km-effort", round(riegel(t, effort, it.toDouble(), exponent).toDouble(), 300)) }
            }
            Kind.ROAD -> {
                val km = km(race)?.takeIf { it in MIN_KM..MAX_KM } ?: return emptyList()
                val own = RaceResults.Standard.of(km)
                RaceResults.Standard.entries.filter { it != own }.map { s ->
                    val seconds = riegel(t, km, s.km, exponent)
                    Equivalent(s.label, round(seconds.toDouble(), if (seconds < 3600) 5 else 30))
                }
            }
            Kind.OTHER -> emptyList()
        }
    }

    private fun round(seconds: Double, step: Int): Int = (seconds / step).roundToInt() * step

    /** « 5 h 25 », « 48 min », « 6 h ». */
    fun hm(seconds: Int): String = Durations.short((seconds + 30) / 60, zeroMinutes = false)

    /** « Équivaut à : 5 km 20:35 · Semi 1:34:30 · Marathon 3:18:30 » ; trail et triathlon : ordre de grandeur. */
    fun equivalenceText(race: RaceEntity, exponent: Double = GoalSuggestion.RIEGEL): String? {
        val list = equivalents(race, exponent).ifEmpty { return null }
        return if (kind(race) == Kind.ROAD) {
            "Équivaut à : " + list.joinToString(" · ") { "${it.label} ${RaceResults.format(it.seconds)}" }
        } else {
            "Ordre de grandeur : " + list.joinToString(" · ") { "${it.label} ${hm(it.seconds)}" }
        }
    }

    private fun paceText(secPerKm: Int, unit: String) = "%d:%02d /%s".format(Locale.FRENCH, secPerKm / 60, secPerKm % 60, unit)

    /** Allure moyenne : au km-effort pour un trail avec D+, au km sinon (temps retenu, ou allure de la montre). */
    fun pace(race: RaceEntity): String? {
        if (isTriathlon(race)) return null
        val t = time(race) ?: return null
        effortKm(race)?.takeIf { isTrail(race) && it > 0 }?.let { return paceText((t / it).roundToInt(), "km-effort") }
        val km = km(race)?.takeIf { it > 0 } ?: return race.resultPace
        if (race.officialSeconds == null && race.resultPace != null) return race.resultPace
        return paceText((t / km).roundToInt(), "km")
    }

    /** Trail avec D+ et temps visé : allure à tenir au km-effort (« 6:00 /km-effort ») ; null sinon. */
    fun goalPace(race: RaceEntity): String? {
        if (!isTrail(race)) return null
        val effort = effortKm(race)?.takeIf { it > 0 } ?: return null
        val goal = RaceResults.goalSeconds(race.goal, effort) ?: return null
        return paceText((goal / effort).roundToInt(), "km-effort")
    }

    /** « 1 500 » (séparateur fixe, indépendant de la version de Java). */
    private fun grouped(n: Int): String = n.toString().reversed().chunked(3).joinToString(" ").reversed()

    private fun kmText(km: Double) = "${"%.1f".format(Locale.FRENCH, km).removeSuffix(",0")} km"

    /** « 10 km », « Semi », « Triathlon M (olympique) », « Trail 30 km · 1 500 m D+ (45 km-effort) ». */
    fun distanceLabel(race: RaceEntity): String? {
        val km = km(race)
        return when (kind(race)) {
            Kind.TRIATHLON -> "Triathlon" + (TriFormat.of(race.triFormat)?.let { " ${it.label}" } ?: "")
            Kind.TRAIL -> listOfNotNull(
                listOfNotNull("Trail", km?.let(::kmText)).joinToString(" "),
                race.elevationGainM?.let { "${grouped(it)} m D+" },
            ).joinToString(" · ") + (effortKm(race)?.let { " (${it.roundToInt()} km-effort)" } ?: "")
            Kind.ROAD -> km?.let { k ->
                RaceResults.Standard.of(k)?.takeIf { it != RaceResults.Standard.FIVE && it != RaceResults.Standard.TEN }?.label ?: kmText(k)
            }
            Kind.OTHER -> Backyard.plan(race)?.let { "Backyard ${Backyard.label(it)}" } ?: listOfNotNull(
                if (isMultisport(race)) "Multisport" else if (isBike(race)) "Vélo" else if (Backyard.isBackyard(race)) "Backyard" else null,
                km?.let(::kmText),
            ).joinToString(" ").ifEmpty { null }
        }
    }

    /** « 41:12 officiel (montre 41:20) », « 41:20 montre », null sans temps. */
    fun timeLabel(race: RaceEntity): String? {
        val official = race.officialSeconds
        val watch = race.resultSeconds
        return when {
            official != null && watch != null && watch != official -> "${RaceResults.format(official)} officiel (montre ${RaceResults.format(watch)})"
            official != null -> "${RaceResults.format(official)} officiel"
            watch != null -> "${RaceResults.format(watch)} montre"
            else -> null
        }
    }

    /** « Nage 28:10 · T1 2:05 · Vélo 1:15:30 · T2 1:10 · Course 44:35 », null sans temps intermédiaire. */
    fun splits(race: RaceEntity): String? = listOfNotNull(
        race.swimSeconds?.let { "Nage ${RaceResults.format(it)}" },
        race.t1Seconds?.let { "T1 ${RaceResults.format(it)}" },
        race.bikeSeconds?.let { "Vélo ${RaceResults.format(it)}" },
        race.t2Seconds?.let { "T2 ${RaceResults.format(it)}" },
        race.runSeconds?.let { "Course ${RaceResults.format(it)}" },
    ).joinToString(" · ").ifEmpty { null }

    /** Meilleur temps par format de triathlon. */
    fun triRecords(races: List<RaceEntity>): Map<TriFormat, RaceEntity> =
        races.filter { !it.dismissed && isTriathlon(it) && time(it) != null }
            .mapNotNull { race -> TriFormat.of(race.triFormat)?.let { it to race } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.minBy { time(it)!! } }
            .toSortedMap()

    /** Trail le plus rapide au km-effort par catégorie ITRA (trails avec D+ et temps). */
    fun trailRecords(races: List<RaceEntity>): Map<TrailSize, RaceEntity> =
        races.filter { !it.dismissed && isTrail(it) && time(it) != null && effortKm(it)?.let { e -> e > 0 } == true }
            .groupBy { TrailSize.of(effortKm(it)!!) }
            .mapValues { (_, list) -> list.minBy { time(it)!! / effortKm(it)!! } }
            .toSortedMap()

    data class Best(val race: RaceEntity, val tenK: Int)

    /** Meilleure performance toutes distances : course sur route au meilleur équivalent 10 km. */
    fun best(races: List<RaceEntity>, exponent: Double = GoalSuggestion.RIEGEL): Best? = races
        .filter { !it.dismissed && kind(it) == Kind.ROAD }
        .mapNotNull { race ->
            val t = time(race) ?: return@mapNotNull null
            val km = km(race)?.takeIf { it in MIN_KM..MAX_KM } ?: return@mapNotNull null
            Best(race, riegel(t, km, RaceResults.Standard.TEN.km, exponent))
        }
        .minByOrNull { it.tenK }

    fun day(race: RaceEntity): String = runCatching { LocalDate.parse(race.date).format(DAY) }.getOrDefault(race.date)

    /** Ligne de la meilleure performance : « Semi de Barcelone (16 févr. 2025), 1:36:00 : vaut 43:30 sur 10 km ». */
    fun bestLine(best: Best): String {
        val head = "${RaceLabels.shortName(best.race.name)} (${day(best.race)}), ${RaceResults.format(time(best.race)!!)}"
        return if (RaceResults.Standard.of(km(best.race)) == RaceResults.Standard.TEN) "$head sur 10 km"
        else "$head : vaut ${RaceResults.format(round(best.tenK.toDouble(), 5))} sur 10 km"
    }

    /** « XS (25 à 44 km-effort) : 6:10 /km-effort · Trail de Collserola (21 km, 900 m D+), 3:50:00 ». */
    fun trailLine(size: TrailSize, race: RaceEntity): String =
        "${size.label} : ${pace(race)} · ${RaceLabels.shortName(race.name)} (${km(race)?.let(::kmText)}, ${race.elevationGainM?.let(::grouped)} m D+), ${RaceResults.format(time(race)!!)}"

    const val TEN_K_KEY = "eq10"

    /**
     * Série du graphique d'évolution : une distance de route, l'équivalent 10 km (toutes les courses sur route, pour
     * comparer les distances), l'allure au km-effort des trails, ou un format de triathlon. [points] : course et valeur
     * en secondes (temps, ou allure au km-effort si [pace]).
     */
    data class Progress(val key: String, val label: String, val kind: Kind, val pace: Boolean, val points: List<Pair<RaceEntity, Int>>)

    fun progress(races: List<RaceEntity>, exponent: Double = GoalSuggestion.RIEGEL): List<Progress> {
        // Courses C et accompagnements : pas courues pour le temps, elles fausseraient la tendance.
        val timed = races.filter { !it.dismissed && time(it) != null && it.priority != RacePriority.C && !GoalSuggestion.isCasual(it) }
        val road = timed.filter { kind(it) == Kind.ROAD }
        return buildList {
            val tenK = road.mapNotNull { r ->
                // Valeur exacte, sans arrondi : un 10 km garde son temps.
                km(r)?.takeIf { it in MIN_KM..MAX_KM }?.let { r to riegel(time(r)!!, it, RaceResults.Standard.TEN.km, exponent) }
            }
            if (tenK.size >= 2) add(Progress(TEN_K_KEY, "Équivalent 10 km", Kind.ROAD, false, tenK))
            RaceResults.Standard.entries.forEach { s ->
                val list = road.filter { RaceResults.Standard.of(km(it)) == s }
                if (list.isNotEmpty()) add(Progress(s.name, s.label, Kind.ROAD, false, list.map { it to time(it)!! }))
            }
            val trails = timed.filter { kind(it) == Kind.TRAIL }.mapNotNull { r ->
                effortKm(r)?.takeIf { it > 0 }?.let { r to (time(r)!! / it).roundToInt() }
            }
            if (trails.isNotEmpty()) add(Progress("trail", "Trail (allure au km-effort)", Kind.TRAIL, true, trails))
            TriFormat.entries.forEach { f ->
                val list = timed.filter { kind(it) == Kind.TRIATHLON && TriFormat.of(it.triFormat) == f }
                if (list.isNotEmpty()) add(Progress("tri_${f.key}", "Triathlon ${f.label}", Kind.TRIATHLON, false, list.map { it to time(it)!! }))
            }
        }
    }

    const val ALL_KEY = "all"
    private const val TRAIL_KEY = "trail"
    private const val TRI_KEY = "tri"

    /** Entrée du sélecteur de Courses › Passées ; il pilote les chiffres, le graphique et la liste. */
    data class Choice(val key: String, val label: String)

    /** Toutes, puis chaque distance de route courue, le trail, chaque format de triathlon (ceux qui ont une course). */
    fun choices(races: List<RaceEntity>, today: LocalDate): List<Choice> {
        val past = entries(races, today)
        return buildList {
            add(Choice(ALL_KEY, "Toutes"))
            RaceResults.Standard.entries.forEach { s ->
                if (past.any { kind(it) == Kind.ROAD && RaceResults.Standard.of(km(it)) == s }) add(Choice(s.name, s.label))
            }
            if (past.any { kind(it) == Kind.TRAIL }) add(Choice(TRAIL_KEY, "Trail"))
            TriFormat.entries.forEach { f ->
                if (past.any { kind(it) == Kind.TRIATHLON && TriFormat.of(it.triFormat) == f }) add(Choice("${TRI_KEY}_${f.key}", "Triathlon ${f.name}"))
            }
            if (past.any { kind(it) == Kind.TRIATHLON && TriFormat.of(it.triFormat) == null }) add(Choice(TRI_KEY, "Triathlon"))
        }
    }

    /** La course appartient-elle au choix [key] du sélecteur ? */
    fun matches(race: RaceEntity, key: String): Boolean = when {
        key == ALL_KEY -> true
        key == TRAIL_KEY -> kind(race) == Kind.TRAIL
        key == TRI_KEY -> kind(race) == Kind.TRIATHLON && TriFormat.of(race.triFormat) == null
        key.startsWith("${TRI_KEY}_") -> kind(race) == Kind.TRIATHLON && TriFormat.of(race.triFormat)?.key == key.removePrefix("${TRI_KEY}_")
        else -> kind(race) == Kind.ROAD && RaceResults.Standard.of(km(race))?.name == key
    }

    /** Série du graphique pour un choix : l'équivalent 10 km pour « Toutes ». */
    fun seriesKey(key: String): String = if (key == ALL_KEY) TEN_K_KEY else key

    /**
     * Chiffres de tête d'une série : record et dernière course, écart du meilleur des 12 derniers mois au meilleur des
     * 12 mois d'avant (négatif = plus rapide ; null s'il manque l'une des deux périodes), nombre de courses du choix.
     */
    data class Summary(val record: Pair<RaceEntity, Int>?, val last: Pair<RaceEntity, Int>?, val yearDelta: Int?, val count: Int)

    fun summary(progress: Progress?, count: Int, today: LocalDate): Summary {
        val points = progress?.points.orEmpty()
        val yearAgo = today.minusYears(1).toString()
        val twoYearsAgo = today.minusYears(2).toString()
        val recent = points.filter { it.first.date > yearAgo }.minOfOrNull { it.second }
        val before = points.filter { it.first.date in twoYearsAgo..yearAgo }.minOfOrNull { it.second }
        return Summary(
            record = points.minByOrNull { it.second },
            last = points.maxByOrNull { it.first.date },
            yearDelta = if (recent != null && before != null) recent - before else null,
            count = count,
        )
    }

    /**
     * Objectif de la prochaine course de la série, pour la ligne pointillée du graphique : temps visé (ramené au
     * 10 km pour l'équivalent), allure au km-effort pour un trail. Null sans course à venir avec un temps visé.
     */
    fun goalLine(races: List<RaceEntity>, key: String, today: LocalDate, exponent: Double = GoalSuggestion.RIEGEL): Pair<Int, String>? {
        val upcoming = races.filter { !it.dismissed && it.date >= today.toString() }.sortedBy { it.date }
        fun goal(race: RaceEntity): Int? = RaceResults.goalSeconds(race.goal, parsingKm(race))
        return when (val series = seriesKey(key)) {
            TEN_K_KEY -> upcoming.firstNotNullOfOrNull { r ->
                val km = km(r)?.takeIf { kind(r) == Kind.ROAD && it in MIN_KM..MAX_KM } ?: return@firstNotNullOfOrNull null
                goal(r)?.let { g -> riegel(g, km, RaceResults.Standard.TEN.km, exponent) to "objectif ${RaceLabels.shortName(r.name)}" }
            }
            TRAIL_KEY -> upcoming.firstNotNullOfOrNull { r ->
                val effort = effortKm(r)?.takeIf { kind(r) == Kind.TRAIL && it > 0 } ?: return@firstNotNullOfOrNull null
                goal(r)?.let { g -> (g / effort).roundToInt() to "objectif ${RaceLabels.shortName(r.name)}" }
            }
            else -> upcoming.firstOrNull { matches(it, series) && goal(it) != null }?.let { r -> goal(r)!! to "objectif ${RaceLabels.shortName(r.name)}" }
        }
    }

    /** Valeur lisible d'un point : « 41:12 », « 5:07 /km-effort ». */
    fun progressValue(p: Progress, seconds: Int): String = if (p.pace) paceText(seconds, "km-effort") else RaceResults.format(seconds)

    /** Verdict du graphique : meilleure course de la série et écart de la dernière. */
    fun progressVerdict(p: Progress): String {
        val best = p.points.minBy { it.second }
        val last = p.points.maxBy { it.first.date }
        if (p.points.size == 1) return "1 course : ${progressValue(p, last.second)} (${day(last.first)})."
        if (last.first.id == best.first.id && last.second == best.second) {
            return "${p.points.size} courses ; la dernière est la meilleure : ${progressValue(p, best.second)} (${day(best.first)})."
        }
        return "${p.points.size} courses ; meilleure : ${progressValue(p, best.second)} (${day(best.first)}) ; " +
            "dernière : ${progressValue(p, last.second)}, ${RaceResults.delta(last.second, best.second)}."
    }

    private fun exponentText(exponent: Double?) =
        if (exponent != null) "ton exposant de Riegel ${"%.2f".format(Locale.FRENCH, exponent)}" else "Riegel, exposant 1,06"

    /** Section du contexte du coach ; null sans course passée avec un temps. */
    fun describe(races: List<RaceEntity>, exponent: Double?, today: LocalDate): String? {
        val timed = entries(races, today).filter { time(it) != null }
        if (timed.isEmpty()) return null
        val e = exponent ?: GoalSuggestion.RIEGEL
        return buildString {
            val watchOnly = timed.count { it.officialSeconds == null }
            append("${timed.size} course(s) avec un temps, du ${timed.last().date} au ${timed.first().date}")
            appendLine(if (watchOnly > 0) " ; $watchOnly sans temps officiel (temps montre retenu)." else ", toutes au temps officiel.")
            val records = RaceResults.records(races)
            if (records.isNotEmpty()) {
                appendLine("Records sur route : " + records.entries.joinToString(" · ") { (s, r) -> "${s.label} ${RaceResults.format(time(r)!!)} (${RaceLabels.shortName(r.name)}, ${r.date})" })
            }
            val trail = trailRecords(races)
            if (trail.isNotEmpty()) {
                appendLine("Trail, meilleure allure au km-effort par catégorie ITRA : " + trail.entries.joinToString(" ; ") { (s, r) -> trailLine(s, r) + " (${r.date})" })
            }
            val tri = triRecords(races)
            if (tri.isNotEmpty()) {
                appendLine("Triathlon : " + tri.entries.joinToString(" · ") { (f, r) -> "${f.label} ${RaceResults.format(time(r)!!)} (${RaceLabels.shortName(r.name)}, ${r.date})" })
            }
            best(races, e)?.let { appendLine("Meilleure performance sur route (${exponentText(exponent)}) : ${bestLine(it)}.") }
        }.trim()
    }

    /** Message prérempli du bouton « Retrouver dans COROS » (envoyé seulement si l'athlète le valide). */
    fun findDraft(today: LocalDate): String =
        "Retrouve dans mon historique COROS depuis le ${today.minusMonths(12)} les courses officielles qui manquent à mon historique " +
            "(find_past_races), puis ajoute celles qui en sont sûrement avec add_race (temps montre, priorité B si tu ne sais pas ; " +
            "sport trail et D+ pour un trail). Liste-moi celles dont tu doutes au lieu de les ajouter."
}
