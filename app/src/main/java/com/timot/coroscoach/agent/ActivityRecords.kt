package com.timot.coroscoach.agent

/** Activité réalisée, extraite de la réponse texte de `querySportRecords`. */
data class ActivityRecord(
    val sport: String,
    val date: String,
    val title: String,
    val duration: String?,
    val distance: String?,
    val pace: String?,
    val speed: String?,
    val avgHr: Int?,
    val labelId: String,
    val sportType: String,
    /** Bloc texte complet de l'activité (sans coordonnées ni horodatages bruts). */
    val block: String,
    /** Horodatage Unix de départ COROS (secondes UTC), si présent dans `Time Window` ; null sinon. */
    val startEpochSec: Long? = null,
) {
    val durationSeconds: Int?
        get() = duration?.split(':')?.mapNotNull { it.toIntOrNull() }?.let { parts ->
            parts.fold(0) { acc, n -> acc * 60 + n }.takeIf { parts.isNotEmpty() }
        }

    /** « 13.20 km · 1:09:16 · 5:15 /km · FC 158 ». */
    fun stats(): String = listOfNotNull(distance, duration, pace ?: speed, avgHr?.let { "FC $it" }).joinToString(" · ")

    /** Débrief uniquement pour la course à pied et le vélo (pas de salle, padel, etc.). */
    val isRunOrBike: Boolean
        get() = RUN_BIKE.any { sport.contains(it, ignoreCase = true) }

    val isStrength: Boolean
        get() = sportType == StrengthParser.SPORT_TYPE || DashboardStats.category(sport) == DashboardStats.SportCategory.STRENGTH

    companion object {
        private val RUN_BIKE = listOf("run", "trail", "bike", "cycl", "ride")
    }
}

/**
 * Lit le texte COROS :
 * ```
 * 1. Outdoor Run — 2026-10-13
 *    Location: 3 x 2000 m @ 4:18-4:22
 *    Duration: 1:09:16 | Distance: 13.20 km
 *    Average Pace: 5:15 /km | Avg HR: 158 bpm | Calories: 1280 kcal
 *    LabelId: 481013624102486016 | SportType: 100
 * ```
 * Le champ « Location » porte le nom donné à l'activité (souvent celui de la séance planifiée).
 */
/**
 * Noms d'activité COROS : un nom long peut revenir coupé par une espace au milieu d'un mot (« (ve ille de course) »,
 * « paci ng imposé », constaté le 19/10/2026), ce qui trompe la détection des séances clés. Deux morceaux ne sont
 * recollés que s'ils forment un mot-clé de l'app, jamais deux mots qui existent chacun.
 */
object CorosTitles {
    private val VOCABULARY = setOf(
        "veille", "lendemain", "après", "apres", "avant", "reprise", "allure", "rythme", "course", "cursa", "carrera", "cross",
        "marathon", "semi", "trail", "accompagnement", "plaisir", "caminada", "balade", "pacer", "pacing", "meneur", "seuil",
        "fractionné", "fractionne", "tempo", "threshold", "interval", "intervals", "côtes", "cotes", "spécifique", "sortie",
        "longue", "footing", "facile", "récupération", "lignes", "droites", "pyramide", "vélo", "natation", "musculation",
    )

    private fun letters(fragment: String) = fragment.filter { it.isLetter() }.lowercase()

    fun repair(title: String): String {
        val parts = title.split(' ')
        if (parts.size < 2) return title
        val out = StringBuilder(parts[0])
        for (i in 1 until parts.size) {
            val left = letters(parts[i - 1].takeLastWhile { it.isLetter() })
            val right = letters(parts[i].takeWhile { it.isLetter() })
            val joined = left + right
            val split = left.isNotEmpty() && right.isNotEmpty() && joined in VOCABULARY && left !in VOCABULARY && right !in VOCABULARY &&
                parts[i - 1].last().isLetter() && parts[i].first().isLetter()
            out.append(if (split) "" else " ").append(parts[i])
        }
        return out.toString()
    }
}

