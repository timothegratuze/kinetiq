package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RunningFormEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Foulée, sans IA : cadence, temps au sol, oscillation et ratio vertical, longueur de foulée, d'après les tours au km
 * de chaque sortie (1er km exclu). Mesures au poignet : à lire en tendance. Elles dépendent de l'allure, d'où des
 * moyennes sur les footings stables, l'allure à côté. Aucune valeur n'est jugée bonne ou mauvaise : leur lien avec
 * la performance et les blessures est faible ; seule la dérive en fin de sortie (temps au sol qui monte, cadence qui
 * baisse) signe souvent la fatigue.
 */
object RunningForm {
    /** Message prérempli de « Analyse avec le coach » : il lit les mesures avec l'outil. */
    const val DRAFT = "Analyse ma foulée (get_running_form) : qu'est-ce qui progresse, qu'est-ce qui se dégrade, et un travail de force, " +
        "de pliométrie, de cadence ou des gammes se justifie-t-il ? Donne le niveau de preuve et ce que les données ne permettent pas de conclure."

    /** Version du calcul : à une nouvelle version, les sorties déjà lues sont recalculées (tours relus). */
    const val VERSION = 3

    private val INTERVALS = Regex("""\d+\s*[x×]\s*\d+|fractionn|\bvma\b|côtes|\bcotes\b|interval|pyramide""", RegexOption.IGNORE_CASE)

    /** Titre de séance fractionnée (« 3 x 2000 m », « 2x15' seuil », « VMA courte ») : jamais une sortie continue. */
    fun isIntervalTitle(title: String): Boolean = INTERVALS.containsMatchIn(CorosTitles.repair(title))

    /** Fenêtre de lecture des tours passés (une fois par sortie). */
    const val HISTORY_WEEKS = 8L
    const val PERIOD_DAYS = 28L
    private const val DRIFT_MIN_LAPS = 6

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    enum class Metric(val label: String, val unit: String) {
        CADENCE("Cadence", "pas/min"),
        GROUND("Temps au sol", "ms"),
        OSCILLATION("Oscillation verticale", "cm"),
        RATIO("Ratio vertical", "%"),
        STRIDE("Longueur de foulée", "m"),
        ;

        fun value(f: RunningFormEntity): Double? = when (this) {
            CADENCE -> f.cadence?.toDouble()
            GROUND -> f.groundMs?.toDouble()
            OSCILLATION -> f.oscillationMm?.let { it / 10.0 }
            RATIO -> f.verticalRatio
            STRIDE -> f.strideCm?.let { it / 100.0 }
        }

        fun format(v: Double): String = when (this) {
            CADENCE, GROUND -> "${v.roundToInt()} $unit"
            OSCILLATION, RATIO -> String.format(Locale.FRENCH, "%.1f", v) + " $unit"
            STRIDE -> String.format(Locale.FRENCH, "%.2f", v) + " $unit"
        }

        /** Écart signé : « +3 pas/min », « −0,02 m ». */
        fun signed(d: Double): String {
            val body = format(abs(d))
            return when {
                body.startsWith("0 ") || body.startsWith("0,0 ") || body.startsWith("0,00 ") -> "±$body"
                d > 0 -> "+$body"
                else -> "−$body"
            }
        }
    }

