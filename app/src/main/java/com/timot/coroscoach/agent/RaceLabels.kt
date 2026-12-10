package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Libellés de course pour l'écran (calculs purs, testables) : nom court, date lisible, objectif et priorité écrits
 * dans le nom COROS. Le nom complet reste en base et sert aux règles (course d'accompagnement, trail…).
 */
object RaceLabels {
    /** Partie d'un nom après un tiret qui décrit la course au lieu de la nommer (« course A : 43:00 », « accompagnement »). */
    private val META = Regex("""\b(course\s+[ABC]|objectif|priorit|pacing|allure|accompagn|plaisir|meneur|pacer)|\d{1,2}:\d{2}""", RegexOption.IGNORE_CASE)
    private val SEPARATOR = Regex("""\s+[—–-]\s+""")
    private val SMALL = setOf("de", "du", "des", "la", "le", "les", "i", "et", "à", "en", "sur", "del", "dels", "el", "d'", "l'")

    /**
     * Nom court : sans les précisions après un tiret (« — course A : 43:00-43:30 », « — accompagnement lent »), et
     * sans majuscules partout (« CURSA SAINT ANDRÉ 10 km » → « Cursa Saint André 10 km »).
     */
    fun shortName(name: String): String {
        val parts = name.split(SEPARATOR)
        val kept = (listOf(parts.first()) + parts.drop(1).filterNot { META.containsMatchIn(it) })
            .joinToString(" — ").trim().removeSuffix(":").trim()
            .ifEmpty { name.trim() }
        return if (shouting(kept)) titleCase(kept) else kept
    }

    private fun shouting(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        return letters.length >= 6 && letters.count { it.isUpperCase() } >= letters.length * 0.8
    }

    private fun titleCase(text: String): String = text.split(" ").mapIndexed { i, word ->
        val lower = word.lowercase(Locale.FRENCH)
        when {
            i > 0 && lower in SMALL -> lower
            lower == "km" || lower.any(Char::isDigit) -> lower
            else -> lower.replaceFirstChar { it.titlecase(Locale.FRENCH) }
        }
    }.joinToString(" ")

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.FRENCH)

    /** « sam. 24 oct. · demain », « dim. 15 nov. · J-23 », « ven. 18 oct. 2024 » ; la date brute si illisible. */
    fun whenText(iso: String, today: LocalDate): String {
        val day = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        val label = day.format(if (day.year == today.year) DAY else DAY_YEAR)
        val relative = when (val days = ChronoUnit.DAYS.between(today, day)) {
            0L -> "aujourd'hui"
            1L -> "demain"
            -1L -> "hier"
            in 2L..Long.MAX_VALUE -> "J-$days"
            in -30L..-2L -> "il y a ${-days} j"
            else -> null
        }
        return listOfNotNull(label, relative).joinToString(" · ")
    }

    /** Course objectif : la prochaine course A à venir ; null s'il n'y en a pas. */
    fun nextTarget(races: List<RaceEntity>, today: LocalDate): RaceEntity? =
        races.filter { !it.dismissed && it.priority == RacePriority.A && it.date >= today.toString() }.minByOrNull { it.date }

    /** Course objectif : [race] quand elle vient de la prochaine course A, null quand elle vient du profil. */
    data class Target(val name: String, val date: String, val goal: String, val race: RaceEntity?)

    /**
     * Course objectif, la même pour l'écran Moi et pour le coach : la prochaine course A, sinon celle du profil si elle
     * n'est pas passée (une course du profil sans date est gardée) ; null s'il n'y en a pas.
     */
    fun target(profile: AthleteProfileEntity?, races: List<RaceEntity>, today: LocalDate): Target? {
        nextTarget(races, today)?.let { return Target(shortName(it.name), it.date, it.goal, it) }
        val p = profile?.takeIf { it.targetRace.isNotBlank() } ?: return null
        if (p.targetDate.isNotBlank() && p.targetDate < today.toString()) return null
        return Target(p.targetRace, p.targetDate, "", null)
    }

    /** Profil tel que le coach le lit : course et date objectif de [target], vides s'il n'y en a pas. */
    fun effectiveProfile(profile: AthleteProfileEntity?, races: List<RaceEntity>, today: LocalDate): AthleteProfileEntity? {
        if (profile == null) return null
        val target = target(profile, races, today)
        val goal = target?.goal?.takeIf { it.isNotBlank() }?.let { " (objectif $it)" }.orEmpty()
        return profile.copy(targetRace = target?.let { it.name + goal }.orEmpty(), targetDate = target?.date.orEmpty())
    }

    /** Allures (« @ 4:20-4:25 », « ~4:20/km ») : ce ne sont pas des temps visés. */
    private val PACE = Regex("""@\s*\d{1,2}[:']\d{2}(?:\s*[-–à]\s*\d{1,2}[:']\d{2})?|~?\d{1,2}[:']\d{2}(?:\s*[-–]\s*\d{1,2}[:']\d{2})?\s*/\s*km""", RegexOption.IGNORE_CASE)
    private const val TIME = """\d{1,2}(?::\d{2}){1,2}|\d{1,2}h\d{2}"""
    private val GOAL = Regex("""($TIME)(?:\s*[-–à]\s*($TIME))?""")

    /**
     * Temps visé écrit dans le nom (« 43:00-43:30 », « 1h35 ») pour une course de distance connue, s'il donne une
     * allure plausible (2:30 à 15:00 /km) ; null sinon.
     */
    fun goalFromName(name: String, km: Double?): String? {
        if (km == null || km <= 0) return null
        val match = GOAL.find(PACE.replace(name, " ")) ?: return null
        val seconds = RaceHistory.parseTime(match.groupValues[1], km) ?: return null
        return match.value.trim().takeIf { seconds / km in 150.0..900.0 }
    }
}
