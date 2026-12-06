package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * FC max observée au-dessus de celle du profil (texte libre des zones, « FC max 190 ») : proposer de la mettre à jour,
 * puisque les zones de FC en dépendent (sans IA). Maximum des tours COROS (`maxHr`) des [WINDOW_DAYS] derniers jours,
 * en ne gardant qu'un tour dont la FC moyenne atteint au moins [MIN_AVG_SHARE] de son maximum, et une valeur confirmée
 * à [CONFIRM_BPM] bpm près par une autre séance : un pic du capteur (décrochage optique, accrochage sur la cadence) ne
 * se reproduit pas d'une séance à l'autre. Valeurs hors [PLAUSIBLE] ignorées.
 */
object HrMax {
    const val WINDOW_DAYS = 120L
    const val MIN_AVG_SHARE = 0.85
    const val CONFIRM_BPM = 3
    val PLAUSIBLE = 120..230

    private val PROFILE = Regex("""\b(?:FC\s*max(?:imale)?|HR\s*max|fr[ée]quence cardiaque max(?:imale)?)\D{0,15}?(\d{3})\b""", RegexOption.IGNORE_CASE)
    private val FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    data class Observed(val bpm: Int, val date: LocalDate)

    data class Proposal(val observed: Observed, val configured: Int?) {
        val text: String
            get() = "FC max de ${observed.bpm} bpm relevée le ${observed.date.format(FULL)}, " +
                (configured?.let { "au-dessus de celle du profil ($it bpm)." } ?: "absente du profil.")
    }

    /** FC max écrite dans le profil, null si absente. */
    fun configured(zones: String): Int? = PROFILE.find(zones)?.groupValues?.get(1)?.toIntOrNull()

    /** Plus haute FC des tours retenus confirmée par une autre séance ; à égalité, la plus récente. */
    fun observed(details: List<ActivityDetailEntity>, today: LocalDate): Observed? {
        val since = today.minusDays(WINDOW_DAYS)
        // Une valeur par séance : son tour retenu le plus haut.
        val sessions = details.mapNotNull { d ->
            val date = runCatching { LocalDate.parse(d.date) }.getOrNull()?.takeIf { !it.isBefore(since) && !it.isAfter(today) } ?: return@mapNotNull null
            val laps = d.laps?.let { LapAnalysis.groups(it).values.flatten() }.orEmpty()
            laps.mapNotNull { lap ->
                val max = lap.maxHr?.takeIf { it in PLAUSIBLE } ?: return@mapNotNull null
                max.takeIf { lap.hr != null && lap.hr >= max * MIN_AVG_SHARE }
            }.maxOrNull()?.let { d.labelId to Observed(it, date) }
        }
        return sessions.sortedWith(compareByDescending<Pair<String, Observed>> { it.second.bpm }.thenByDescending { it.second.date })
            .firstOrNull { (id, o) -> sessions.any { (other, s) -> other != id && s.bpm >= o.bpm - CONFIRM_BPM } }?.second
    }

    /** Proposition si la FC observée dépasse celle du profil (ou s'il n'en a pas) et n'a pas été écartée ([dismissed]). */
    fun detect(details: List<ActivityDetailEntity>, zones: String, dismissed: Int, today: LocalDate): Proposal? {
        val seen = observed(details, today) ?: return null
        val current = configured(zones)
        if (seen.bpm <= (current ?: 0) || seen.bpm <= dismissed) return null
        return Proposal(seen, current)
    }

    /** Remplace la valeur écrite dans le profil, ou ajoute une ligne ; le reste du texte est gardé. */
    fun apply(zones: String, p: Proposal): String {
        val match = PROFILE.find(zones)
        if (match != null) {
            val number = match.groups[1]!!.range
            return zones.replaceRange(number, p.observed.bpm.toString())
        }
        val line = "FC max : ${p.observed.bpm} bpm (relevée le ${p.observed.date.format(FULL)})"
        return if (zones.isBlank()) line else zones.trimEnd() + "\n" + line
    }
}