    /**
     * Mesures d'une sortie depuis ses tours au km ; [steady] : footing stable (ni fractionné ni séance clé) ;
     * [continuous] : sans fractionné, seule condition pour une dérive (récupérations et retour au calme la fausseraient).
     * [steps] : étapes d'une séance structurée, prises à défaut de tours au km (COROS n'en donne plus pour elle depuis le
     * 17/12/2026) ; échauffement compris, chacune compte selon sa distance.
     */
    fun from(
        activity: ActivityLogEntity,
        kmLaps: List<LapAnalysis.Lap>,
        steady: Boolean,
        continuous: Boolean = steady,
        steps: List<LapAnalysis.Lap> = emptyList(),
    ): RunningFormEntity {
        val laps = kmLaps.filter { it.distanceM >= 900 }
        val base = if (laps.size >= 3) laps.drop(1) else laps.ifEmpty { steps }
        fun avg(list: List<LapAnalysis.Lap>, f: (LapAnalysis.Lap) -> Number?): Double? {
            val values = list.mapNotNull { lap -> f(lap)?.let { it.toDouble() to if (laps.isEmpty()) lap.distanceM else 1.0 } }
            val weight = values.sumOf { it.second }
            return if (weight > 0) values.sumOf { it.first * it.second } / weight else null
        }
        fun drift(f: (LapAnalysis.Lap) -> Number?): Int? {
            if (!continuous || base.size < DRIFT_MIN_LAPS) return null
            val third = base.size / 3
            val start = avg(base.take(third), f) ?: return null
            val end = avg(base.takeLast(third), f) ?: return null
            return (end - start).roundToInt()
        }
        val seconds = activity.durationSeconds ?: kmLaps.sumOf { it.seconds }.roundToInt()
        return RunningFormEntity(
            labelId = activity.labelId,
            date = activity.date,
            title = activity.title,
            minutes = seconds / 60,
            paceSec = avg(base) { it.adjustedPaceSec ?: it.paceSec }?.roundToInt(),
            steady = steady,
            cadence = avg(base) { it.cadence }?.roundToInt(),
            groundMs = avg(base) { it.groundMs }?.roundToInt(),
            oscillationMm = avg(base) { it.oscillationMm }?.roundToInt(),
            verticalRatio = avg(base) { it.verticalRatioTenths }?.let { it.roundToInt() / 10.0 },
            strideCm = avg(base) { it.strideCm }?.roundToInt(),
            groundDriftMs = drift { it.groundMs },
            cadenceDrift = drift { it.cadence },
        )
    }

    fun hasDynamics(f: RunningFormEntity): Boolean = f.cadence != null || f.groundMs != null || f.strideCm != null

    /** Moyennes des footings stables d'une période. */
    data class Period(val runs: Int, val paceSec: Int?, val values: Map<Metric, Double>)

    fun period(forms: List<RunningFormEntity>, from: LocalDate, to: LocalDate): Period {
        val runs = forms.filter { it.steady && hasDynamics(it) && it.date >= from.toString() && it.date <= to.toString() }
        val values = Metric.entries.mapNotNull { m -> runs.mapNotNull(m::value).takeIf { it.isNotEmpty() }?.let { m to it.average() } }.toMap()
        return Period(runs.size, runs.mapNotNull { it.paceSec }.takeIf { it.isNotEmpty() }?.average()?.roundToInt(), values)
    }

    fun recent(forms: List<RunningFormEntity>, today: LocalDate) = period(forms, today.minusDays(PERIOD_DAYS - 1), today)

    fun previous(forms: List<RunningFormEntity>, today: LocalDate) = period(forms, today.minusDays(2 * PERIOD_DAYS - 1), today.minusDays(PERIOD_DAYS))

    /** Sorties continues avec une dérive mesurée (au moins 7 tours au km), des plus récentes aux plus anciennes. */
    fun drifts(forms: List<RunningFormEntity>): List<RunningFormEntity> =
        forms.filter { it.groundDriftMs != null || it.cadenceDrift != null }.sortedByDescending { it.date }

    fun pace(sec: Int): String = Pace.format(sec) + " /km"

    private fun signedInt(v: Int, unit: String) = (if (v > 0) "+" else if (v < 0) "−" else "±") + "${abs(v)} $unit"

    /** « Footings des 4 dernières semaines : 6, à 5:42 /km (4 précédentes : 5, à 5:47 /km). » */
    fun paceLine(recent: Period, previous: Period): String = buildString {
        append("Footings des 4 dernières semaines : ${recent.runs}")
        recent.paceSec?.let { append(", à ${pace(it)}") }
        if (previous.runs > 0) {
            append(" (4 précédentes : ${previous.runs}")
            previous.paceSec?.let { append(", à ${pace(it)}") }
            append(")")
        }
        append(".")
    }

    /** « 12 oct. · SL 18 km (1 h 40) : temps au sol +12 ms, cadence −3 pas/min ». */
    fun driftLine(f: RunningFormEntity): String = buildString {
        append(runCatching { LocalDate.parse(f.date).format(DAY) }.getOrDefault(f.date))
        append(" · ${f.title} (${PlanView.duration(f.minutes * 60)}) : ")
        append(listOfNotNull(f.groundDriftMs?.let { "temps au sol ${signedInt(it, "ms")}" }, f.cadenceDrift?.let { "cadence ${signedInt(it, "pas/min")}" }).joinToString(", "))
    }