object ActivityRecordsParser {
    private val START = Regex("""(?m)(?:^|\s)(\d+)\.\s+([A-Za-z][A-Za-z ]*?)\s+[—-]\s+(\d{4}-\d{2}-\d{2})""")
    private val NOISE = Regex("""^\s*(Start |End )?(Coordinates|Time Window)\s*:.*$""", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<ActivityRecord> {
        val starts = START.findAll(text).toList()
        return starts.mapIndexedNotNull { i, match ->
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else text.length
            val body = text.substring(match.range.last + 1, end)
            val labelId = Regex("""LabelId:\s*(\d+)""").find(body)?.groupValues?.get(1) ?: return@mapIndexedNotNull null
            val title = Regex("""Location:\s*(.+?)\s*(?:\n|Start Coordinates:|Time Window:|Duration:|$)""").find(body)?.groupValues?.get(1)?.trim()
            ActivityRecord(
                sport = match.groupValues[2].trim(),
                date = match.groupValues[3],
                title = title?.takeIf { it.isNotBlank() }?.let(CorosTitles::repair) ?: match.groupValues[2].trim(),
                duration = Regex("""Duration:\s*([\d:]+)""").find(body)?.groupValues?.get(1),
                distance = Regex("""Distance:\s*([\d.,]+\s*k?m)""").find(body)?.groupValues?.get(1),
                pace = Regex("""Average Pace:\s*([\d:]+\s*/km)""").find(body)?.groupValues?.get(1),
                speed = Regex("""Average Speed:\s*([\d.,]+\s*km/h)""").find(body)?.groupValues?.get(1),
                avgHr = Regex("""Avg HR:\s*(\d+)""").find(body)?.groupValues?.get(1)?.toInt(),
                labelId = labelId,
                sportType = Regex("""SportType:\s*(\d+)""").find(body)?.groupValues?.get(1).orEmpty(),
                block = (match.value.trim() + "\n" + body.lines().filterNot { NOISE.matches(it) }.joinToString("\n")).trim(),
                startEpochSec = Regex("""startTimestamp=(\d+)""").find(body)?.groupValues?.get(1)?.toLongOrNull(),
            )
        }
    }
}

/** Séance « clé » : mérite une analyse IA (fractionné, seuil, vitesse, allure cible, sortie longue, course…). */
object KeySession {
    private val PATTERNS = listOf(
        Regex("""\d+\s*[x×]\s*\d+"""),
        Regex("""@\s*\d"""),
        Regex("""\b(seuil|fractionn|vma|tempo|threshold|interval|côtes|cotes|vitesse|sprints?|spécifique|allure)""", RegexOption.IGNORE_CASE),
        Regex("""\b(SL|sortie longue|long run)\b""", RegexOption.IGNORE_CASE),
        // « veille de course » ou « après course » : séance facile, pas une course.
        Regex("""(?<!veille de )(?<!après )(?<!apres )\b(course|race|cursa|marathon|semi|trail \d|10 ?km|5 ?km)\b""", RegexOption.IGNORE_CASE),
    )

    /**
     * Nom donné par COROS à une séance libre : le lieu suivi du sport (« Barcelone Course »), seul ou après une étiquette
     * (« Footing · Barcelone Course »). Son « Course » n'est pas une compétition : retiré avant de chercher les mots clés.
     */
    private val DEFAULT_NAME = Regex("""(^|\s·\s)\p{Lu}[\p{L}'’ -]*\s+Course( à pied)?$""")

    /** Course d'accompagnement ou pour le plaisir : effort facile, pas une séance clé (sauf durée). */
    private val CASUAL = Regex("""\b(accompagn|plaisir|caminada|balade|pacer|meneur)""", RegexOption.IGNORE_CASE)

    /** Nom sans la partie « Ville Course » donnée par COROS. */
    fun withoutDefaultName(title: String): String = CorosTitles.repair(title).replace(DEFAULT_NAME, "")

    fun matches(record: ActivityRecord): Boolean = matches(record.title, record.durationSeconds, record.isRunOrBike)

    /** Séance clé : course ou vélo d'au moins 90 min, ou titre de séance spécifique (fractionné, seuil, SL, course…). */
    fun matches(rawTitle: String, durationSeconds: Int?, runOrBike: Boolean): Boolean {
        if (!runOrBike) return false
        // Titres déjà en base avant la réparation : recollés ici aussi.
        val title = CorosTitles.repair(rawTitle).replace(DEFAULT_NAME, "")
        if ((durationSeconds ?: 0) >= 90 * 60) return true
        if (CASUAL.containsMatchIn(title)) return false
        return PATTERNS.any { it.containsMatchIn(title) }
    }
}
