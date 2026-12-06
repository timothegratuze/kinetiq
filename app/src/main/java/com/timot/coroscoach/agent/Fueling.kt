package com.timot.coroscoach.agent

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Plan de ravitaillement d'une sortie longue ou d'une course, sans IA, à partir de l'hydratation calculée
 * ([Hydration]) et des produits de l'athlète : maltodextrine et fructose (gels maison, bidons au vélo), bonbons.
 *
 * Repères :
 * - moins de 75 min : eau seule, sauf intensité soutenue (bain de bouche ou 30 g/h) ;
 * - glucides au milieu de la fourchette de [Hydration] (30-60 ou 60-90 g/h) ; plus de 60 g/h → mélange
 *   maltodextrine:fructose 2:1 (1:0,8 à partir de 90 g/h), le fructose passant par un autre transporteur ;
 * - gel maison ≈ 25 g de glucides (17 g de malto + 8 g de fructose dans 40 ml d'eau), toutes les 20 à 30 min ;
 * - au vélo, l'essentiel dans les bidons (concentration ≤ 8 % pour rester digeste, au-delà gels ou bonbons en plus) ;
 * - bonbons gélifiés ≈ 77 g de glucides pour 100 g (≈ 2,5 g par ourson) ;
 * - sodium dans les bidons ou en pastilles, d'après la sudation.
 */
object Fueling {
    enum class Sport(val label: String) { RUN("course"), BIKE("vélo") }

    const val GEL_CARBS = 25
    const val CANDY_CARBS_PER_100G = 77

    /** Concentration maximale d'un bidon (g de glucides par litre) pour rester digeste. */
    const val MAX_BOTTLE_G_PER_L = 80

    data class Plan(
        val carbsPerHour: Int,
        val totalCarbs: Int,
        /** Part de fructose dans le mélange (0 : malto seule). */
        val fructoseShare: Double,
        val maltoGrams: Int,
        val fructoseGrams: Int,
        val gels: Int,
        val gelEveryMin: Int?,
        /** Vélo : glucides par bidon et nombre de bidons « énergie ». */
        val bottleCarbs: Int?,
        val energyBottles: Int?,
        val candyGrams: Int,
        val sodiumMg: Int,
        val schedule: List<String>,
        val notes: List<String>,
    )

    fun plan(
        sport: Sport,
        durationHours: Double,
        hydration: Hydration.Plan,
        intensity: Hydration.Intensity = Hydration.Intensity.MODERATE,
        bottleMl: Int = 750,
    ): Plan {
        val minutes = (durationHours * 60).roundToInt()
        val perHour = when {
            minutes < 75 && intensity != Hydration.Intensity.HARD -> 0
            minutes < 75 -> 30
            else -> (hydration.carbsGh.first + hydration.carbsGh.last) / 2
        }
        // Rien les 15-20 premières minutes : le petit-déjeuner ou le dernier repas couvre le début.
        val fuelledHours = if (perHour == 0) 0.0 else (durationHours - 0.25).coerceAtLeast(0.0)
        val target = (perHour * fuelledHours).roundToInt()
        val fructoseShare = when {
            perHour >= 90 -> 0.8 / 1.8
            perHour > 60 -> 1.0 / 3
            else -> 0.0
        }
        val sodium = (hydration.sodiumMgH * durationHours).roundToInt()
        val notes = mutableListOf<String>()
        val schedule = mutableListOf<String>()
        var gels = 0
        var gelEvery: Int? = null
        var bottleCarbs: Int? = null
        var energyBottles: Int? = null
        var candyCarbs = 0
        var total = target

        if (perHour == 0) {
            notes += "Moins de 75 min : de l'eau suffit (un repas riche en glucides 2-3 h avant)."
        } else when (sport) {
            Sport.RUN -> {
                // Gels maison réguliers dès 20 min ; ce qui ne tient pas dans la sortie passe en bonbons.
                val wanted = (target.toDouble() / GEL_CARBS).roundToInt().coerceAtLeast(1)
                gelEvery = (60.0 * GEL_CARBS / perHour).roundToInt().coerceIn(15, 45)
                var t = 20
                while (gels < wanted && t < minutes) {
                    schedule += "${hm(t)} gel ${gels + 1}"
                    gels++
                    t += gelEvery
                }
                candyCarbs = (wanted - gels) * GEL_CARBS
                total = gels * GEL_CARBS + candyCarbs
                val malto = (GEL_CARBS * (1 - fructoseShare)).roundToInt()
                notes += "Gel maison : " + (if (fructoseShare > 0) "$malto g de malto + ${GEL_CARBS - malto} g de fructose" else "$GEL_CARBS g de malto") +
                    " dans 40 ml d'eau (flasque ou sachet) ; bien boire avec."
                if (minutes >= 150) notes += "Au-delà de 2 h 30, alterner gels et bonbons si l'estomac sature."
            }
            Sport.BIKE -> {
                // Bidons à 80 g/L au plus ; le reste moitié gels, moitié bonbons, plus faciles à doser à vélo.
                bottleCarbs = (MAX_BOTTLE_G_PER_L * bottleMl / 1000.0).roundToInt()
                val fromBottles = minOf(target, hydration.bottles.coerceAtLeast(1) * bottleCarbs)
                energyBottles = ceil(fromBottles.toDouble() / bottleCarbs).toInt()
                val rest = target - fromBottles
                gels = rest / (2 * GEL_CARBS)
                candyCarbs = rest - gels * GEL_CARBS
                schedule += "toutes les 15-20 min, quelques gorgées du bidon énergie (≈ ${(perHour / 4.0).roundToInt()} g par quart d'heure)"
                if (rest > 0) schedule += "dès la 2e heure, bonbons ou gel toutes les 30-45 min en complément"
                notes += "Bidon énergie : $bottleCarbs g de glucides dans $bottleMl ml" +
                    (if (fructoseShare > 0) " (${(bottleCarbs * (1 - fructoseShare)).roundToInt()} g de malto + ${(bottleCarbs * fructoseShare).roundToInt()} g de fructose)" else " de malto") +
                    ", plus une pincée de sel."
                if (hydration.bottles > energyBottles) notes += "Autres bidons : eau (avec une pincée de sel s'il fait chaud)."
            }
        }
        val candy = (candyCarbs * 100.0 / CANDY_CARBS_PER_100G).roundToInt()
        val mixed = total - candyCarbs
        val fructose = (mixed * fructoseShare).roundToInt()
        if (fructoseShare == 0.0 && perHour > 0) notes += "Jusqu'à 60 g/h, la malto seule suffit ; le fructose devient utile au-delà."
        if (perHour > 60) notes += "À $perHour g/h, habitue ton intestin sur les sorties longues avant une course."
        return Plan(
            carbsPerHour = perHour,
            totalCarbs = total,
            fructoseShare = fructoseShare,
            maltoGrams = mixed - fructose,
            fructoseGrams = fructose,
            gels = gels,
            gelEveryMin = gelEvery,
            bottleCarbs = bottleCarbs,
            energyBottles = energyBottles,
            candyGrams = candy,
            sodiumMg = sodium,
            schedule = schedule,
            notes = notes,
        )
    }

    fun hm(minutes: Int) = Durations.clock(minutes)

    fun describe(plan: Plan, sport: Sport, durationHours: Double): String = buildString {
        appendLine("Ravitaillement ${sport.label}, ${hm((durationHours * 60).roundToInt())} :")
        if (plan.carbsPerHour == 0) {
            plan.notes.forEach { appendLine("- $it") }
            return@buildString
        }
        appendLine("- Glucides : ${plan.carbsPerHour} g/h, ${plan.totalCarbs} g au total")
        val mix = if (plan.fructoseGrams > 0) "${plan.maltoGrams} g de malto + ${plan.fructoseGrams} g de fructose" else "${plan.maltoGrams} g de malto"
        appendLine("- À préparer : $mix" + (if (plan.candyGrams > 0) " ; ${plan.candyGrams} g de bonbons" else ""))
        if (plan.gels > 0) appendLine("- Gels maison : ${plan.gels}" + (plan.gelEveryMin?.let { " (un toutes les $it min)" } ?: ""))
        plan.energyBottles?.let { appendLine("- Bidons énergie : $it de ${plan.bottleCarbs} g") }
        appendLine("- Sodium : ${plan.sodiumMg} mg sur la sortie")
        if (plan.schedule.isNotEmpty()) appendLine("- Timing : " + plan.schedule.joinToString(" · "))
        plan.notes.forEach { appendLine("- $it") }
    }.trim()

    /** Résumé d'une ligne (carte de séance de l'onglet Plan) et détail à déplier. */
    data class Brief(val summary: String, val lines: List<String>)

    fun brief(plan: Plan, hydration: Hydration.Plan): Brief {
        fun l(v: Double) = String.format(Locale.FRENCH, "%.1f", v)
        val drink = "${l(hydration.drinkLh)} L/h"
        val drinking = "Boire : $drink (≈ ${(hydration.drinkLh * 1000 / 4).roundToInt()} ml toutes les 15 min), ${l(hydration.totalLiters)} L au total"
        if (plan.carbsPerHour == 0) return Brief("eau seule · $drink", listOf(drinking) + plan.notes)
        val carry = buildList {
            plan.energyBottles?.let { add(if (it > 1) "$it bidons énergie" else "1 bidon énergie") }
            if (plan.gels > 0) add(if (plan.gels > 1) "${plan.gels} gels" else "1 gel")
            if (plan.candyGrams > 0) add("${plan.candyGrams} g de bonbons")
        }
        val mix = if (plan.fructoseGrams > 0) "${plan.maltoGrams} g de malto + ${plan.fructoseGrams} g de fructose" else "${plan.maltoGrams} g de malto"
        return Brief(
            summary = (listOf("${plan.carbsPerHour} g/h") + carry + drink).joinToString(" · "),
            lines = buildList {
                add("À préparer : $mix" + (if (plan.candyGrams > 0) " ; ${plan.candyGrams} g de bonbons" else "") + " (${plan.totalCarbs} g de glucides)")
                if (plan.schedule.isNotEmpty()) add("Timing : " + plan.schedule.joinToString(" · "))
                add(drinking)
                add("Sodium : ${plan.sodiumMg} mg sur la sortie")
                addAll(plan.notes)
            },
        )
    }

    fun parseSport(value: String?): Sport = if (value?.lowercase()?.let { "bike" in it || "vélo" in it || "velo" in it || "cycl" in it } == true) Sport.BIKE else Sport.RUN
}
