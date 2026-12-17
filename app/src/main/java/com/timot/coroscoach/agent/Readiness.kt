package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import java.time.LocalDate
import java.util.Locale

/** Signaux objectifs du jour, extraits des réponses texte de COROS (sans LLM). */
data class Readiness(
    val recoveryPct: Int? = null,
    val hrvAvg: Int? = null,
    val hrvLow: Int? = null,
    val hrvHigh: Int? = null,
    val sleepMinutes: Int? = null,
    val sleepScore: Int? = null,
    val restingHr: Int? = null,
    val restingHrAvg: Double? = null,
    val todayWorkouts: List<String> = emptyList(),
    /** FC moyenne pendant le sommeil (santé du jour COROS) et moyenne des nuits précédentes de la semaine. */
    val sleepHr: Int? = null,
    val sleepHrAvg: Double? = null,
) {
    /** Ni sommeil ni VFC pour la nuit : montre pas encore synchronisée, pas encore réveillé ou nuit sans montre. */
    val nightMissing: Boolean get() = sleepMinutes == null && hrvAvg == null

    /** Résumé d'une ligne pour la notification. */
    fun summary(): String = listOfNotNull(
        recoveryPct?.let { "Récup $it %" },
        hrvAvg?.let { v -> "VFC $v ms" + if (hrvLow != null && hrvHigh != null) " ($hrvLow-$hrvHigh)" else "" },
        sleepMinutes?.let { m -> "Sommeil ${Durations.hm(m)}" + (sleepScore?.let { " ($it)" } ?: "") },
        restingHr?.let { "FC repos $it" },
        NIGHT_MISSING.takeIf { nightMissing },
    ).joinToString(" · ")

    companion object {
        const val NIGHT_MISSING = "Nuit absente de COROS (montre pas synchronisée ?)"
    }

    /** Signaux anormaux selon les seuils ; liste vide = feu vert objectif. */
    fun alerts(t: ReadinessThresholds = ReadinessThresholds()): List<String> = buildList {
        recoveryPct?.let { if (it < t.minRecoveryPct) add("Récupération faible ($it %)") }
        if (hrvAvg != null && hrvLow != null && hrvAvg < hrvLow) add("VFC sous la normale ($hrvAvg ms < $hrvLow)")
        sleepMinutes?.let { if (it < t.minSleepMinutes) add("Sommeil court (${Durations.hm(it)})") }
        sleepScore?.let { if (it < t.minSleepScore) add("Score de sommeil bas ($it)") }
        if (restingHr != null && restingHrAvg != null && restingHr > restingHrAvg + t.maxRestingHrRise) {
            add("FC repos élevée ($restingHr bpm, +${"%.0f".format(Locale.FRENCH, restingHr - restingHrAvg)} vs moyenne)")
        }
        // FC nocturne en hausse : marqueur précoce de maladie (+6 % en moyenne, Altini 2021) ou de récupération incomplète.
        if (sleepHr != null && sleepHrAvg != null && sleepHr >= sleepHrAvg + t.maxSleepHrRise) {
            add("FC pendant le sommeil élevée ($sleepHr bpm, +${"%.0f".format(Locale.FRENCH, sleepHr - sleepHrAvg)} vs nuits précédentes) : début de maladie ? Signale-le dans le journal si besoin")
        }
    }
}

data class ReadinessThresholds(
    val minRecoveryPct: Int = 60,
    val minSleepMinutes: Int = 6 * 60 + 30,
    val minSleepScore: Int = 60,
    val maxRestingHrRise: Int = 5,
    val maxSleepHrRise: Int = 4,
)

/** Signaux du jour à partir des textes COROS (via [MetricsParser]) + séances prévues aujourd'hui. */
object ReadinessParser {
    /** Sections de la nuit et de la récup : toutes indisponibles = COROS en panne, pas une nuit absente. */
    private val NIGHT_SECTIONS = listOf(SnapshotSection.SLEEP, SnapshotSection.HRV, SnapshotSection.RECOVERY)

    /** Jours de référence (hors aujourd'hui) en dessous desquels une moyenne de FC ne sert pas de base de comparaison. */
    private const val MIN_BASELINE_DAYS = 3

