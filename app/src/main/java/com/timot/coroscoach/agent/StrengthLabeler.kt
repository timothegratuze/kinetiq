package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.DebriefStatus
import java.time.LocalDate
import java.util.Locale

/**
 * Exercices d'une séance de muscu, dits au coach : séance libre (COROS n'y donne au mieux que la zone) ou programme
 * défilé sur la montre sans être suivi (COROS garde les exercices et les valeurs prévus). Les exercices déclarés
 * prennent les séries dans l'ordre, avec leurs répétitions et charges réelles si elles sont données, et le tonnage
 * par muscle, la progression et la fraîcheur musculaire les prennent en compte.
 */
class StrengthLabeler(
    private val db: CoachDatabase,
    /** Tours bruts `queryActivityLapData` d'une séance (null si COROS indisponible). */
    private val laps: suspend (ActivityLogEntity) -> String?,
    /** Séances de muscu d'un jour hors historique local, cherchées dans COROS. */
    private val findRemote: suspend (LocalDate) -> List<ActivityLogEntity>,
) {
    private suspend fun sessionsOn(date: LocalDate): List<ActivityLogEntity> {
        val local = db.metrics().activitiesBetween(date.toString(), date.toString()).filter { StrengthParser.isStrength(it) }
        return local.ifEmpty { findRemote(date) }.ifEmpty {
            db.strength().on(date.toString())
                .filterNot { StrengthEntry.isManual(it.labelId) }
                .map { StrengthEntry.placeholder(it.labelId, date) }
        }
    }

    private suspend fun pick(date: LocalDate, labelId: String?): Pair<ActivityLogEntity?, String?> {
        val sessions = sessionsOn(date)
        return when {
            sessions.isEmpty() -> null to "Aucune séance de muscu le $date (ni dans l'historique, ni dans COROS)."
            labelId != null -> (sessions.firstOrNull { it.labelId == labelId } to "Séance $labelId introuvable le $date.")
            sessions.size > 1 -> null to "Plusieurs séances de muscu le $date : précise label_id parmi " +
                sessions.joinToString { "${it.labelId} (${it.title})" } + "."
            else -> sessions.single() to null
        }
    }

    private fun stillRunning(date: LocalDate) =
        "Séance du $date encore en cours sur la montre, ses séries sont incomplètes : rien n'est enregistré. Recommence une fois la séance arrêtée et synchronisée."

    private fun kg(v: Double) = String.format(Locale.FRANCE, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

    private fun setLine(index: Int, s: StrengthSet, named: Boolean = false) =
        "S${index + 1} ${if (named) "${s.exercise} " else ""}${s.reps} × ${if (s.weightKg > 0) "${kg(s.weightKg)} kg" else "poids du corps"} " +
            "(${s.seconds.toInt()} s${if (s.zone.isEmpty()) "" else ", zone ${s.zone}"})"

    private fun declared(labels: List<StrengthLabel>) = labels.joinToString { l ->
        "${l.exercise} ×${l.sets}" + listOfNotNull(
            l.reps?.let { "$it rép." },
            l.weightKg?.let { if (it > 0) "${kg(it)} kg" else "poids du corps" },
            l.rpe?.let { "RPE ${StrengthEntry.rpeText(it)}" },
        ).takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()
    }

    /**
     * Ajoute [extra] (saisie rapide de l'app) aux exercices déjà déclarés de la séance [labelId]. Séance programmée sans
     * déclaration : le programme de la montre est d'abord repris tel quel (séries, répétitions et charges de la
     * montre), pour que l'exercice ajouté ne l'écarte pas. Renvoie le texte de [label] et la liste visée.
     */
    suspend fun append(date: LocalDate, labelId: String, extra: List<StrengthLabel>): Pair<String, List<StrengthLabel>> {
        val existing = StrengthParser.labels(db.strength().get(labelId))
        val base = existing.ifEmpty {
            val activity = pick(date, labelId).first
            val sets = activity?.let { laps(it) }?.let(StrengthParser::sets).orEmpty()
            if (sets.any { !StrengthParser.isGeneric(it.exercise) }) program(sets) else emptyList()
        }
        val labels = base + extra
        return label(date, labelId, labels) to labels
    }

    /** Programme suivi sur la montre en exercices déclarés : séries consécutives d'un même exercice, valeurs de la montre. */
    private fun program(sets: List<StrengthSet>): List<StrengthLabel> = sets.fold(mutableListOf<StrengthLabel>()) { acc, s ->
        val last = acc.lastOrNull()
        if (last != null && last.exercise == s.exercise) acc[acc.lastIndex] = last.copy(sets = last.sets + 1) else acc += StrengthLabel(s.exercise, 1)
        acc
    }

    /** Séries enregistrées par la montre et exercices déjà déclarés, pour préparer l'attribution. */
    suspend fun describe(date: LocalDate, labelId: String? = null): String {
        val (activity, error) = pick(date, labelId)
        if (activity == null) return error.orEmpty()
        val text = laps(activity) ?: return "Détail COROS indisponible pour la séance du $date."
        if (LiveActivity.inProgress(text)) return stillRunning(date)
        val sets = StrengthParser.sets(text)
        if (sets.isEmpty()) return "Aucune série enregistrée dans la séance du $date."
        val programmed = sets.any { !StrengthParser.isGeneric(it.exercise) }
        val labels = StrengthParser.labels(db.strength().get(activity.labelId))
        return buildString {
            appendLine("Séance « ${activity.title} » du $date (label_id ${activity.labelId}) : ${sets.size} séries.")
            if (programmed) {
                appendLine("Séance programmée : COROS nomme les exercices du programme suivi sur la montre.")
                sets.forEachIndexed { i, s -> appendLine(setLine(i, s, named = true)) }
                if (labels.isEmpty()) {
                    append(
                        "Si l'athlète a fait d'autres exercices (programme défilé sans être suivi), déclare tout ce qu'il a fait avec " +
                            "label_strength_session, dans l'ordre, avec répétitions et charge réelles (la montre n'a enregistré que les valeurs " +
                            "prévues) : ils remplacent le programme, les séries prévues en trop sont écartées. Sinon, rien à faire.",
                    )
                } else {
                    append("Déjà déclaré (remplace le programme) : " + declared(labels))
                }
            } else {
                sets.forEachIndexed { i, s -> appendLine(setLine(i, s)) }
                if (labels.isEmpty()) {
                    append("Aucun exercice déclaré : demande à l'athlète ce qu'il a fait (dans l'ordre, nombre de séries), puis label_strength_session.")
                } else {
                    append("Déjà déclaré : " + declared(labels))
                }
            }
        }.trim()
    }

    /** Séries enregistrées par la montre pour la séance [labelId] du [date] ; null si COROS ne répond pas. */
    suspend fun watchSets(date: LocalDate, labelId: String): List<StrengthSet>? {
        val activity = pick(date, labelId).first ?: return null
        return laps(activity)?.let(StrengthParser::sets)
    }

    /** Déclaration déjà enregistrée pour une séance, face à celle qui la remplacerait. */
    data class Replacement(val labelId: String, val before: String, val after: String)

    /** Ce que [label] remplacerait ; null si la séance n'a encore aucun exercice déclaré (ou reste à préciser). */
    suspend fun replacement(date: LocalDate, labelId: String?, labels: List<StrengthLabel>): Replacement? {
        val activity = pick(date, labelId).first ?: return null
        val existing = StrengthParser.labels(db.strength().get(activity.labelId))
        if (existing.isEmpty()) return null
        return Replacement(activity.labelId, card(existing), card(merged(existing, trimmed(labels), keepRpe = true)))
    }

    private fun card(labels: List<StrengthLabel>) = labels.joinToString("\n") { l ->
        declared(listOf(l.copy(exercise = ActionSummary.oneLine(l.exercise)))) + l.muscles.takeIf { it.isNotEmpty() }?.joinToString(" + ", " · ") { it.label }.orEmpty()
    }

    private fun trimmed(labels: List<StrengthLabel>) = labels.map { it.copy(exercise = it.exercise.trim()) }.filter { it.exercise.isNotEmpty() && it.sets > 0 }

    /** RPE et groupes musculaires déjà saisis : gardés quand une nouvelle déclaration ne les redonne pas pour le même exercice. */
    private fun merged(existing: List<StrengthLabel>, labels: List<StrengthLabel>, keepRpe: Boolean): List<StrengthLabel> {
        val rpe = existing.filter { it.rpe != null }.associate { plainText(it.exercise) to it.rpe }
        val muscles = existing.filter { it.muscles.isNotEmpty() }.associate { plainText(it.exercise) to it.muscles }
        return labels.map {
            it.copy(
                rpe = if (keepRpe && it.rpe == null) rpe[plainText(it.exercise)] else it.rpe,
                muscles = it.muscles.ifEmpty { muscles[plainText(it.exercise)].orEmpty() },
            )
        }
    }

    /**
     * Enregistre les exercices déclarés et renvoie la répartition obtenue (tonnage par exercice et par muscle).
     * [keepRpe] : un exercice redéclaré sans RPE garde celui déjà saisi (déclaration du coach) ; faux pour l'écran de
     * séance, où l'athlète voit et corrige tout. [dryRun] : mêmes contrôles et même texte, rien n'est écrit.
     */
    suspend fun label(date: LocalDate, labelId: String?, labels: List<StrengthLabel>, keepRpe: Boolean = true, dryRun: Boolean = false): String {
        val trimmed = trimmed(labels)
        if (trimmed.isEmpty()) return "Erreur : au moins un exercice avec son nombre de séries."
        trimmed.firstOrNull { (it.reps != null && it.reps !in 1..100) || (it.weightKg != null && it.weightKg !in 0.0..500.0) }?.let {
            return "Erreur : ${it.exercise} : répétitions entre 1 et 100, charge entre 0 (poids du corps) et 500 kg."
        }
        val (activity, error) = pick(date, labelId)
        if (activity == null) return error.orEmpty()
        val cleaned = merged(StrengthParser.labels(db.strength().get(activity.labelId)), trimmed, keepRpe)
        val text = laps(activity)
        // Séance encore en cours sur la montre : ses séries sont partielles, et une séance enregistrée n'est plus relue.
        // Seuls des exercices entièrement déclarés (séance en salle, écran de saisie) se passent d'elles.
        val live = text != null && LiveActivity.inProgress(text)
        if (live && cleaned.any { it.reps == null || it.weightKg == null }) return stillRunning(date)
        if (text == null && cleaned.any { it.reps == null }) {
            return "Détail COROS indisponible pour la séance du $date : réessaie plus tard."
        }
        val sets = text?.takeUnless { live }?.let(StrengthParser::sets).orEmpty()
        val programmed = sets.any { !StrengthParser.isGeneric(it.exercise) }
        val declared = cleaned.sumOf { it.sets }
        // Séries au-delà de celles de la montre : ajoutées seulement avec leurs répétitions déclarées.
        var counted = 0
        val missingReps = cleaned.filter { label -> (counted + label.sets > sets.size && label.reps == null).also { counted += label.sets } }
        if (missingReps.isNotEmpty()) {
            return "Erreur : la montre a enregistré ${sets.size} séries, les exercices déclarés en totalisent $declared. " +
                "Vérifie avec l'athlète (séries oubliées ou en trop) ; une série en plus de la montre demande ses répétitions " +
                "(et sa charge) : à donner pour ${missingReps.joinToString { it.exercise }}. Puis recommence.\n" +
                sets.mapIndexed { i, s -> setLine(i, s, named = programmed) }.joinToString("\n")
        }
        val session = StrengthParser.summarize(activity, sets, cleaned)
        if (!dryRun) {
            db.strength().upsert(listOf(session))
            db.debriefs().get(activity.labelId)?.takeIf { it.status == DebriefStatus.AWAITING }?.let {
                db.debriefs().upsert(it.copy(status = DebriefStatus.LOCAL))
            }
        }
        val exercises = StrengthParser.exercises(session).associateBy { it.name }
        var first = 0
        return buildString {
            appendLine("Séance du $date enregistrée : ${StrengthParser.tonnageLabel(session.tonnageKg)} au total.")
            cleaned.forEach { label ->
                val ex = exercises[label.exercise]
                val groups = label.muscles.ifEmpty { Muscles.groups(label.exercise) }.distinct()
                val range = if (label.sets == 1) "S${first + 1}" else "S${first + 1}–S${first + label.sets}"
                first += label.sets
                appendLine(
                    "- ${label.exercise} ($range) : ${ex?.reps ?: 0} rép., ${StrengthParser.tonnageLabel(ex?.tonnageKg ?: 0.0)} → " +
                        groups.joinToString(" + ") { it.label },
                )
            }
            if (programmed) appendLine("Les exercices déclarés remplacent ceux du programme suivi sur la montre.")
            if (declared < sets.size) {
                appendLine(
                    if (programmed) "${sets.size - declared} série(s) du programme non faites écartées (S${declared + 1} et suivantes)."
                    else "${sets.size - declared} série(s) restent non attribuées (S${declared + 1} et suivantes).",
                )
            }
            val unclassified = cleaned.filter { it.muscles.isEmpty() && Muscles.groups(it.exercise) == listOf(MuscleGroup.OTHER) }
            if (unclassified.isNotEmpty()) {
                append("Muscle non reconnu pour ${unclassified.joinToString { it.exercise }} : relance avec muscles précisés.")
            }
        }.trim()
    }
}
