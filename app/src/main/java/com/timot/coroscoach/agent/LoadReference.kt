package com.timot.coroscoach.agent

import java.time.LocalDate

/**
 * Volume de référence : la meilleure moyenne de 4 semaines de course consécutives parmi les 26 dernières semaines
 * complètes. C'est ce que l'athlète a déjà tenu : après une baisse (blessure, voyage, creux), la charpente peut y
 * remonter au lieu de repartir du seul volume des 3 dernières semaines. Calcul de l'app, sans IA.
 */
object LoadReference {
    const val WEEKS = 26
    const val WINDOW = 4

    /** Sous ce volume moyen, pas de référence : rien de solide à retrouver. */
    const val MIN_KM = 15.0

    /** Le pic d'une charpente ne remonte jamais au-delà du double de son volume de départ. */
    const val REBUILD_LIMIT = 2.0

    data class Reference(val km: Double, val from: LocalDate, val until: LocalDate)

    /**
     * [weeklyKm] : km de course par lundi (une semaine absente vaut 0). La semaine en cours est écartée : seules des
     * semaines complètes comptent.
     */
    fun compute(weeklyKm: Map<LocalDate, Double>, today: LocalDate): Reference? {
        val lastFull = PlanRules.monday(today).minusWeeks(1)
        var start = lastFull.minusWeeks((WEEKS - 1).toLong())
        var best: Reference? = null
        while (!start.plusWeeks((WINDOW - 1).toLong()).isAfter(lastFull)) {
            val end = start.plusWeeks((WINDOW - 1).toLong())
            val km = (0 until WINDOW).sumOf { weeklyKm[start.plusWeeks(it.toLong())] ?: 0.0 } / WINDOW
            if (km >= MIN_KM && (best == null || km > best.km)) best = Reference(km, start, end)
            start = start.plusWeeks(1)
        }
        return best
    }

    /** Km de course par lundi, d'après des sorties (date ISO, km) déjà filtrées sur la course à pied. */
    fun weekly(runs: List<Pair<String, Double>>): Map<LocalDate, Double> =
        runs.groupBy({ PlanRules.monday(LocalDate.parse(it.first)) }, { it.second }).mapValues { (_, km) -> km.sum() }
}