    /** Cause de la panne si COROS n'a fourni aucune des sections de la nuit (toutes en erreur), sinon null. */
    fun corosFailure(sections: Map<SnapshotSection, String>): String? {
        val night = NIGHT_SECTIONS.mapNotNull { sections[it] }
        if (night.isEmpty() || !night.all(ContextSnapshot::isUnavailable)) return null
        return night.firstNotNullOfOrNull(ContextSnapshot::causeOf) ?: "COROS ne répond pas"
    }

    /** Récupération en % de la réponse de queryEvoLab, section « recovery » (« Recovery: 62% »), null si absente. */
    fun recovery(text: String): Int? = Regex("""Recovery:\s*(\d+)\s*%""").find(text)?.groupValues?.get(1)?.toInt()

    fun parse(sections: Map<SnapshotSection, String>, today: LocalDate = LocalDate.now()): Readiness {
        val date = today.toString()
        val metrics = MetricsParser.parse(sections)
        val todayMetrics = metrics[date]
        val otherRestingHr = metrics.filterKeys { it != date }.values.mapNotNull { it.restingHr }
        val otherSleepHr = metrics.filterKeys { it != date }.values.mapNotNull { it.sleepHrAvg }
        val recovery = sections[SnapshotSection.RECOVERY]?.let(::recovery)
        val workouts = sections[SnapshotSection.SCHEDULE]?.let { text ->
            ScheduleParser.parse(text).filter { it.isoDate == date }.map { it.title }
        }.orEmpty()

        return Readiness(
            recoveryPct = recovery,
            hrvAvg = todayMetrics?.hrv,
            hrvLow = todayMetrics?.hrvLow,
            hrvHigh = todayMetrics?.hrvHigh,
            sleepMinutes = todayMetrics?.sleepMinutes,
            sleepScore = todayMetrics?.sleepScore,
            restingHr = todayMetrics?.restingHr,
            // Moyenne de référence : au moins 3 autres jours, une seule mesure ne fait pas une base de comparaison.
            restingHrAvg = otherRestingHr.takeIf { it.size >= MIN_BASELINE_DAYS }?.average(),
            todayWorkouts = workouts,
            sleepHr = todayMetrics?.sleepHrAvg,
            sleepHrAvg = otherSleepHr.takeIf { it.size >= MIN_BASELINE_DAYS }?.average(),
        )
    }
}

/** Décision du check-in : feu vert local (sans LLM) ou analyse du coach. */
object CheckInDecision {
    sealed interface Outcome {
        /** [caution] = ressenti « moyen » : séance maintenue, à l'écoute. */
        data class GreenLight(val caution: Boolean) : Outcome
        data class AskCoach(val reasons: List<String>) : Outcome
    }

    fun decide(alerts: List<String>, wellness: WellnessEntity?): Outcome {
        val subjective = subjectiveConcerns(wellness)
        val reasons = alerts + subjective
        if (reasons.isNotEmpty()) return Outcome.AskCoach(reasons)
        val caution = wellness?.feeling == Feeling.OK || listOfNotNull(wellness?.fatigue, wellness?.soreness, wellness?.stress).any { it == 3 }
        return Outcome.GreenLight(caution)
    }

    private fun subjectiveConcerns(w: WellnessEntity?): List<String> {
        if (w == null) return emptyList()
        return buildList {
            if (w.feeling == Feeling.BAD) add("Ressenti : fatigué ou douleur")
            w.fatigue?.let { if (it >= 4) add("Fatigue $it/5") }
            w.soreness?.let { if (it >= 4) add("Courbatures $it/5") }
            w.stress?.let { if (it >= 4) add("Stress $it/5") }
            if (w.pain) add("Douleur" + w.painNote.takeIf { it.isNotBlank() }?.let { " : $it" }.orEmpty())
        }
    }

    /** Texte du journal pour le LLM. */
    fun describe(w: WellnessEntity): String = listOfNotNull(
        when (w.feeling) {
            Feeling.GOOD -> "ressenti global : en forme"
            Feeling.OK -> "ressenti global : moyen"
            Feeling.BAD -> "ressenti global : fatigué / douleur"
            else -> null
        },
        w.fatigue?.let { "fatigue $it/5" },
        w.soreness?.let { "courbatures $it/5" },
        w.stress?.let { "stress $it/5" },
        if (w.pain) "douleur" + w.painNote.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty() else null,
        w.note.takeIf { it.isNotBlank() }?.let { "note : $it" },
    ).joinToString(", ")
}
