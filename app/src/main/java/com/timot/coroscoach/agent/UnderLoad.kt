package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteStatusEntity
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Volume de course resté sous la cible de la charpente : les 3 dernières semaines complètes à moins de 85 % de la
 * cible (telle qu'ajustée). Sans effet quand un statut déclaré (malade, voyage, reprise) recouvre l'une d'elles, ou
 * qu'une d'elles est notée « chargée » ou « vacances » : la baisse est alors voulue. Calcul de l'app, sans IA. La cible ne baisse pas d'elle-même : c'est à l'athlète et à Argon
 * d'en décider, en connaissance de cause.
 */
object UnderLoad {
    /** Part de la cible en dessous de laquelle une semaine compte comme sous-chargée. */
    const val SHARE = 0.85
    const val WEEKS = 3

    data class Signal(val doneKm: Double, val targetKm: Double) {
        val share: Double get() = doneKm / targetKm

        /** Constat chiffré, une phrase. */
        fun line(): String =
            "Volume sous la cible depuis $WEEKS semaines : ${doneKm.fr(0)} km faits pour ${targetKm.fr(0)} km visés (${(share * 100).roundToInt()} %)."

        /** Pour l'athlète (notification du dimanche). */
        fun notice(): String = "${line()} La cible ne baisse pas d'elle-même : dis au coach ce qui t'a freiné, ou garde-la."

        /** Pour Argon (brief de la semaine). */
        fun brief(): String =
            "${line()} Ne la baisse pas d'office : demande à l'athlète ce qui l'a freiné, ou ramène la semaine à +10 % au plus de la moyenne des $WEEKS dernières semaines faites."
    }

    /**
     * [past] : les semaines d'avant, de la plus ancienne à la plus récente (cible de la charpente face au fait). Seules
     * les semaines finies à [today] font le constat : le dimanche du brief, la semaine en cours n'y entre pas, mais
     * l'annule si elle atteint déjà 85 % de sa cible.
     */
    fun detect(past: List<WeekBrief.Past>, statuses: List<AthleteStatusEntity>, today: LocalDate): Signal? {
        val (complete, current) = past.partition { !it.start.plusDays(7).isAfter(today) }
        if (current.any { w -> w.targetKm?.let { w.doneKm >= it * SHARE } == true }) return null
        if (complete.size < WEEKS) return null
        val last = complete.takeLast(WEEKS)
        val under = last.all { w ->
            val target = w.targetKm
            target != null && target > 0 && !w.reduced && w.doneKm < target * SHARE && !underStatus(w.start, statuses, today)
        }
        return if (under) Signal(last.sumOf { it.doneKm }, last.sumOf { it.targetKm!! }) else null
    }

    /** Un statut recouvre-t-il la semaine du lundi [weekStart] ? Une reprise s'arrête d'elle-même après [AthleteStatus.RETURN_DAYS] jours. */
    fun underStatus(weekStart: LocalDate, statuses: List<AthleteStatusEntity>, today: LocalDate): Boolean {
        val weekEnd = weekStart.plusDays(6)
        return statuses.any { s ->
            val start = LocalDate.parse(s.startDate)
            val end = s.endDate?.let(LocalDate::parse)
                // Dernier jour compris : le 1er jour est J1, comme dans AthleteStatus.active.
                ?: if (AthleteStatus.Kind.of(s.kind) == AthleteStatus.Kind.RETURN) start.plusDays(AthleteStatus.RETURN_DAYS - 1) else today
            !start.isAfter(weekEnd) && !end.isBefore(weekStart)
        }
    }
}
