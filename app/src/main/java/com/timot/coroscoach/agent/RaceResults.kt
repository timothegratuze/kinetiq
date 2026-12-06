package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import kotlin.math.abs
import java.util.Locale

/** Résultat d'une course : lecture de l'objectif, écart, records par distance (calculs purs, testables). */
object RaceResults {

    /**
     * Objectif exprimé en temps → secondes : « 3h15 », « 1:32:48 », « 39:30 », « sub 40 ».
     * « mm:ss » ou « h:mm » sont départagés par la distance (≥ 21 km → heures).
     */
    fun goalSeconds(goal: String, distanceKm: Double?): Int? {
        val text = goal.lowercase()
        val long = (distanceKm ?: 0.0) >= 21.0
        Regex("""(\d{1,2}):(\d{2}):(\d{2})""").find(text)?.let { m ->
            val (h, mi, s) = m.destructured
            return h.toInt() * 3600 + mi.toInt() * 60 + s.toInt()
        }
        Regex("""(\d{1,2})\s*h\s*(\d{1,2})?""").find(text)?.let { m ->
            return m.groupValues[1].toInt() * 3600 + (m.groupValues[2].toIntOrNull() ?: 0) * 60
        }
        Regex("""(\d{1,3}):(\d{2})""").find(text)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            return if (long) a * 3600 + b * 60 else a * 60 + b
        }
        Regex("""(?:sub|moins de|under)\s*(\d{1,3})""").find(text)?.let { m ->
            val n = m.groupValues[1].toInt()
            return if (long) n * 3600 else n * 60
        }
        return null
    }

    /** « 39:47 » ou « 1:32:48 ». */
    fun format(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.FRENCH, h, m, s) else "%d:%02d".format(Locale.FRENCH, m, s)
    }

    /** Écart au temps visé : « +0:17 » (plus lent) ou « −1:05 » (plus rapide). */
    fun delta(result: Int, goal: Int): String {
        val d = result - goal
        return (if (d > 0) "+" else if (d < 0) "−" else "±") + format(abs(d))
    }

    /** Distances de référence pour les records (± 4 %). */
    enum class Standard(val label: String, val km: Double) {
        FIVE("5 km", 5.0),
        TEN("10 km", 10.0),
        HALF("Semi", 21.0975),
        MARATHON("Marathon", 42.195),
        ;

        companion object {
            fun of(km: Double?): Standard? = km?.let { d -> entries.firstOrNull { abs(d - it.km) / it.km <= 0.04 } }
        }
    }

    /** Meilleur temps (officiel, sinon montre) par distance de référence, parmi les courses sur route avec un résultat. */
    fun records(races: List<RaceEntity>): Map<Standard, RaceEntity> =
        races.filter { RaceHistory.time(it) != null && !it.dismissed && GoalSuggestion.isRoadRun(it) }
            .mapNotNull { race -> Standard.of(race.distanceKm ?: race.resultDistanceKm)?.let { it to race } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.minBy { RaceHistory.time(it)!! } }
            .toSortedMap()

    /** Résultat lisible : « 39:47 officiel (objectif 39:30, +0:17) · 3:58 /km · FC 172 ». */
    fun summary(race: RaceEntity): String? {
        val seconds = RaceHistory.time(race) ?: return null
        val goal = goalSeconds(race.goal, race.distanceKm ?: race.resultDistanceKm)
        return listOfNotNull(
            (RaceHistory.timeLabel(race) ?: format(seconds)) + (goal?.let { " (objectif ${format(it)}, ${delta(seconds, it)})" } ?: ""),
            RaceHistory.pace(race),
            RaceHistory.splits(race),
            race.resultAvgHr?.let { "FC $it" },
        ).joinToString(" · ")
    }

    /** Ressenti déclaré dans le questionnaire. */
    fun feelings(race: RaceEntity): String = listOfNotNull(
        race.goalMet?.let { "objectif atteint : $it" },
        race.startFeeling?.let { "départ : $it" },
        race.pacingFeeling?.let { "gestion : $it" },
        race.fuelingFeeling?.let { "nutrition/hydratation : $it" },
        race.conditions?.takeIf { it.isNotBlank() }?.let { "conditions : $it" },
    ).joinToString(" ; ")

    /** Distance en km depuis « 9.87 km » / « 672 m ». */
    fun distanceKm(text: String?): Double? {
        if (text == null) return null
        val value = text.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.').toDoubleOrNull() ?: return null
        return if (text.trim().endsWith("km")) value else value / 1000
    }
}
