package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RaceEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * Même course enregistrée deux fois (calculs purs, testables) : saisie puis importée d'un historique Strava, ou saisie
 * puis repérée dans le calendrier COROS sous un autre nom. Un doublon compte deux fois dans l'exposant de Riegel et les
 * écarts à COROS, donc décale toutes les allures de référence.
 * - Le même jour : même famille de sport, et distances proches (ou une distance inconnue).
 * - À un jour près (fuseau horaire, date mal saisie) : en plus, les deux distances et les deux temps connus et proches.
 */
object RaceDuplicates {
    /** Écart de distance toléré : la montre mesure jusqu'à 3 à 5 % de plus que la distance officielle. */
    const val DISTANCE_GAP = 0.08

    /** Écart de temps toléré à un jour près (officiel face à la montre) : serré, deux vraies courses peuvent se suivre. */
    const val TIME_GAP = 0.01

    private enum class Family { TRIATHLON, BIKE, FOOT }

    private fun family(r: RaceEntity) = when {
        RaceHistory.isMultisport(r) -> Family.TRIATHLON
        RaceHistory.isBike(r) -> Family.BIKE
        else -> Family.FOOT
    }

    private fun close(a: Double, b: Double, gap: Double) = abs(a - b) <= gap * maxOf(a, b)

    fun same(a: RaceEntity, b: RaceEntity): Boolean {
        if (family(a) != family(b)) return false
        val days = runCatching { abs(ChronoUnit.DAYS.between(LocalDate.parse(a.date), LocalDate.parse(b.date))) }.getOrNull() ?: return false
        if (days > 1) return false
        val kmA = RaceHistory.km(a)
        val kmB = RaceHistory.km(b)
        if (days == 0L) return kmA == null || kmB == null || close(kmA, kmB, DISTANCE_GAP)
        val timeA = RaceHistory.time(a) ?: return false
        val timeB = RaceHistory.time(b) ?: return false
        return kmA != null && kmB != null && close(kmA, kmB, DISTANCE_GAP) && close(timeA.toDouble(), timeB.toDouble(), TIME_GAP)
    }

    /** Course gardée (la première enregistrée, complétée si elle n'avait pas de temps) et son doublon. */
    data class Duplicate(val kept: RaceEntity, val extra: RaceEntity)

    /** Doublons parmi les courses non ignorées, de la première enregistrée à la dernière. */
    fun find(races: List<RaceEntity>): List<Duplicate> {
        val kept = mutableListOf<RaceEntity>()
        val found = mutableListOf<Duplicate>()
        races.filter { !it.dismissed }.sortedBy { it.id }.forEach { race ->
            val i = kept.indexOfFirst { same(it, race) }
            if (i < 0) {
                kept += race
            } else {
                kept[i] = completed(kept[i], race)
                found += Duplicate(kept[i], race)
            }
        }
        return found
    }

    /**
     * Course gardée complétée par son doublon, sans rien remplacer : temps de la montre si elle n'a aucun temps, et tout
     * ce que l'athlète ou le coach n'ont écrit que sur le doublon (temps officiel, objectif, ressenti, leçons, débrief).
     */
    fun completed(kept: RaceEntity, extra: RaceEntity): RaceEntity {
        val timed = if (RaceHistory.time(kept) != null || RaceHistory.time(extra) == null) kept else kept.copy(
            resultSeconds = extra.resultSeconds,
            resultDistanceKm = kept.resultDistanceKm ?: extra.resultDistanceKm,
            resultPace = kept.resultPace ?: extra.resultPace,
            resultAvgHr = kept.resultAvgHr ?: extra.resultAvgHr,
            resultHeatPct = kept.resultHeatPct ?: extra.resultHeatPct,
            elevationGainM = kept.elevationGainM ?: extra.elevationGainM,
        )
        return timed.copy(
            distanceKm = kept.distanceKm ?: extra.distanceKm,
            officialSeconds = kept.officialSeconds ?: extra.officialSeconds,
            goal = kept.goal.ifBlank { extra.goal },
            notes = kept.notes.ifBlank { extra.notes.takeUnless { it.startsWith(IMPORT_NOTE) }.orEmpty() },
            goalMet = kept.goalMet ?: extra.goalMet,
            startFeeling = kept.startFeeling ?: extra.startFeeling,
            pacingFeeling = kept.pacingFeeling ?: extra.pacingFeeling,
            fuelingFeeling = kept.fuelingFeeling ?: extra.fuelingFeeling,
            conditions = kept.conditions ?: extra.conditions,
            lessons = kept.lessons ?: extra.lessons,
            triFormat = kept.triFormat ?: extra.triFormat,
            swimSeconds = kept.swimSeconds ?: extra.swimSeconds,
            t1Seconds = kept.t1Seconds ?: extra.t1Seconds,
            bikeSeconds = kept.bikeSeconds ?: extra.bikeSeconds,
            t2Seconds = kept.t2Seconds ?: extra.t2Seconds,
            runSeconds = kept.runSeconds ?: extra.runSeconds,
            debriefLabelId = kept.debriefLabelId ?: extra.debriefLabelId,
            briefSent = kept.briefSent || extra.briefSent,
            briefConversationId = kept.briefConversationId ?: extra.briefConversationId,
            blockReviewConversationId = kept.blockReviewConversationId ?: extra.blockReviewConversationId,
        )
    }

    /** Note posée par l'import Strava (colab/) : elle décrit la copie, pas la course. */
    private const val IMPORT_NOTE = "Importé depuis Strava"
}
