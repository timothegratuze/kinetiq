package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosMcpClient
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Fiche de séance COROS (`queryActivitySummary`, `getActivityDetail` avant le 17/12/2026 ; texte constaté le 16/10/2026) :
 * « Training Load: 42 », « Aerobic TE: 2.1 », « Training Focus: Base », « Perceived Effort: Very Easy »…
 */
object ActivityDetailParser {
    private fun text(block: String, label: String): String? =
        Regex("""^\s*${Regex.escape(label)}:\s*(.+?)\s*$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(block)?.groupValues?.get(1)

    private fun number(value: String?): Double? = value?.let { Regex("""-?\d+(?:[.,]\d+)?""").find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }

    private fun paceSeconds(value: String?): Int? = value?.let { Regex("""(\d+):(\d{2})""").find(it) }?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }

    fun parse(text: String, activity: ActivityLogEntity): ActivityDetailEntity = ActivityDetailEntity(
        labelId = activity.labelId,
        date = activity.date,
        sportType = activity.sportType,
        corosLoad = number(text(text, "Training Load"))?.roundToInt(),
        aerobicTe = number(text(text, "Aerobic TE")),
        anaerobicTe = number(text(text, "Anaerobic TE")),
        focus = text(text, "Training Focus"),
        perceivedEffort = text(text, "Perceived Effort"),
        performance = text(text, "Performance"),
        avgCadence = number(text(text, "Average Cadence"))?.roundToInt(),
        avgStrideM = number(text(text, "Average Stride Length")),
        avgPower = number(text(text, "Average Power"))?.roundToInt(),
        adjustedPaceSec = paceSeconds(text(text, "Adjusted Pace")),
    )

    /**
     * Ressenti saisi dans COROS → RPE sur 10 (échelle de Borg CR-10 : très facile 2, facile 3, modéré 5, difficile 7,
     * très difficile 9, maximal 10). Un chiffre « 6/10 » est repris tel quel ; null si inconnu.
     */
    fun rpe(perceivedEffort: String?): Int? {
        val label = perceivedEffort?.trim()?.lowercase() ?: return null
        Regex("""\b(10|[1-9])\s*(?:/\s*10)?\b""").find(label)?.let { return it.groupValues[1].toInt() }
        return when {
            "max" in label -> 10
            "very hard" in label || "extremely hard" in label -> 9
            "hard" in label -> 7
            "moderate" in label || "medium" in label -> 5
            "very easy" in label || "very light" in label -> 2
            "easy" in label || "light" in label -> 3
            else -> null
        }
    }

    /** Une ligne pour le coach : charge, effets d'entraînement, type, ressenti. */
    fun describe(d: ActivityDetailEntity): String = listOfNotNull(
        d.corosLoad?.let { "charge COROS $it" },
        if (d.aerobicTe != null || d.anaerobicTe != null) "effet aérobie ${d.aerobicTe.fr()} / anaérobie ${d.anaerobicTe.fr()}" else null,
        d.focus?.let { "type $it" },
        d.performance?.let { "forme $it" },
        d.perceivedEffort?.let { "ressenti COROS $it" },
    ).joinToString(", ")

    private fun Double?.fr(): String = this?.let { "%.1f".format(Locale.FRENCH, it) } ?: "—"
}

/**
 * Tours d'une course ou d'une sortie vélo (`queryActivityLapData`, JSON constaté le 16/10/2026) : groupes de tours
 * (`type` 10 = tours au km), distances en cm, allures en s/km, temps au sol en ms, oscillation verticale en mm,
 * ratio vertical en dixièmes de %, foulée en cm.
 *
 * Indicateurs, d'après la revue de littérature du projet :
 * - découplage FC / allure corrigée du dénivelé entre 1re et 2e moitié, échauffement exclu (repères de terrain
 *   < 5 % / 5-10 % / > 10 %, Friel ; lien avec la performance au marathon, Smyth 2022) ;
 * - efficacité vitesse/FC sur les footings stables, à suivre en tendance (Vesterinen 2014, Nuuttila 2022) ;
 * - fractionné : régularité (CV des allures), perte d'allure de la 2e moitié, dérive de FC ;
 * - dynamiques de course (temps au sol, cadence, foulée) : début contre fin, montrées sans jugement — leur lien avec
 *   la performance ou les blessures est faible.
 */
object LapAnalysis {
    data class Lap(
        val distanceM: Double,
        val seconds: Double,
        val paceSec: Double?,
        val adjustedPaceSec: Double?,
        val hr: Int?,
        val power: Int?,
        val cadence: Int?,
        val groundMs: Int?,
        val strideCm: Int?,
        val oscillationMm: Int?,
        /** Ratio vertical en dixièmes de % (`strideRatio`). */
        val verticalRatioTenths: Int? = null,
        /** FC maximale du tour (`maxHr`). */
        val maxHr: Int? = null,
        /** Sorte de tour (`mode`, absent avant le 17/12/2026) : 0 automatique, 1 manuel, sinon étape ([STEP_MODES]). */
        val mode: Int = 0,
    ) {
        /** Vitesse corrigée du dénivelé (m/min), ou brute à défaut. */
        val speed: Double? get() = (adjustedPaceSec ?: paceSec)?.takeIf { it > 0 }?.let { 60_000.0 / it }
    }

    data class Result(
        val lines: List<String>,
        val efficiency: Double?,
        val decouplingPct: Double?,
        /** Répétitions d'un fractionné (vide pour une sortie continue). */
        val work: List<Lap> = emptyList(),
    ) {
        val text: String get() = lines.joinToString("\n")
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Tour gardé en base : distance (m), durée (s), allure brute et corrigée (s/km), FC moyenne et maximale. FC max à 0 :
     * COROS ne la donne pas ; absente : tour gardé avant qu'elle ne le soit (25/12/2026), à relire une fois ([lacksMaxHr]).
     */
    @Serializable
    private data class Stored(val d: Double, val s: Double, val p: Double? = null, val a: Double? = null, val h: Int? = null, val m: Int? = null)

    /** Tours gardés pour la comparaison avec la même séance, la répartition de l'intensité et la FC max observée (JSON compact). */
    fun encode(laps: List<Lap>): String =
        json.encodeToString(STORED, laps.map { Stored(it.distanceM.round1(), it.seconds.round1(), it.paceSec?.round1(), it.adjustedPaceSec?.round1(), it.hr, it.maxHr ?: 0) })

    private fun parse(text: String?): List<Stored> =
        if (text.isNullOrBlank()) emptyList() else runCatching { json.decodeFromString(STORED, text) }.getOrDefault(emptyList())

    /** Tours gardés, relus. Sans distance, durée ni allure : étape dont seules les FC sont connues ([withMaxHr]). */
    fun decode(text: String?): List<Lap> = parse(text).map { lap ->
        Lap(lap.d, lap.s, lap.p, lap.a, lap.h, null, null, null, null, null, maxHr = lap.m?.takeIf { it > 0 })
    }

    /** Tours gardés avant leur FC max. Sans FC moyenne (vélo sans capteur), il n'y a rien à relire. */
    fun lacksMaxHr(stored: String?): Boolean = parse(stored).any { it.h != null && it.m == null }

    /**
     * Tours gardés [stored], complétés de la FC max des mêmes tours dans la réponse COROS [text] ; absente, elle est notée
     * 0 pour ne pas redemander la séance à chaque synchro. Aucun tour gardé n'est remplacé : depuis le 17/12/2026, COROS ne
     * redonne plus les tours au km d'une séance structurée, et ses étapes à leur place changeraient la répartition de
     * l'intensité et le recalage des allures. Elles sont ajoutées réduites à leurs FC : sans distance ni allure, seule la
     * FC max observée ([HrMax]) les lit.
     */
    fun withMaxHr(stored: String, text: String): String {
        val laps = parse(stored)
        // Sans la séance entière (-1) : sa FC moyenne laisserait passer un pic du capteur pendant l'échauffement.
        val groups = groups(text).filterKeys { it != -1 }.values
        val same = groups.firstOrNull { group ->
            group.size == laps.size && group.zip(laps).all { (lap, kept) -> near(lap.distanceM, kept.d) && near(lap.seconds, kept.s) }
        }
        val completed = if (same != null) {
            laps.zip(same) { kept, lap -> kept.copy(m = lap.maxHr ?: 0) }
        } else {
            laps.map { it.copy(m = 0) } + groups.flatten().filter { it.hr != null && it.maxHr != null }.map { Stored(0.0, 0.0, h = it.hr, m = it.maxHr) }
        }
        return json.encodeToString(STORED, completed)
    }

    /** Même mesure, aux arrondis de COROS près. */
    private fun near(a: Double, b: Double): Boolean = abs(a - b) <= maxOf(1.0, b * 0.01)

    private val STORED = ListSerializer(Stored.serializer())

    private fun Double.round1(): Double = (this * 10).roundToInt() / 10.0

    private fun JsonObject.num(key: String): Double? = (get(key) as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
    private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull ?: num(key)?.roundToInt()

    /**
     * Groupes de tours par type, constatés le 20/10/2026 : 10 = au km, 11 et 12 = tranches de 5 et 10 km, -1 = séance
     * entière, 2 = tours de la montre (étapes d'une séance structurée, tours manuels). Sur une séance structurée, les
     * tranches reprennent les étapes sans distance ni allure. Depuis le 17/12/2026, COROS ne donne plus que -1 et 2.
     */
    fun groups(text: String): Map<Int, List<Lap>> {
        val groups = lapGroups(text) ?: return emptyMap()
        return groups.mapNotNull { g ->
            val o = g as? JsonObject ?: return@mapNotNull null
            val type = o.int("type") ?: return@mapNotNull null
            val laps = (o["laps"] as? JsonArray).orEmpty().mapNotNull { l ->
                val lap = l as? JsonObject ?: return@mapNotNull null
                val seconds = lap.num("time") ?: return@mapNotNull null
                Lap(
                    distanceM = (lap.num("distance") ?: 0.0) / 100.0,
                    seconds = seconds,
                    paceSec = lap.num("avgPace")?.takeIf { it > 0 },
                    adjustedPaceSec = lap.num("adjustedPace")?.takeIf { it > 0 },
                    hr = lap.int("avgHr")?.takeIf { it > 0 },
                    power = lap.int("avgPower")?.takeIf { it > 0 },
                    cadence = lap.int("avgCadence")?.takeIf { it > 0 },
                    groundMs = lap.int("groundTime")?.takeIf { it > 0 },
                    strideCm = lap.int("avgStrideLength")?.takeIf { it > 0 },
                    oscillationMm = lap.int("strideHeight")?.takeIf { it > 0 },
                    verticalRatioTenths = lap.int("strideRatio")?.takeIf { it > 0 },
                    maxHr = lap.int("maxHr")?.takeIf { it > 0 },
                    mode = lap.int("mode") ?: 0,
                )
            }
            type to laps
        }.toMap()
    }

    private fun lapGroups(text: String): JsonArray? {
        val start = text.indexOf('{').takeIf { it >= 0 } ?: return null
        val root = runCatching { json.parseToJsonElement(text.substring(start, text.lastIndexOf('}') + 1)) as JsonObject }.getOrNull() ?: return null
        return root["lapGroups"] as? JsonArray
    }

    /**
     * Réponse de tours exploitable : JSON avec sa liste `lapGroups`, vide comprise. Sinon (message, réponse tronquée,
     * séance pas encore finie), rien n'est gardé : la séance reste à lire, au lieu d'être figée sans tours ni foulée.
     */
    fun readable(text: String): Boolean = !LiveActivity.inProgress(text) && lapGroups(text) != null

    /** Séance récente gardée sans tours : relue, COROS ne les donnant pas toujours le soir même. */
    const val REREAD_DAYS = 7L

    /** Tours vides : aucune distance ni allure (groupe recopié sans mesures). */
    fun isBlank(laps: List<Lap>): Boolean = laps.isNotEmpty() && laps.none { it.distanceM > 0 || it.paceSec != null }

    /** Étapes d'une séance structurée : travail, repos, échauffement, retour au calme. */
    private val STEP_MODES = 2..5

    private fun hasSteps(laps: List<Lap>): Boolean = laps.any { it.mode in STEP_MODES }

    /** Tours de la montre réglée sur un tour par km (sortie libre) : la plupart font 1 km, et ce ne sont pas des étapes (6 x 1000 m). */
    private fun isKmAutoLap(laps: List<Lap>): Boolean =
        laps.size >= 2 && !hasSteps(laps) && laps.count { it.distanceM in 950.0..1050.0 } * 2 >= laps.size

    /** Tours à garder en base ; vide (« ») quand COROS n'en donne aucun, pour ne pas les relire à chaque synchro. */
    fun store(laps: List<Lap>): String = if (laps.isEmpty()) "" else encode(laps)

    /**
     * Tours gardés à relire : jamais lus, vides d'avant le 21/10/2026 (« [] ») ou sans mesures ; aucun (« ») sur une
     * séance [recent] ([REREAD_DAYS] jours).
     */
    fun needsReread(stored: String?, recent: Boolean = false): Boolean =
        stored == null || stored == "[]" || (recent && stored == "") || isBlank(decode(stored))

    /**
     * Tours au km, et tours de la séance structurée : le groupe hors km, tranches et séance entière le plus fourni,
     * mesures comprises, gardé s'il contient des répétitions (sinon les tours au km suffisent) ou s'il n'y a que lui : depuis
     * le 17/12/2026, plus de tours au km sur une séance structurée. Sortie libre (constaté le 21/10/2026) : pas de tours
     * au km (type 10), mais des tours de la montre d'un km (type 2), pris à la place.
     */
    fun split(text: String): Pair<List<Lap>, List<Lap>> {
        val groups = groups(text)
        val km = groups[10] ?: groups[2]?.takeIf(::isKmAutoLap).orEmpty()
        val structured = groups.filterKeys { it !in setOf(10, 11, 12, -1) }.values
            .filter { g -> g.count { it.distanceM > 0 && it.paceSec != null } * 2 >= g.size }
            .maxByOrNull { it.size }
            ?.takeIf { workLaps(it).isNotEmpty() || (km.isEmpty() && hasSteps(it)) }
            .orEmpty()
        return km to structured
    }

    private fun pace(sec: Double): String = Pace.format(sec)
    private fun length(m: Double): String = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else "${(m / 1000).fr(1)} km"
    private fun pct(v: Double): String = "%+.1f".format(Locale.FRENCH, v) + " %"

    /**
     * Tours de travail d'un fractionné : nettement plus rapides que la médiane (au moins 3), d'au moins 25 s
     * (un 30/30 enregistré à 29,9 s compte ; les lignes droites de 20 s non).
     */
    fun workLaps(laps: List<Lap>, pace: (Lap) -> Double? = { it.paceSec }): List<Lap> {
        val paces = laps.mapNotNull(pace).sorted()
        if (paces.size < 5) return emptyList()
        val median = paces[paces.size / 2]
        val fast = laps.filter { (pace(it) ?: Double.MAX_VALUE) < median * 0.92 && it.seconds >= 25 }
        return if (fast.size >= 3) fast else emptyList()
    }

    /**
     * Fractionné repéré dans les tours au km : tours complets, à l'allure corrigée du dénivelé. Constaté le 31/10/2026 :
     * un footing fini en descente (2 km 9 % plus vite en brut, 4 % en corrigé) et son dernier tour partiel passaient
     * pour 3 répétitions, et sortaient du graphique d'efficacité et de la foulée.
     */
    fun kmWorkLaps(kmLaps: List<Lap>): List<Lap> = workLaps(kmLaps.filter { it.distanceM >= 900 }) { it.adjustedPaceSec ?: it.paceSec }

    // Repère VO2max du coach (Prompts) : 10 à 18 min cumulées, récupération trottinée sur les formats courts.
    private val VO2_TITLE = Regex("""\bvma\b|vo2|\b\d{2}\s*/\s*\d{2}\b""", RegexOption.IGNORE_CASE)
    private val NOT_VO2_TITLE = Regex("""seuil|tempo|threshold|allure|\bAS\s?\d|marathon|semi|côtes|cotes|spécifique|\bSL\b""", RegexOption.IGNORE_CASE)
    private const val VO2_MIN_MINUTES = 10
    private const val VO2_MAX_MINUTES = 18

    /**
     * Séance de VMA : d'après le titre (« VMA », « 30/30 »), sinon répétitions de 5 min au plus ; jamais un seuil,
     * une allure spécifique ou des côtes (le repère de 10 à 18 min ne s'y applique pas).
     */
    private fun isVo2(title: String, work: List<Lap>): Boolean {
        val t = CorosTitles.repair(title)
        return when {
            NOT_VO2_TITLE.containsMatchIn(t) -> false
            VO2_TITLE.containsMatchIn(t) -> true
            else -> work.map { it.seconds }.average() <= 300
        }
    }

    /**
     * Temps de travail cumulé des répétitions (tours de la séance seulement : un tour au km mêle travail et
     * récupération) ; sur une séance de VMA, comparé au repère, et récupérations des formats courts (1 min au plus)
     * faites à l'arrêt ou en marchant : plus de 2,5 fois l'allure des répétitions, soit nettement sous 50 % de VMA.
     */
    private fun workTime(structured: List<Lap>, work: List<Lap>, title: String, run: Boolean): List<String> {
        val minutes = (work.sumOf { it.seconds } / 60).roundToInt()
        if (!run || !isVo2(title, work)) return listOf("Temps de travail : $minutes min cumulées sur ${work.size} répétitions.")
        val verdict = when {
            minutes < VO2_MIN_MINUTES -> "en dessous du repère"
            minutes > VO2_MAX_MINUTES -> "au-dessus du repère"
            else -> "dans le repère"
        }
        val lines = mutableListOf(
            "Temps de travail : $minutes min cumulées sur ${work.size} répétitions, $verdict pour une séance de VMA ($VO2_MIN_MINUTES à $VO2_MAX_MINUTES min).",
        )
        if (work.map { it.seconds }.average() <= 60) {
            val first = structured.indexOf(work.first())
            val last = structured.lastIndexOf(work.last())
            val recoveries = if (first < 0 || last < first) emptyList() else structured.subList(first, last + 1).filter { it !in work }
            val workPace = work.mapNotNull { it.paceSec }.average()
            val still = recoveries.count { r -> r.distanceM < 20 || (r.paceSec ?: Double.MAX_VALUE) > workPace * 2.5 }
            if (recoveries.size >= 2 && still * 2 >= recoveries.size) {
                lines += "Récupérations : $still sur ${recoveries.size} à l'arrêt ou en marchant (repère sur les formats courts : trottiner, environ 50 % de VMA)."
            }
        }
        return lines
    }

    /**
     * Sortie continue (footing, sortie longue, tempo continu) : aucun fractionné, ni dans les tours de la séance
     * (parfois trop peu nombreux pour le repérer) ni dans les tours au km.
     */
    fun isContinuous(kmLaps: List<Lap>, structured: List<Lap>): Boolean = workLaps(structured).isEmpty() && kmWorkLaps(kmLaps).isEmpty()

    /**
     * Analyse : [kmLaps] = tours au km (type 10) ; [structured] = étapes de la séance, s'il y en a.
     * [isKey] : séance clé (pas d'indice d'efficacité, réservé aux footings stables). [title] et [run] : repère
     * VO2max d'une séance de VMA en course.
     */
    fun analyze(kmLaps: List<Lap>, structured: List<Lap> = emptyList(), isKey: Boolean = false, title: String = "", run: Boolean = false): Result? {
        val lines = mutableListOf<String>()
        var efficiency: Double? = null
        var decoupling: Double? = null
        val work = if (structured.isNotEmpty()) workLaps(structured) else kmWorkLaps(kmLaps)
        if (work.isNotEmpty()) {
            val paces = work.mapNotNull { it.paceSec }
            val mean = paces.average()
            val cv = sqrt(paces.sumOf { (it - mean) * (it - mean) } / paces.size) / mean * 100
            val half = paces.size / 2
            val fade = (paces.drop(paces.size - half).average() / paces.take(half).average() - 1) * 100
            lines += "Fractionné : ${work.size} répétitions à ${pace(mean)}/km en moyenne, régularité ${"%.1f".format(Locale.FRENCH, cv)} % " +
                "(repère de terrain : < 3 % = régulier), 2e moitié ${pct(fade)} d'allure."
            if (structured.isNotEmpty()) lines += workTime(structured, work, title, run)
            val hrs = work.mapNotNull { it.hr }
            if (hrs.size >= 3) lines += "FC des répétitions : ${hrs.first()} → ${hrs.last()} bpm (dérive ${hrs.last() - hrs.first()} bpm)."
        }
        // Échauffement exclu : 2 premiers km (~10 min), puis deux moitiés.
        val steady = kmLaps.filter { it.distanceM >= 900 }.drop(2)
        val totalMin = kmLaps.sumOf { it.seconds } / 60
        if (work.isEmpty() && steady.size >= 4 && totalMin >= 45) {
            val half = steady.size / 2
            fun ratio(list: List<Lap>): Double? {
                val pairs = list.mapNotNull { l -> l.hr?.let { hr -> l.speed?.let { hr / it } } }
                return pairs.takeIf { it.isNotEmpty() }?.average()
            }
            val first = ratio(steady.take(half))
            val second = ratio(steady.drop(half))
            if (first != null && second != null) {
                decoupling = (second / first - 1) * 100
                val verdict = when {
                    decoupling < 5 -> "bonne tenue aérobie"
                    decoupling < 10 -> "à surveiller (chaleur, hydratation, fatigue)"
                    else -> "allure trop ambitieuse ou fatigue"
                }
                lines += "Découplage FC / allure corrigée du dénivelé : ${pct(decoupling)} entre 1re et 2e moitié — $verdict (repères de terrain 5 et 10 %)."
            }
        }
        if (work.isEmpty() && !isKey && steady.size >= 2) {
            val pairs = steady.mapNotNull { l -> l.hr?.let { hr -> l.speed?.let { it / hr } } }
            if (pairs.isNotEmpty()) {
                efficiency = pairs.average()
                lines += "Efficacité (vitesse corrigée / FC) : ${"%.2f".format(Locale.FRENCH, efficiency)} m/min par battement — à comparer à tes autres footings."
            }
        }
        // Dynamiques : tiers de début contre tiers de fin (hors échauffement).
        val base = kmLaps.filter { it.distanceM >= 900 }.drop(1)
        if (base.size >= 6) {
            val third = base.size / 3
            fun avg(list: List<Lap>, f: (Lap) -> Int?) = list.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
            val parts = listOfNotNull(
                avg(base.take(third)) { it.groundMs }?.let { a -> avg(base.takeLast(third)) { it.groundMs }?.let { b -> "temps au sol ${a.roundToInt()} → ${b.roundToInt()} ms" } },
                avg(base.take(third)) { it.cadence }?.let { a -> avg(base.takeLast(third)) { it.cadence }?.let { b -> "cadence ${a.roundToInt()} → ${b.roundToInt()} pas/min" } },
                avg(base.take(third)) { it.strideCm }?.let { a -> avg(base.takeLast(third)) { it.strideCm }?.let { b -> "foulée ${(a / 100).fr(2)} → ${(b / 100).fr(2)} m" } },
            )
            if (parts.isNotEmpty()) lines += "Foulée, début → fin : ${parts.joinToString(", ")} (un temps au sol qui monte et une cadence qui baisse en fin de sortie signent souvent la fatigue)."
        }
        if (kmLaps.size >= 2) {
            lines += "Tours : " + kmLaps.filter { it.distanceM >= 900 }.joinToString(" · ") { l ->
                listOfNotNull(l.paceSec?.let { pace(it) }, l.hr?.let { "$it" }).joinToString(" ")
            } + " (allure/km FC)"
        } else if (structured.size >= 2) {
            lines += "Étapes : " + structured.filter { it.distanceM > 0 }.joinToString(" · ") { l ->
                listOfNotNull(length(l.distanceM), l.paceSec?.let { pace(it) }, l.hr?.let { "$it" }).joinToString(" ")
            } + " (distance, allure/km, FC)"
        }
        return if (lines.isEmpty()) null else Result(lines, efficiency, decoupling, work)
    }

}

/** Lit et garde le détail COROS des séances (une fois par séance), tours compris pour la course et le vélo. */
class ActivityDetailSync(private val mcp: CorosMcpClient, private val db: CoachDatabase) {
    private companion object {
        /** Fiche de séance : nom actuel, puis celui d'avant le 17/12/2026. */
        val SUMMARY_TOOLS = listOf("queryActivitySummary", "getActivityDetail")
    }

    private suspend fun call(name: String, activity: ActivityLogEntity): String? = mcp.callForActivity(name, activity)

    private fun isRunOrBike(a: ActivityLogEntity): Boolean = DashboardStats.isRunOrBike(a.sport)

    private fun isRun(a: ActivityLogEntity): Boolean = DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN

    private fun kmAndStructured(laps: String): Pair<List<LapAnalysis.Lap>, List<LapAnalysis.Lap>> = LapAnalysis.split(laps)

    /** Foulée d'une course depuis ses tours (une ligne même sans dynamiques : la sortie n'est plus relue). */
    private suspend fun storeForm(activity: ActivityLogEntity, laps: String) {
        val (km, structured) = kmAndStructured(laps)
        val isKey = KeySession.matches(activity.title, activity.durationSeconds, true)
        val continuous = LapAnalysis.isContinuous(km, structured) && !RunningForm.isIntervalTitle(activity.title)
        db.runningForm().upsert(RunningForm.from(activity, km, continuous && !isKey, continuous, structured))
    }

    /** Fractionnés antérieurs du même sport dont les tours sont gardés (6 derniers mois). */
    private suspend fun previousWork(activity: ActivityLogEntity): List<SameSession.Previous> {
        val sport = DashboardStats.category(activity.sport)
        val from = runCatching { java.time.LocalDate.parse(activity.date).minusDays(SameSession.LOOKBACK_DAYS).toString() }.getOrNull() ?: return emptyList()
        val sports = db.metrics().activitiesBetween(from, activity.date).associate { it.labelId to DashboardStats.category(it.sport) }
        return db.details().between(from, activity.date)
            .filter { it.labelId != activity.labelId && it.laps != null && sports[it.labelId] == sport }
            .mapNotNull { d -> LapAnalysis.workLaps(LapAnalysis.decode(d.laps)).takeIf { it.isNotEmpty() }?.let { SameSession.Previous(d.date, it) } }
    }

    /** Ligne « Même séance que le… » insérée avant la liste des tours ou des étapes. */
    private fun withComparison(lines: List<String>, comparison: String?): String {
        if (comparison == null) return lines.joinToString("\n")
        val at = lines.indexOfFirst { it.startsWith("Tours :") || it.startsWith("Étapes :") }.takeIf { it >= 0 } ?: lines.size
        return (lines.take(at) + comparison + lines.drop(at)).joinToString("\n")
    }

    /** Lecture d'une séance : gardée en base, encore en cours sur la montre (rien n'est gardé), ou COROS sans réponse. */
    sealed interface Reading {
        data class Done(val detail: ActivityDetailEntity) : Reading
        data object InProgress : Reading
        data object Unavailable : Reading
    }

    /** Détail d'une séance ([read]) ; null si elle n'est pas finie ou si COROS ne répond pas. */
    suspend fun fetch(activity: ActivityLogEntity, force: Boolean = false): ActivityDetailEntity? =
        (read(activity, force) as? Reading.Done)?.detail

    /**
     * Détail d'une séance : lu dans COROS s'il manque (1 appel, + 1 pour les tours en course et vélo). [force] : relu
     * et analysé de nouveau (séance étiquetée par le coach, mesures changées dans COROS).
     */
    suspend fun read(activity: ActivityLogEntity, force: Boolean = false): Reading {
        if (!force) db.details().get(activity.labelId)?.let { return Reading.Done(it) }
        val text = SUMMARY_TOOLS.firstNotNullOfOrNull { call(it, activity) } ?: return Reading.Unavailable
        if (LiveActivity.inProgress(text)) return Reading.InProgress
        var detail = ActivityDetailParser.parse(text, activity)
        if (isRunOrBike(activity)) {
            val laps = call(StrengthSync.LAP_TOOL, activity)
            if (laps != null && LiveActivity.inProgress(laps)) return Reading.InProgress
            laps?.takeIf(LapAnalysis::readable)?.let { detail = withLaps(detail, activity, it, reread = false) }
        }
        db.details().upsert(detail)
        return Reading.Done(detail)
    }

    /**
     * Tours gardés et leur analyse (comparaison avec la même séance comprise), recalculée à chaque lecture : une relecture
     * remplace l'ancienne analyse, absences comprises. [reread] : tours relus encore sans mesures, gardés vides pour
     * ne plus être relus.
     */
    private suspend fun withLaps(detail: ActivityDetailEntity, activity: ActivityLogEntity, laps: String, reread: Boolean): ActivityDetailEntity {
        val (km, structured) = kmAndStructured(laps)
        val kept = structured.ifEmpty { km }
        val r = LapAnalysis.analyze(km, structured, KeySession.matches(activity.title, activity.durationSeconds, true), activity.title, isRun(activity))
        val comparison = r?.work?.takeIf { it.isNotEmpty() }?.let { work ->
            runCatchingCancellable { SameSession.find(work, activity.date, previousWork(activity)) }.getOrNull()?.let { SameSession.describe(work, it) }
        }
        if (isRun(activity)) storeForm(activity, laps)
        return detail.copy(
            laps = if (reread && LapAnalysis.isBlank(kept)) "" else LapAnalysis.store(kept),
            lapSummary = r?.let { withComparison(it.lines, comparison) }.orEmpty(),
            efficiency = r?.efficiency,
            decouplingPct = r?.decouplingPct,
        )
    }

    /**
     * Foulée des courses passées dont le détail a été lu avant l'onglet Foulée : tours relus une fois
     * (au plus [max] par passage, les plus récentes d'abord). Sorties récentes gardées sans mesures : relues aussi.
     */
    suspend fun enrichForm(since: String, max: Int = 10, today: java.time.LocalDate = java.time.LocalDate.now()): Int {
        val empty = db.runningForm().since(today.minusDays(LapAnalysis.REREAD_DAYS).toString()).filterNot(RunningForm::hasDynamics).map { it.labelId }
        val known = db.runningForm().ids().toSet() - empty.toSet()
        val pending = db.metrics().activitiesSince(since).filter { isRun(it) && it.labelId !in known }.sortedByDescending { it.date }.take(max)
        return pending.mapInParallel { a -> call(StrengthSync.LAP_TOOL, a)?.takeIf(LapAnalysis::readable)?.let { storeForm(a, it); true } ?: false }.count { it }
    }

    /**
     * Tours des courses et sorties vélo détaillées avant qu'ils ne soient gardés (comparaison avec la même séance,
     * répartition de l'intensité) : relus une fois, au plus [max] par passage, les plus récentes d'abord, avec leur
     * analyse recalculée. Encore sans mesures après relecture : gardés vides, plus relus.
     */
    suspend fun enrichLaps(since: String, max: Int = 6, today: java.time.LocalDate = java.time.LocalDate.now()): Int {
        val activities = db.metrics().activitiesSince(since).filter { isRunOrBike(it) }.associateBy { it.labelId }
        // Relus aussi : tours sans mesures (étapes d'une séance structurée mal choisies avant le 20/10/2026), tours vides
        // des sorties libres (tours au km de la montre ignorés avant le 21/10/2026), séances récentes sans tours et
        // courses récentes hors séance clé sans indice d'efficacité (règles d'analyse revues), avec leur analyse et leur foulée.
        val recent = today.minusDays(LapAnalysis.REREAD_DAYS).toString()
        val pending = db.details().between(since, "9999-12-31")
            .filter { d ->
                val a = activities[d.labelId] ?: return@filter false
                val fresh = d.date >= recent
                LapAnalysis.needsReread(d.laps, fresh) ||
                    (fresh && d.efficiency == null && isRun(a) && !KeySession.matches(a.title, a.durationSeconds, true))
            }
            .sortedByDescending { it.date }.take(max)
        return pending.mapInParallel { d ->
            val activity = activities.getValue(d.labelId)
            call(StrengthSync.LAP_TOOL, activity)?.takeIf(LapAnalysis::readable)?.let { laps ->
                db.details().upsert(withLaps(d, activity, laps, reread = true))
                true
            } ?: false
        }.count { it }
    }

    /**
     * FC max des tours gardés avant qu'elle ne le soit, sur la période de [HrMax] : relus une fois, au plus [max] par
     * passage, FC moyenne la plus haute d'abord (la FC max observée est là). Seule la FC max est ajoutée
     * ([LapAnalysis.withMaxHr]) : ni l'analyse, ni la foulée, ni les tours gardés ne changent.
     */
    suspend fun enrichMaxHr(max: Int = 6, today: java.time.LocalDate = java.time.LocalDate.now()): Int {
        val since = today.minusDays(HrMax.WINDOW_DAYS).toString()
        val activities = db.metrics().activitiesSince(since).filter { isRunOrBike(it) }.associateBy { it.labelId }
        val pending = db.details().between(since, today.toString())
            .filter { it.labelId in activities && LapAnalysis.lacksMaxHr(it.laps) }
            .sortedByDescending { d -> LapAnalysis.decode(d.laps).maxOf { it.hr ?: 0 } }.take(max)
        return pending.mapInParallel { d ->
            val stored = d.laps ?: return@mapInParallel false
            val text = call(StrengthSync.LAP_TOOL, activities.getValue(d.labelId))?.takeIf(LapAnalysis::readable) ?: return@mapInParallel false
            db.details().replaceLaps(d.labelId, stored, LapAnalysis.withMaxHr(stored, text)) > 0
        }.count { it }
    }

    /** Complète les séances récentes sans détail (au plus [max] par passage, les plus récentes d'abord). */
    suspend fun enrich(since: String, max: Int = 8): Int {
        val known = db.details().ids().toSet()
        val pending = db.metrics().activitiesSince(since).filter { it.labelId !in known }.sortedByDescending { it.date }.take(max)
        return pending.mapInParallel { runCatchingCancellable { fetch(it) }.getOrNull() != null }.count { it }
    }
}
