package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.StrengthSessionEntity
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Saisie de la muscu dans l'app, sans passer par le coach : séance complète série par série ([draft], [saveSession],
 * écran « Séance de muscu »), ou ajout d'un exercice ([save]).
 * - Séance COROS de muscu ce jour-là (déjà dans l'historique) : l'exercice est ajouté à ceux déjà déclarés, par
 *   [StrengthLabeler.label], comme au coach.
 * - Sinon : séance locale `manual-<date>-<n>` (la dernière du jour reçoit les exercices suivants), calculée par
 *   [StrengthParser.summarize] ; quand la séance COROS du jour arrive, [StrengthSync.enrich] lui transfère ses
 *   exercices et supprime la séance locale.
 */
class StrengthEntry(private val db: CoachDatabase, private val labeler: StrengthLabeler) {
    data class Entry(
        val date: LocalDate,
        val exercise: String,
        val sets: Int,
        val reps: Int,
        /** 0 : poids du corps. */
        val weightKg: Double,
        val rpe: Double? = null,
    )

    sealed interface Result {
        val text: String

        data class Saved(override val text: String, val labelId: String) : Result
        data class Error(override val text: String) : Result
    }

    /** Erreur de saisie, ou null si l'entrée est valable. */
    fun validate(e: Entry, today: LocalDate = LocalDate.now()): String? = when {
        e.exercise.isBlank() -> "Indique l'exercice."
        e.sets !in 1..MAX_SETS -> "Séries : de 1 à $MAX_SETS."
        e.reps !in 1..100 -> "Répétitions : de 1 à 100."
        e.weightKg !in 0.0..500.0 -> "Charge : de 0 (poids du corps) à 500 kg."
        e.rpe != null && (e.rpe !in RPE_MIN..RPE_MAX || (e.rpe * 2) % 1.0 != 0.0) -> "RPE : de 6 à 10, par demi-point."
        e.date.isAfter(today) -> "Date à venir : saisis la séance une fois faite."
        else -> null
    }

    suspend fun save(e: Entry, today: LocalDate = LocalDate.now()): Result {
        validate(e, today)?.let { return Result.Error(it) }
        val label = StrengthLabel(e.exercise.trim(), e.sets, reps = e.reps, weightKg = e.weightKg, rpe = e.rpe)
        val manual = db.strength().on(e.date.toString()).filter { isManual(it.labelId) }
        val target = corosTarget(e.date)
        if (target != null) {
            // Exercices saisis avant l'arrivée de la séance COROS : repris par elle, comme dans StrengthSync.enrich.
            val extra = manual.flatMap { StrengthParser.labels(it) } + label
            val (text, expected) = labeler.append(e.date, target, extra)
            // Le RPE d'un exercice déjà saisi est gardé par StrengthLabeler.label : comparé sans lui.
            val saved = StrengthParser.labels(db.strength().get(target)).map { it.copy(rpe = null) } == expected.map { it.copy(rpe = null) }
            if (!saved) return Result.Error(text)
            db.strength().upsertReplacing(emptyList(), manual.map { it.labelId })
            return Result.Saved(text, target)
        }
        val id = manual.lastOrNull()?.labelId ?: manualId(e.date, manual.size + 1)
        val labels = StrengthParser.labels(manual.lastOrNull()) + label
        val session = StrengthParser.summarize(placeholder(id, e.date), emptyList(), labels)
        db.strength().upsert(listOf(session))
        return Result.Saved(
            "${label.exercise} : ${e.sets} × ${e.reps} à ${kg(e.weightKg)}" + (e.rpe?.let { ", RPE ${rpeText(it)}" } ?: "") +
                " enregistré pour le ${e.date} (séance saisie dans l'app ; remplacée par la séance COROS du jour quand elle arrive).",
            id,
        )
    }

    /**
     * Série de l'écran de séance : exercice (vide = non nommé), répétitions, charge (0 = poids du corps), RPE. Sans nom,
     * [block] et [zone] gardent ce que la montre dit de l'exercice ([StrengthSet]) : à montrer, jamais à enregistrer.
     */
    @Serializable
    data class Row(
        val exercise: String,
        val reps: Int,
        val weightKg: Double,
        val rpe: Double? = null,
        val block: Int = 0,
        val zone: String = "",
    )

    /**
     * Séance du [date] telle qu'elle est connue, pour l'écran de saisie. [labelId] : séance COROS du jour (null : séance
     * gardée dans l'app). [rows] : exercices déclarés appliqués aux séries de la montre (séance libre : séries non
     * nommées), ou déclarés seulement si COROS ne répond pas. [watch] : faux si les séries de la montre n'ont pas pu
     * être lues.
     */
    data class Draft(val labelId: String?, val rows: List<Row>, val watch: Boolean, val note: String)

    suspend fun draft(date: LocalDate): Draft {
        val manual = db.strength().on(date.toString()).filter { isManual(it.labelId) }
        val manualLabels = manual.flatMap { StrengthParser.labels(it) }
        val target = corosTarget(date)
            ?: return Draft(null, rows(manualLabels), watch = false, note = "Pas de séance COROS pour cette muscu : elle est gardée dans l'app, puis reprise par la séance COROS du jour à son arrivée.")
        val watch = labeler.watchSets(date, target)
        val stored = db.strength().get(target)
        val labels = StrengthParser.labels(stored) + manualLabels
        if (watch == null) {
            return Draft(
                target,
                storedRows(stored) + rows(manualLabels),
                watch = false,
                note = "Séance du ${date.format(DAY)} (copie locale : montre/COROS indisponible), prête à modifier.",
            )
        }
        val applied = StrengthParser.applyLabels(watch, labels).first.map {
            // Exercice nommé : sans numéro ni zone. Une série ajoutée ou retirée le décale sur les séries du voisin, dont il
            // aurait alors le numéro et la zone.
            if (StrengthParser.isGeneric(it.exercise)) Row("", it.reps, it.weightKg, it.rpe, it.block, it.zone)
            else Row(it.exercise, it.reps, it.weightKg, it.rpe)
        }
        return Draft(target, applied, watch = true, note = "Séance COROS du ${date.format(DAY)} : ${watch.size} séries enregistrées par la montre.")
    }

    /**
     * Enregistre toute la séance du [date] telle qu'affichée à l'écran : elle remplace les exercices déjà déclarés.
     * Les séries non nommées en fin de séance COROS restent non attribuées ; ailleurs, chaque série doit être nommée.
     * [startedAt] : début de la séance en salle (ms), voir [corosTarget].
     */
    suspend fun saveSession(date: LocalDate, rows: List<Row>, today: LocalDate = LocalDate.now(), startedAt: Long? = null): Result {
        if (date.isAfter(today)) return Result.Error("Date à venir : saisis la séance une fois faite.")
        val named = rows.dropLastWhile { it.exercise.isBlank() }
        if (named.isEmpty()) return Result.Error("Aucune série nommée à enregistrer.")
        if (named.any { it.exercise.isBlank() }) return Result.Error("Nomme l'exercice de chaque série (seules les dernières peuvent rester sans nom).")
        val labels = labels(named)
        labels.forEach { l -> validate(Entry(date, l.exercise, l.sets, l.reps ?: 0, l.weightKg ?: 0.0, l.rpe), today)?.let { return Result.Error("${l.exercise} : $it") } }
        val manual = db.strength().on(date.toString()).filter { isManual(it.labelId) }
        val target = corosTarget(date, startedAt)
        if (target != null) {
            val text = labeler.label(date, target, labels, keepRpe = false)
            if (StrengthParser.labels(db.strength().get(target)).map { it.copy(muscles = emptyList()) } != labels) return Result.Error(text)
            db.strength().upsertReplacing(emptyList(), manual.map { it.labelId })
            return Result.Saved(text, target)
        }
        val begun = (manual.map { startedAt(it.labelId) } + startedAt).filterNotNull().minOrNull()
        val id = if (startedAt != null) manualId(date, 1, begun) else manual.firstOrNull()?.labelId ?: manualId(date, 1)
        val session = StrengthParser.summarize(placeholder(id, date), emptyList(), labels)
        db.strength().upsertReplacing(listOf(session), manual.map { it.labelId }.filter { it != id })
        return Result.Saved("Séance du ${date.format(DAY)} enregistrée : ${labels.sumOf { it.sets }} séries, ${StrengthParser.tonnageLabel(session.tonnageKg)}.", id)
    }

    /**
     * Séries déjà déclarées le [date] : une séance en salle commencée à [startedAt] (ms) s'enregistre à leur suite,
     * jamais à leur place. Le programme de la montre, lui, n'en fait pas partie : il est remplacé par ce qui a été fait.
     */
    suspend fun declared(date: LocalDate, startedAt: Long): List<Row> {
        val target = corosTarget(date, startedAt)
        return db.strength().on(date.toString())
            .filter { (isManual(it.labelId) || it.labelId == target) && it.labels.isNotBlank() }
            .flatMap { storedRows(it) }
    }

    /**
     * Séance COROS de muscu du jour (historique local) : celle qui a déjà des exercices déclarés (la dernière commencée
     * s'il y en a deux, gainage du matin et salle le soir), sinon la dernière.
     * Finie avant une séance en salle commencée à [startedAt], ou déjà enregistrée ce jour-là (gainage du matin sur la
     * montre), c'en est une autre : elle garde ses exercices.
     */
    private suspend fun corosTarget(date: LocalDate, startedAt: Long? = null): String? {
        val coros = db.metrics().activitiesBetween(date.toString(), date.toString()).filter { StrengthParser.isStrength(it) }
        if (coros.isNotEmpty()) {
            val begun = (db.strength().on(date.toString()).map { startedAt(it.labelId) } + startedAt).filterNotNull().minOrNull()
            val same = coros.filterNot { endedBefore(it, begun) }.sortedBy { it.startEpochSec ?: 0 }
            return (same.lastOrNull { StrengthParser.labels(db.strength().get(it.labelId)).isNotEmpty() } ?: same.lastOrNull())?.labelId
        }
        return db.strength().on(date.toString()).firstOrNull { !isManual(it.labelId) }?.labelId
    }

    /** Séances enregistrées (les plus récentes d'abord), pour accéder rapidement aux séances passées. */
    suspend fun recentSessions(limit: Int = 12): List<StrengthSessionEntity> =
        db.strength().all().sortedByDescending { it.date }.take(limit)

    /** Exercices récents, du plus récent au plus ancien, pour les puces de la saisie. */
    suspend fun recentExercises(today: LocalDate = LocalDate.now(), limit: Int = 6): List<String> =
        db.strength().since(today.minusDays(RECENT_DAYS).toString()).sortedByDescending { it.date }
            .flatMap { StrengthParser.exercises(it).map { ex -> ex.name } }
            .distinct()
            .take(limit)

    /** Tous les exercices connus (historique complet + références), les plus récents d'abord, dédupliqués sans accents. */
    suspend fun knownExercises(): List<String> =
        (db.strength().all().sortedByDescending { it.date }.flatMap { session ->
            StrengthParser.exercises(session).map { it.name } + StrengthParser.labels(session).map { it.exercise }
        } + listOf("Squat", "Soulevé de terre"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { plainText(it) }

    companion object {
        /** Date du message de confirmation : « mardi 1 décembre », comme dans le reste de l'app. */
        private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.FRENCH)

        const val MANUAL_PREFIX = "manual-"
        const val MAX_SETS = 20
        const val RPE_MIN = 6.0
        const val RPE_MAX = 10.0
        private const val RECENT_DAYS = 60L

        fun isManual(labelId: String): Boolean = labelId.startsWith(MANUAL_PREFIX)

        /** Séries consécutives identiques (exercice, répétitions, charge, RPE) regroupées en un exercice déclaré. */
        fun labels(rows: List<Row>): List<StrengthLabel> = rows.fold(mutableListOf<StrengthLabel>()) { acc, r ->
            val label = StrengthLabel(r.exercise.trim(), 1, reps = r.reps, weightKg = r.weightKg, rpe = r.rpe)
            val last = acc.lastOrNull()
            if (last != null && last.copy(sets = 1) == label) acc[acc.lastIndex] = last.copy(sets = last.sets + 1) else acc += label
            acc
        }

        /** Exercices déclarés dépliés en séries (valeurs inconnues : 0 répétition, à compléter). */
        fun rows(labels: List<StrengthLabel>): List<Row> =
            labels.flatMap { l -> List(l.sets.coerceAtLeast(0)) { Row(l.exercise, l.reps ?: 0, l.weightKg ?: 0.0, l.rpe) } }

        /** Séries relues depuis une séance enregistrée en base (séries détaillées si connues, sinon labels). */
        fun storedRows(session: StrengthSessionEntity?): List<Row> {
            if (session == null) return emptyList()
            val fromExercises = StrengthParser.exercises(session).flatMap { ex ->
                StrengthRecords.series(ex).map { s -> Row(ex.name, s.reps, s.kg, s.rpe) }
            }
            return fromExercises.ifEmpty { rows(StrengthParser.labels(session)) }
        }

        /** [startedAt] (ms) : début d'une séance en salle, pour retrouver la séance COROS qui la reprendra ([endedBefore]). */
        fun manualId(date: LocalDate, n: Int, startedAt: Long? = null): String = "$MANUAL_PREFIX$date-$n" + startedAt?.let { "@$it" }.orEmpty()

        /** Début (ms) d'une séance en salle, lu dans son identifiant ; null pour une séance saisie après coup. */
        fun startedAt(labelId: String): Long? = labelId.substringAfter('@', "").toLongOrNull()

        /** Séance COROS finie avant la séance en salle commencée à [startedAt] (gainage du matin sur la montre) : une autre séance. */
        fun endedBefore(activity: ActivityLogEntity, startedAt: Long?): Boolean {
            val end = activity.startEpochSec?.let { (it + (activity.durationSeconds ?: 0)) * 1000 } ?: return false
            return startedAt != null && end < startedAt
        }

        /** Activité fictive : [StrengthParser.summarize] n'en lit que l'identifiant et la date (jamais enregistrée). */
        internal fun placeholder(id: String, date: LocalDate) =
            ActivityLogEntity(labelId = id, date = date.toString(), sport = "Musculation", title = "Saisie dans l'app", sportType = StrengthParser.SPORT_TYPE)

        fun rpeText(rpe: Double): String = if (rpe % 1.0 == 0.0) rpe.toInt().toString() else String.format(Locale.FRENCH, "%.1f", rpe)

        private fun kg(v: Double) = if (v <= 0) "poids du corps" else String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f kg" else "%.1f kg", v)

        /**
         * Séance COROS [coros] arrivée un jour où des séances ont été saisies dans l'app ([manual]) : ses exercices
         * déclarés suivis de ceux des séances saisies (deux blocs identiques saisis restent deux blocs).
         */
        fun merged(coros: List<StrengthLabel>, manual: List<StrengthSessionEntity>): List<StrengthLabel> =
            coros + manual.flatMap { StrengthParser.labels(it) }
    }
}