    /** Dérive moyenne : « temps au sol +9 ms, cadence −2 pas/min (4 sorties) ». */
    fun driftSummary(list: List<RunningFormEntity>): String? {
        if (list.isEmpty()) return null
        val ground = list.mapNotNull { it.groundDriftMs }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val cadence = list.mapNotNull { it.cadenceDrift }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val parts = listOfNotNull(ground?.let { "temps au sol ${signedInt(it, "ms")}" }, cadence?.let { "cadence ${signedInt(it, "pas/min")}" })
        if (parts.isEmpty()) return null
        return parts.joinToString(", ") + " (${if (list.size > 1) "${list.size} sorties" else "1 sortie"})"
    }

    private fun periodText(p: Period): String =
        Metric.entries.mapNotNull { m -> p.values[m]?.let { "${m.label.lowercase()} ${m.format(it)}" } }.joinToString(", ")

    /** Une ligne pour le sommaire du contexte ; null sans sortie analysée. */
    fun headline(forms: List<RunningFormEntity>, today: LocalDate): String? {
        val analysed = forms.filter(::hasDynamics)
        if (analysed.isEmpty()) return null
        val recent = recent(forms, today)
        return buildString {
            append(if (analysed.size > 1) "${analysed.size} sorties analysées" else "1 sortie analysée")
            append(" sur $HISTORY_WEEKS semaines")
            if (recent.runs > 0) {
                append(" ; footings récents")
                recent.paceSec?.let { append(" à ${pace(it)}") }
                append(" : ")
                append(listOfNotNull(recent.values[Metric.CADENCE]?.let(Metric.CADENCE::format), recent.values[Metric.GROUND]?.let { "temps au sol ${Metric.GROUND.format(it)}" }).joinToString(", "))
            }
            driftSummary(drifts(forms).take(5))?.let { append(" ; fin de sortie : $it") }
        }
    }

    /** Réponse de l'outil get_running_form : périodes, dérive, sortie par sortie depuis [detailSince]. */
    fun describe(forms: List<RunningFormEntity>, today: LocalDate, detailSince: LocalDate = today.minusWeeks(HISTORY_WEEKS)): String {
        val analysed = forms.filter(::hasDynamics).sortedByDescending { it.date }
        if (analysed.isEmpty()) return "Aucune sortie de course avec des dynamiques mesurées sur la période."
        val recent = recent(forms, today)
        val previous = previous(forms, today)
        return buildString {
            appendLine("Foulée d'après les tours au km COROS (1er km exclu), mesurée au poignet : à lire en tendance. Équilibre gauche/droite et raideur de jambe non mesurés (pas de capteur POD).")
            appendLine(paceLine(recent, previous))
            if (recent.runs > 0) appendLine("- 4 dernières semaines : ${periodText(recent)}")
            if (previous.runs > 0) appendLine("- 4 semaines précédentes : ${periodText(previous)}")
            driftSummary(drifts(forms).take(5))?.let { appendLine("Fin de sortie (au moins 7 km, tiers de fin moins tiers de début) : $it.") }
            appendLine("Sorties (date · titre · durée · allure · footing stable · cadence pas/min · sol ms · oscillation cm · ratio % · foulée m · dérive) :")
            analysed.filter { it.date >= detailSince.toString() }.forEach { f ->
                val cells = listOf(
                    f.date, f.title, PlanView.duration(f.minutes * 60), f.paceSec?.let(::pace) ?: "-", if (f.steady) "oui" else "non",
                    f.cadence?.toString() ?: "-", f.groundMs?.toString() ?: "-",
                    f.oscillationMm?.let { String.format(Locale.FRENCH, "%.1f", it / 10.0) } ?: "-",
                    f.verticalRatio?.let { String.format(Locale.FRENCH, "%.1f", it) } ?: "-",
                    f.strideCm?.let { String.format(Locale.FRENCH, "%.2f", it / 100.0) } ?: "-",
                    listOfNotNull(f.groundDriftMs?.let { "sol ${signedInt(it, "ms")}" }, f.cadenceDrift?.let { "cadence ${signedInt(it, "pas/min")}" }).joinToString(", ").ifEmpty { "-" },
                )
                appendLine("- " + cells.joinToString(" · "))
            }
        }.trim()
    }
}
