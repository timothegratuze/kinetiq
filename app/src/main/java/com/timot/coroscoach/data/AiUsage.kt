package com.timot.coroscoach.data

import com.timot.coroscoach.data.db.AiUsageEntity
import com.timot.coroscoach.llm.ModelPrices
import java.time.LocalDate
import java.util.Locale

/**
 * Consommation d'IA relevée par l'app : jetons annoncés par le fournisseur à chaque réponse, additionnés par jour et par
 * modèle. Le plafond ne compte et ne coupe que les analyses automatiques, jamais ce que l'athlète demande ni un tour
 * déjà commencé.
 */
object AiUsage {
    /** Plafonds proposés (jetons par jour des analyses automatiques) ; 0 = aucun. */
    val CAPS = listOf(500_000L, 1_000_000L, 2_000_000L, 5_000_000L, 0L)

    /**
     * Plafond par défaut (choix de l'app) : un filet contre une journée anormale, au-dessus d'un dimanche chargé (bilan,
     * semaine générée par le modèle approfondi). Estimation, pas une mesure.
     */
    const val DEFAULT_CAP = 2_000_000L

    data class Total(
        val calls: Int,
        val tokens: Long,
        /** Coût estimé en $ des modèles au prix connu, jetons en cache comptés plein tarif (donc plutôt majoré). */
        val cost: Double,
        /** Modèles sans prix référencé (alias compris), absents de [cost]. */
        val unpriced: List<String>,
        /** Modèles dont le fournisseur ne donne pas les jetons : ni coût ni plafond possibles. */
        val unmeasured: List<String>,
    )

    /** Jetons automatiques du jour face au plafond. */
    fun reached(tokensToday: Long, cap: Long): Boolean = cap > 0 && tokensToday >= cap

    /** [aliases] : modèle réel derrière un alias ([ModelAliases]), dont le prix est connu. */
    fun total(rows: List<AiUsageEntity>, aliases: Map<String, String> = emptyMap()): Total {
        var cost = 0.0
        val unpriced = sortedSetOf<String>()
        val unmeasured = rows.groupBy { it.model }.filterValues { m -> m.sumOf { it.tokens } == 0L }.keys.sorted()
        rows.filter { it.model !in unmeasured }.forEach { r ->
            val price = ModelPrices.of(r.model) ?: aliases[r.model]?.let(ModelPrices::of)
            if (price == null) {
                unpriced += r.model
            } else {
                val (input, output) = price.at(LocalDate.parse(r.day))
                cost += (r.promptTokens * input + r.outputTokens * output) / 1_000_000
            }
        }
        return Total(rows.sumOf { it.calls }, rows.sumOf { it.tokens }, cost, unpriced.toList(), unmeasured)
    }

    /** « 12 appels · 340 k jetons · environ 0,42 $ » ; un coût partiel le dit. */
    fun describe(t: Total): String = when {
        t.calls == 0 -> "aucun appel"
        else -> listOfNotNull(
            if (t.calls == 1) "1 appel" else "${t.calls} appels",
            if (t.tokens == 0L) "jetons non communiqués" else "${tokens(t.tokens)} jetons",
            ("environ ${String.format(Locale.FRANCE, "%.2f", t.cost)} $" + if (t.unpriced.isEmpty() && t.unmeasured.isEmpty()) "" else ", hors modèles sans prix ou sans décompte")
                .takeIf { t.cost > 0 },
        ).joinToString(" · ")
    }

    fun tokens(n: Long): String = when {
        n >= 1_000_000 -> String.format(Locale.FRANCE, "%.1f", n / 1_000_000.0).removeSuffix(",0") + " M"
        n >= 1_000 -> "${n / 1_000} k"
        else -> "$n"
    }

    fun capLabel(cap: Long): String = if (cap <= 0) "Sans plafond" else tokens(cap)
}
