package com.timot.coroscoach.agent

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Estimation d'hydratation et d'apports pour une sortie d'endurance (calcul déterministe,
 * plutôt que laisser le LLM faire l'arithmétique). Repères généraux, à affiner par pesée.
 *
 * - Sudation de base à 20 °C : facile 0,5 L/h, modérée 0,75 L/h, soutenue 1,0 L/h, ×(poids/70).
 * - +0,03 L/h par °C au-dessus de 20 °C ; +10 % si humidité ≥ 70 %.
 * - On boit ~75 % des pertes, borné à 0,4-1,0 L/h (au-delà, le vidage gastrique ne suit pas).
 * - Sodium : 500 mg par litre bu (700 mg/L dès 25 °C, sueur plus abondante et plus longue).
 * - Glucides : 30-60 g/h (< 2 h ou facile), 60-90 g/h au-delà de 2 h à intensité modérée ou plus.
 * - Ultra (backyard) : repères de la prise de position de l'ISSN sur l'ultra-marathon (Tiller et coll. 2019) :
 *   30-50 g/h de glucides dans 150-400 kcal/h, 5-10 g/h de protéines, 450-750 mL/h, plus de 575 mg de sodium par litre.
 */
object Hydration {
    enum class Intensity(val label: String, val baseSweatLh: Double) {
        EASY("facile", 0.5),
        MODERATE("modérée", 0.75),
        HARD("soutenue", 1.0),
        ;

        companion object {
            fun parse(value: String?): Intensity = when (value?.lowercase()) {
                "easy", "facile", "endurance", "z1", "z2" -> EASY
                "hard", "soutenue", "dur", "tempo", "seuil" -> HARD
                else -> MODERATE
            }
        }
    }

    /** Ultra-marathon (ISSN, Tiller et coll. 2019) : glucides, boisson et sodium par heure. */
    val ULTRA_CARBS_GH = 30..50
    val ULTRA_DRINK_LH = 0.45..0.75
    const val ULTRA_SODIUM_MG_L = 575

    data class Plan(
        val sweatLh: Double,
        val drinkLh: Double,
        val totalLiters: Double,
        val bottles: Int,
        val sodiumMgH: Int,
        val carbsGh: IntRange,
        val notes: List<String>,
    )

    fun estimate(
        durationHours: Double,
        temperatureC: Double,
        humidityPct: Int? = null,
        intensity: Intensity = Intensity.MODERATE,
        bodyWeightKg: Double? = null,
        bottleMl: Int = 750,
        /** Ultra de nombreuses heures à basse intensité (backyard) : repères de l'ISSN. */
        ultra: Boolean = false,
    ): Plan {
        val weight = bodyWeightKg ?: 70.0
        var sweat = intensity.baseSweatLh * (weight / 70.0)
        if (temperatureC > 20) sweat += 0.03 * (temperatureC - 20)
        if ((humidityPct ?: 0) >= 70) sweat *= 1.10
        val drink = if (ultra) (sweat * 0.75).coerceIn(ULTRA_DRINK_LH.start, ULTRA_DRINK_LH.endInclusive) else (sweat * 0.75).coerceIn(0.4, 1.0)
        val total = drink * durationHours
        val sodiumPerLiter = if (temperatureC >= 25) 700 else if (ultra) ULTRA_SODIUM_MG_L else 500
        val carbs = when {
            ultra -> ULTRA_CARBS_GH
            durationHours < 2 || intensity == Intensity.EASY && durationHours < 3 -> 30..60
            else -> 60..90
        }
        val notes = buildList {
            if (ultra) add("Ultra : 150 à 400 kcal par heure avec du solide et 5 à 10 g de protéines, pas seulement des gels (prise de position ISSN 2019) ; teste tout à l'entraînement.")
            if (bodyWeightKg == null) add("Poids inconnu : calcul sur 70 kg.")
            if (temperatureC >= 28) add("Chaleur forte : partir tôt, mouiller nuque/avant-bras, prévoir un ravitaillement en eau.")
            if (sweat > drink / 0.75 + 0.01) add("Pertes supérieures à ce que l'estomac absorbe : une perte de poids de 1-2 % est attendue.")
            add("À affiner : se peser avant/après une sortie (1 kg perdu ≈ 1 L, + ce qui a été bu = sudation réelle).")
        }
        return Plan(
            sweatLh = sweat,
            drinkLh = drink,
            totalLiters = total,
            bottles = ceil(total * 1000 / bottleMl).toInt(),
            sodiumMgH = (drink * sodiumPerLiter).roundToInt(),
            carbsGh = carbs,
            notes = notes,
        )
    }

    fun describe(plan: Plan, durationHours: Double, temperatureC: Double, intensity: Intensity, bottleMl: Int = 750): String {
        fun f(v: Double) = String.format(Locale.FRENCH, "%.1f", v)
        return buildString {
            appendLine("Estimation pour ${f(durationHours)} h à ${temperatureC.roundToInt()} °C, intensité ${intensity.label} :")
            appendLine("- Sudation estimée : ${f(plan.sweatLh)} L/h ; boire ${f(plan.drinkLh)} L/h (≈ ${(plan.drinkLh * 1000 / 4).roundToInt()} ml toutes les 15 min)")
            appendLine("- Total : ${f(plan.totalLiters)} L, soit ${plan.bottles} bidon(s) de $bottleMl ml")
            appendLine("- Sodium : ${plan.sodiumMgH} mg/h (pastilles ou boisson d'effort)")
            appendLine("- Glucides : ${plan.carbsGh.first}-${plan.carbsGh.last} g/h")
            plan.notes.forEach { appendLine("- $it") }
        }.trim()
    }
}
