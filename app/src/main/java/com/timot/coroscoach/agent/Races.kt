package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Course repérée dans le calendrier COROS (nom de la séance planifiée). */
data class DetectedRace(
    val name: String,
    val date: String,
    val distanceKm: Double?,
    val priority: String,
    val sport: String = RaceHistory.SPORT_RUN,
    val elevationGainM: Int? = null,
)

/**
 * Repère les courses parmi les séances planifiées, d'après leur nom
 * (ex. « CROS DE VAISE 10 km — course B : pacing imposé », « Cursa i Caminada … »).
 */
object RaceDetector {
    private val KEYWORDS = Regex(
        """\b(course|race|cursa|carrera|cros|cross|marathon|semi[- ]?marathon|half[- ]?marathon|triathlon|duathlon|10 ?k|5 ?k|ultra[- ]?trail|skyrace)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PRIORITY = Regex("""\b(?:course|objectif|priorit[ée])\s*([ABC])\b""", RegexOption.IGNORE_CASE)
    private val DISTANCE = Regex("""(\d+(?:[.,]\d+)?)\s*km\b""", RegexOption.IGNORE_CASE)

    /** Séances qui parlent de la course sans en être une (« veille de course », « allure course », « post-10k »…). */
    private val NOT_RACE = Regex(
        """\b(veille|lendemain|après|apres|avant|post|pré|pre|prépa|prepa|allure|rythme|reprise)[- ](de |du |d'|la |le )?(course|race|cursa|10 ?k|5 ?k|semi(?:[- ]?marathon)?|marathon)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Titre qui commence comme une séance d'entraînement : une course seulement si sa priorité est écrite (« + Course C »). */
    private val TRAINING = Regex(
        """^\s*(footing|récup\w*|recup\w*|sortie longue|SL|EF|VMA|fractionné|fractionne|\d+ ?[x×] ?\d+)(?!\w)""",
        RegexOption.IGNORE_CASE,
    )

    /** Mots qui ouvrent aussi un nom de course (« Côtes du Rhône semi-marathon ») : une séance si une durée, une répétition ou une allure suit. */
    private val MAYBE_TRAINING = Regex(
        """^\s*(endurance|seuil|tempo|VO2 ?max|échauffement|echauffement|côtes)(?!\w).*(\d+ ?[x×] ?\d+|\d+ ?(?:min\b|'|h\b|h\d)|@)""",
        RegexOption.IGNORE_CASE,
    )

    private fun isTraining(title: String) = TRAINING.containsMatchIn(title) || MAYBE_TRAINING.containsMatchIn(title)

    /** Priorité écrite dans le nom (« course A », « objectif B », « priorité C ») ; null sinon. */
    fun priority(title: String): String? = PRIORITY.find(title)?.groupValues?.get(1)?.uppercase()

    fun isRace(title: String): Boolean =
        (!isTraining(title) || priority(title) != null) && KEYWORDS.containsMatchIn(NOT_RACE.replace(title, " "))

    fun detect(rows: List<PlanRow>): List<DetectedRace> = rows.mapNotNull { row ->
        val date = row.isoDate ?: return@mapNotNull null
        if (!isRace(row.title)) return@mapNotNull null
        DetectedRace(
            name = row.title,
            date = date,
            distanceKm = distance(row.title),
            priority = priority(row.title) ?: RacePriority.B,
            sport = when {
                RaceHistory.isTriathlon(row.title) -> RaceHistory.SPORT_TRIATHLON
                // Avant le trail : « Backyard Ultra » contient un mot de trail.
                Backyard.isBackyard("", row.title) -> RaceHistory.SPORT_BACKYARD
                RaceHistory.isTrail("", row.title) -> RaceHistory.SPORT_TRAIL
                else -> RaceHistory.SPORT_RUN
            },
            elevationGainM = elevationGain(row.title),
        )
    }

    private val GAIN = Regex("""(\d[\d  .]{0,6})\s*m?\s*(?:D\+|de dénivelé|d\+)|D\+\s*:?\s*(\d[\d  .]{0,6})""", RegexOption.IGNORE_CASE)

    /** Dénivelé positif lu dans le nom (« 30 km 1500 D+ », « 1 500 m D+ », « D+ 1200 ») ; null sinon. */
    fun elevationGain(title: String): Int? {
        val m = GAIN.find(title) ?: return null
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).filter(Char::isDigit).toIntOrNull()?.takeIf { it in 1..20_000 }
    }

    fun distance(title: String): Double? {
        val lower = title.lowercase()
        return when {
            Regex("""\bsemi|half""").containsMatchIn(lower) -> 21.1
            "marathon" in lower -> 42.2
            else -> DISTANCE.find(title)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        }
    }

    fun daysUntil(race: RaceEntity, today: LocalDate = LocalDate.now()): Long? =
        runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(race.date)) }.getOrNull()

    /** Ligne de contexte pour le coach. */
    fun describe(race: RaceEntity, today: LocalDate = LocalDate.now()): String {
        val days = daysUntil(race, today)
        val whenText = when {
            days == null -> race.date
            days == 0L -> "${race.date} (aujourd'hui)"
            days > 0 -> "${race.date} (J-$days)"
            else -> "${race.date} (il y a ${-days} j)"
        }
        return listOfNotNull(
            "[course #${race.id}] ${race.name}",
            whenText,
            if (RaceHistory.kind(race) == RaceHistory.Kind.ROAD) race.distanceKm?.let { "${"%.1f".format(Locale.FRENCH, it)} km" } else RaceHistory.distanceLabel(race),
            "priorité ${race.priority}",
            race.goal.takeIf { it.isNotBlank() }?.let { "objectif : $it" },
            race.notes.takeIf { it.isNotBlank() }?.let { "notes : $it" },
            RaceResults.summary(race)?.let { "résultat : $it" },
            RaceResults.feelings(race).takeIf { it.isNotBlank() }?.let { "ressenti : $it" },
            race.lessons?.takeIf { it.isNotBlank() }?.let { "leçons : $it" },
        ).joinToString(" · ")
    }
}
