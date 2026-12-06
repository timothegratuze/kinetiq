package com.timot.coroscoach.agent

import java.util.Locale
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Allures corrigées de la chaleur (sans IA), d'après la table de Mark Hadley reprise par de nombreux entraîneurs :
 * température et point de rosée additionnés en °F. Jusqu'à 100, rien ; puis l'allure d'un même effort ralentit de
 * 0,5 % (110) à 10 % (180) ; au-delà, pas d'effort intense. Repère de terrain, pas une étude : chaque palier est une
 * fourchette (acclimatation, gabarit), lue ici au prorata et arrondie à 0,5 %. Course à pied seulement.
 */
object HeatPace {
    /** Somme température + point de rosée (°F) → correction (%), interpolée entre deux paliers. */
    private val TABLE = listOf(
        100.0 to 0.0, 110.0 to 0.5, 120.0 to 1.0, 130.0 to 2.0, 140.0 to 3.0,
        150.0 to 4.5, 160.0 to 6.0, 170.0 to 8.0, 180.0 to 10.0,
    )

    /** Correction donnée à partir de ce seuil. */
    const val SHOWN_PCT = 1.0

    /** Correction qui suffit à signaler une séance clé la veille (ralentissement constaté dès sumF ≥ 140 °F). */
    const val ISSUE_PCT = 3.0

    /** Au-delà, la table déconseille l'effort intense. */
    const val MAX_SUM_F = 180.0

    // Formule de Magnus, coefficients d'Alduchov et Eskridge (1996).
    private const val A = 17.625
    private const val B = 243.04

    data class Adjustment(val tempC: Double, val dewPointC: Double) {
        val sumF: Double get() = tempC * 9 / 5 + 32 + dewPointC * 9 / 5 + 32
        val tooHot: Boolean get() = sumF > MAX_SUM_F

        /** Ralentissement (%), arrondi à 0,5. */
        val pct: Double get() = (raw(sumF) * 2).roundToInt() / 2.0
        val factor: Double get() = 1 + pct / 100
        val shown: Boolean get() = tooHot || pct >= SHOWN_PCT
    }

    fun raw(sumF: Double): Double {
        if (sumF <= TABLE.first().first) return 0.0
        if (sumF >= TABLE.last().first) return TABLE.last().second
        val upper = TABLE.indexOfFirst { it.first >= sumF }
        val (x0, y0) = TABLE[upper - 1]
        val (x1, y1) = TABLE[upper]
        return y0 + (sumF - x0) / (x1 - x0) * (y1 - y0)
    }

    fun dewPoint(tempC: Double, humidity: Int): Double {
        val g = ln(humidity.coerceIn(1, 100) / 100.0) + A * tempC / (B + tempC)
        return B * g / (A - g)
    }

    fun of(tempC: Double?, humidity: Int?): Adjustment? =
        if (tempC == null || humidity == null) null else Adjustment(tempC, dewPoint(tempC, humidity))

    /** Conditions moyennes d'un créneau (heures sans température ou humidité ignorées). */
    fun of(hours: List<KeyWeather.Hour>): Adjustment? {
        val known = hours.mapNotNull { h -> h.temp?.let { t -> h.humidity?.let { t to it } } }
        if (known.isEmpty()) return null
        return Adjustment(known.map { it.first }.average(), known.map { (t, rh) -> dewPoint(t, rh) }.average())
    }

    fun slower(paceSec: Int, a: Adjustment): Int = (paceSec * a.factor).roundToInt()

    private val PACE = Regex("""(?:@|(?<!\p{L})à)\s*(\d:[0-5]\d)(?![\d:])|(?<![\d:])(\d:[0-5]\d)\s*/\s*km""", RegexOption.IGNORE_CASE)

    /** Allures cibles écrites dans un titre (« 6x1000 @ 3:45 », « 3 x 2000 m à 4:05 », « 4:10/km »). */
    fun paces(title: String): List<Int> = PACE.findAll(title)
        .mapNotNull { m -> FitnessParser.seconds(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
        .filter { it in 150..450 }
        .distinct().take(3).toList()

    fun pctText(a: Adjustment): String = String.format(Locale.FRENCH, "%.1f", a.pct).removeSuffix(",0") + " %"

    private fun conditions(a: Adjustment) = "${a.tempC.roundToInt()} °C, point de rosée ${a.dewPointC.roundToInt()} °C ; table de Hadley"

    /**
     * Conseil pour une séance : « allures à ralentir d'environ 4,5 % pour le même effort (28 °C, point de rosée
     * 20 °C ; table de Hadley) : 3:45 → 3:55/km ». [paces] : allures cibles ; [label] les précède (« au seuil »).
     */
    fun advice(a: Adjustment, paces: List<Int> = emptyList(), label: String? = null): String {
        if (a.tooHot) return "trop chaud pour un effort intense (${conditions(a)}) : cours aux sensations ou change d'heure"
        val converted = paces.joinToString(", ") { "${Pace.format(it)} → ${Pace.format(slower(it, a))}/km" }
        val tail = if (converted.isEmpty()) "" else " : " + listOfNotNull(label, converted).joinToString(" ")
        return "allures à ralentir d'environ ${pctText(a)} pour le même effort (${conditions(a)})$tail"
    }
}
