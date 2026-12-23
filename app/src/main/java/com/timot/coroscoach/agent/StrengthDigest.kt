package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.util.Locale

/**
 * Muscu des dernières semaines résumée pour le coach (calcul local, sans IA) : séances récentes exercice par exercice,
 * séries hebdomadaires par groupe, 1RM estimé des exercices travaillés et déséquilibres. Les séances de muscu n'ont pas
 * de fiche COROS : sans ce résumé, le coach ne les voit que par la fraîcheur musculaire.
 */
object StrengthDigest {
    /** Période résumée : assez pour une tendance de 1RM et une moyenne de séries par semaine. */
    const val WEEKS = 4L

    /** Séances détaillées exercice par exercice : celles des derniers jours. */
    const val DETAIL_DAYS = 7L

    /** Exercices suivis en 1RM estimé : les plus récemment travaillés. */
    const val MAX_LIFTS = 5

    private fun kg(v: Double) = String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

    private fun day(date: String) = runCatching { LocalDate.parse(date) }.getOrNull()?.let { "${it.dayOfMonth}/${it.monthValue}" } ?: date

    /** « Squat 5 × 25 rép. (meilleure série 5 × 100 kg, RPE 9) ». */
    fun exerciseLine(ex: ExerciseVolume): String {
        val load = if (ex.bestKg > 0) "meilleure série ${ex.bestReps} × ${kg(ex.bestKg)} kg" else "poids du corps"
        val rpe = ex.rpe?.let { ", RPE ${StrengthEntry.rpeText(it)}" }.orEmpty()
        return "${ex.name} ${ex.sets} séries, ${ex.reps} rép. ($load$rpe)"
    }

    /**
     * Version courte pour le check-in (modèle léger) : dernière séance et cible de la prochaine, assez pour trancher la
     * muscu du jour sans la section complète. Null sans muscu sur la période.
     */
    fun brief(sessions: List<StrengthSessionEntity>, today: LocalDate, known: StrengthBaseline.Known = StrengthBaseline.Known(today)): String? {
        val period = sessions.filter { it.date > today.minusWeeks(WEEKS).toString() && it.date <= today.toString() }.sortedBy { it.date }
        val last = period.lastOrNull() ?: return null
        return buildString {
            val exercises = StrengthParser.exercises(last)
            appendLine(
                "Dernière séance (${day(last.date)}) : " + if (exercises.isEmpty()) {
                    "${last.sets} séries non détaillées (séance libre)"
                } else {
                    exercises.joinToString(" ; ", transform = ::exerciseLine)
                } + ". ${period.size} séance(s) sur $WEEKS semaines.",
            )
            targets(sessions, period, known)?.let { append(it) }
        }.trim()
    }

    /** Même cible que l'écran « Mes records » (règle de l'app), pour que le coach en parte au lieu de la recalculer. */
    private fun targets(all: List<StrengthSessionEntity>, period: List<StrengthSessionEntity>, known: StrengthBaseline.Known): String? {
        // Calculée sur tout l'historique lu : la dernière séance normale peut dater d'avant la période.
        val from = period.first().date
        val targets = StrengthRecords.compute(all, known).filter { it.target != null && it.lastDate.toString() >= from }.take(MAX_LIFTS)
        if (targets.isEmpty()) return null
        return "Cible de la prochaine séance (écran « Mes records », règle de l'app) :\n" + targets.joinToString("\n") { "- ${it.name} : ${it.target?.replace("\n", " / ")}" }
    }

    /** Séances types de l'athlète : le coach s'y réfère au lieu d'inventer un autre programme. Null s'il n'y en a pas. */
    private fun programs(known: StrengthBaseline.Known): String? =
        known.programs.filter { !it.archived }.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Séances types choisies par l'athlète :\n") { p ->
            "- ${p.title} : " + p.exercises.joinToString(", ") { "${it.name} ${it.sets} s." }
        }

    /** Texte de la section, ou null sans muscu sur la période. */
    fun describe(sessions: List<StrengthSessionEntity>, today: LocalDate, known: StrengthBaseline.Known = StrengthBaseline.Known(today)): String? {
        val from = today.minusWeeks(WEEKS)
        val period = sessions.filter { it.date > from.toString() && it.date <= today.toString() }.sortedBy { it.date }
        if (period.isEmpty()) return null
        return buildString {
            val manual = period.count { StrengthEntry.isManual(it.labelId) }
            appendLine(
                "${period.size} séance(s) sur ${WEEKS} semaines" + (if (manual > 0) " (dont $manual saisie(s) dans l'app)" else "") +
                    ", tonnage ${StrengthParser.tonnageLabel(period.sumOf { it.tonnageKg })}.",
            )
            val recent = period.filter { it.date > today.minusDays(DETAIL_DAYS).toString() }
            recent.forEach { s ->
                val exercises = StrengthParser.exercises(s)
                appendLine(
                    "- ${day(s.date)} : " + if (exercises.isEmpty()) {
                        "${s.sets} séries non détaillées (séance libre : exercices à déclarer avec label_strength_session)"
                    } else {
                        exercises.joinToString(" ; ", transform = ::exerciseLine)
                    },
                )
            }
            val breakdown = StrengthParser.byMuscle(period)
            if (breakdown.muscles.isNotEmpty()) {
                appendLine(
                    "Séries par semaine (moyenne) : " + breakdown.muscles.joinToString(", ") {
                        "${it.group.label.lowercase()} ${String.format(Locale.FRENCH, "%.1f", it.sets / WEEKS.toDouble()).removeSuffix(",0")}"
                    } + ".",
                )
            }
            if (breakdown.freeSessions > 0) appendLine("${breakdown.freeSessions} séance(s) libre(s) sans exercices déclarés : muscles inconnus.")
            val lifts = StrengthStats.progression(period).take(MAX_LIFTS)
            if (lifts.isNotEmpty()) {
                appendLine("1RM estimé (Epley, sur la meilleure série de chaque séance) :")
                lifts.forEach { p ->
                    val trend = if (p.points.size >= 2) ", ${if (p.delta >= 0) "+" else ""}${kg(p.delta)} kg depuis le ${day(p.points.first().first)}" else ""
                    appendLine("- ${p.name} : ${kg(p.latest)} kg le ${day(p.points.last().first)}$trend (meilleur ${kg(p.best)} kg, ${p.bestSet})")
                }
            }
            programs(known)?.let { appendLine(it) }
            targets(sessions, period, known)?.let { appendLine(it) }
            StrengthStats.imbalances(breakdown.muscles).forEach { appendLine("Déséquilibre : $it") }
        }.trim()
    }
}
