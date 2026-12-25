package com.timot.coroscoach.agent

import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosUnavailableException
import androidx.room.withTransaction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt
import java.util.Locale

/**
 * Remplit l'historique local (daily_metrics, activity_log) depuis COROS, sans LLM.
 * Les requêtes santé COROS sont plafonnées à 7 jours : l'historique se reconstruit par fenêtres de 7 j,
 * en sautant les semaines déjà complètes. La semaine en cours, les activités récentes et les prédictions ne sont
 * relues que si le check-in ou la tâche du soir ne l'ont pas fait récemment ([SyncMemo]), sauf synchro forcée (↻).
 */
class DashboardSync(
    private val snapshot: ContextSnapshot,
    private val db: CoachDatabase,
    private val strength: StrengthSync? = null,
    private val memo: SyncMemo = SyncMemo.none(),
    /** Détail COROS des séances (charge, effets, tours) : complété petit à petit, 8 séances au plus par synchro. */
    private val details: ActivityDetailSync? = null,
    /** Version du calcul de la foulée déjà appliquée (réglages) : en retard, les sorties sont relues. */
    private val formVersion: suspend () -> Int = { RunningForm.VERSION },
    private val setFormVersion: suspend (Int) -> Unit = {},
    /** Séances de piscine (SWOLF, distance sans pause) : un appel COROS par séance nouvelle. */
    private val swim: SwimSync? = null,
) {
    private val metricSections = listOf(SnapshotSection.HRV, SnapshotSection.SLEEP, SnapshotSection.RESTING_HR, SnapshotSection.LOAD)

    /**
     * [onProgress] (fait, total) pour l'UI. Semaines et fenêtres d'activités lues en parallèle, [COROS_PARALLEL] appels
     * à la fois au plus. Lectures COROS en échec : ce qui a été lu est gardé, puis [CorosUnavailableException] avec la
     * cause, pour que l'écran l'affiche au lieu de présenter le Suivi comme à jour.
     */
    suspend fun sync(weeks: Int, today: LocalDate = LocalDate.now(), force: Boolean = false, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        val windows = (weeks + 1) / 2
        val total = weeks + windows + (if (strength != null) 1 else 0) + (if (swim != null) 1 else 0) + (if (details != null) 4 else 0) + 2
        val done = AtomicInteger()
        fun step() = onProgress(done.incrementAndGet(), total)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val gate = Semaphore(COROS_PARALLEL)
        suspend fun fetch(section: SnapshotSection, window: DateWindow) = gate.withPermit { snapshot.fetch(section, window) }
        coroutineScope {
            for (k in 0 until weeks) launch {
                syncWeek(k, today, force, failures) { section, window -> fetch(section, window) }
                step()
            }
            for (j in 0 until windows) launch {
                val end = today.minusDays(14L * j)
                val start = end.minusDays(13)
                val recent = j == 0 && (force || !memo.fresh(SyncMemo.Kind.ACTIVITIES))
                if (recent || db.metrics().countActivities(start.toString(), end.toString()) == 0) {
                    runCatchingCancellable { fetch(SnapshotSection.ACTIVITIES, DateWindow(-(14 * j + 13), -14 * j)) }
                        .onFailure { failures += it }
                        .getOrNull()?.let {
                            storeActivities(it)
                            if (j == 0) memo.mark(SyncMemo.Kind.ACTIVITIES)
                        }
                }
                step()
            }
        }
        val since = DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
        strength?.let { s ->
            runCatchingCancellable { s.enrich(since = since) }
            step()
        }
        // Natation sur 26 semaines quelle que soit la période : la progression des étapes se rejoue depuis le début.
        swim?.let { s ->
            runCatchingCancellable { s.enrich(since = today.minusWeeks(26).toString()) }
            step()
        }
        details?.let { d ->
            runCatchingCancellable { d.enrich(since = since) }
            step()
            // Onglet Foulée : 8 semaines de courses, quelle que soit la période affichée.
            runCatchingCancellable {
                if (formVersion() < RunningForm.VERSION) {
                    db.runningForm().clear()
                    setFormVersion(RunningForm.VERSION)
                }
                d.enrichForm(since = today.minusWeeks(RunningForm.HISTORY_WEEKS).toString(), today = today)
            }
            step()
            // Tours gardés (même séance, intensité) des sorties détaillées avant qu'ils ne le soient.
            runCatchingCancellable { d.enrichLaps(since = since, today = today) }
            step()
            // FC max des tours gardés sans elle : 120 jours, quelle que soit la période affichée.
            runCatchingCancellable { d.enrichMaxHr(today = today) }
            step()
        }
        // Prédictions de course du jour (trajectoire vers l'objectif), un appel.
        if (force || !memo.fresh(SyncMemo.Kind.FITNESS)) {
            runCatchingCancellable {
                snapshot.fetch(SnapshotSection.FITNESS)?.let {
                    store(mapOf(SnapshotSection.FITNESS to it), today)
                    memo.mark(SyncMemo.Kind.FITNESS)
                }
            }.onFailure { failures += it }
        }
        step()
        // Un complément : en échec, le Suivi reste à jour (l'erreur est au journal, nouvel essai à la prochaine synchro).
        runCatchingCancellable { syncHistory(today) }
        step()
        failures.firstOrNull()?.let { throw CorosUnavailableException(it.message ?: it.javaClass.simpleName) }
    }

    /** Semaine [k] (0 : la semaine en cours) : santé et charge relues si elle n'est pas complète ou définitive. */
    private suspend fun syncWeek(
        k: Int,
        today: LocalDate,
        force: Boolean,
        failures: MutableCollection<Throwable>,
        fetch: suspend (SnapshotSection, DateWindow) -> String?,
    ) {
        val end = today.minusDays(7L * k)
        val start = end.minusDays(6)
        val incomplete = incompleteDays(start, end)
        val current = k == 0 && (force || !memo.fresh(SyncMemo.Kind.WEEK_METRICS))
        // Semaine passée dont les trous sont définitifs (déjà relue bien après) : pas de nouvelle lecture.
        val settled = k > 0 && incomplete.all { memo.daySettled(it) }
        if (!current && (incomplete.isEmpty() || settled)) return
        val window = DateWindow(-(7 * k + 6), -7 * k)
        val results = coroutineScope {
            metricSections.map { section ->
                async { section to runCatchingCancellable { fetch(section, window) } }
            }.awaitAll()
        }
        results.mapNotNullTo(failures) { (_, result) -> result.exceptionOrNull() }
        val sections = results.mapNotNull { (section, result) -> result.getOrNull()?.let { section to it } }.toMap()
        store(sections)
        // Semaine en cours « à jour » seulement si tout a été lu.
        if (k == 0 && sections.size == metricSections.size) memo.mark(SyncMemo.Kind.WEEK_METRICS)
        if (sections.size == metricSections.size) memo.settle(incompleteDays(start, end), today)
    }

    /** Jours de [start]..[end] sans VFC, sommeil ou charge en base. */
    private suspend fun incompleteDays(start: LocalDate, end: LocalDate): List<LocalDate> {
        val byDate = db.metrics().between(start.toString(), end.toString()).associateBy { it.date }
        return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.filter { day ->
            val m = byDate[day.toString()]
            m == null || m.hrv == null || m.sleepMinutes == null || m.shortLoad == null
        }.toList()
    }

    /**
     * Range les métriques de sections déjà récupérées (check-in du matin : gratuit), prédictions de course comprises, en
     * une transaction : chaque jour est fusionné avec ce qui est en base sans qu'une autre écriture s'intercale.
     */
    suspend fun store(sections: Map<SnapshotSection, String>, today: LocalDate = LocalDate.now()) {
        db.withTransaction {
            MetricsParser.parse(sections).values.forEach { metric ->
                db.metrics().upsert(MetricsParser.merge(db.metrics().get(metric.date), metric))
            }
            sections[SnapshotSection.FITNESS]?.let { FitnessParser.parse(it, today) }?.let { db.predictions().upsert(listOf(it)) }
        }
    }

    /**
     * Forme et charge d'un an ([FitnessHistory]), un appel par semaine au plus : remplit les jours d'avant l'app et ceux où
     * elle n'a rien lu, sans toucher aux valeurs déjà en base. Le jour même vient de la lecture courante, prédictions comprises.
     */
    internal suspend fun syncHistory(today: LocalDate) {
        if (memo.fresh(SyncMemo.Kind.FITNESS_HISTORY)) return
        val from = today.minusDays(FitnessHistory.DAYS)
        val days = FitnessHistory.parse(snapshot.fitnessHistory(from, today.minusDays(1)) ?: return).filter { it.date.isBefore(today) }
        db.withTransaction {
            val fitness = db.predictions().since(from.toString()).associateBy { it.date }
            val load = db.metrics().between(from.toString(), today.toString()).associateBy { it.date }
            db.predictions().upsert(days.mapNotNull { d -> d.fitness?.let { FitnessHistory.fill(fitness[it.date], it) } })
            days.forEach { d -> d.load?.let { FitnessHistory.fill(load[it.date], it) }?.let { db.metrics().upsert(it) } }
        }
        // Réponse illisible : relue à la prochaine synchro, pas dans une semaine.
        if (days.isNotEmpty()) memo.mark(SyncMemo.Kind.FITNESS_HISTORY)
    }

    /** Activités lues dans COROS, renommées d'après leur étiquette (type de séance déclaré au coach). */
    suspend fun storeActivities(text: String) {
        val labels = db.sessionLabels().all().associateBy { it.labelId }
        val activities = MetricsParser.activities(text).map { SessionLabels.apply(it, labels[it.labelId]) }
        if (activities.isNotEmpty()) db.metrics().upsertActivities(activities)
    }
}

/** Calculs du tableau de bord (purs, testables). */
object DashboardStats {
    /** Ordre fixe = ordre des couleurs (la couleur suit le sport, jamais son rang). */
    enum class SportCategory(val label: String) {
        RUN("Course"), BIKE("Vélo"), SWIM("Natation"), STRENGTH("Muscu"), OTHER("Autre");

        /** Course ou vélo : séances clés, tours, intensité. */
        val runOrBike: Boolean get() = this == RUN || this == BIKE
    }

    fun isRunOrBike(sport: String): Boolean = category(sport).runOrBike

    fun category(sport: String): SportCategory {
        val s = sport.lowercase()
        return when {
            "run" in s || "trail" in s -> SportCategory.RUN
            "bike" in s || "cycl" in s || "ride" in s -> SportCategory.BIKE
            "swim" in s -> SportCategory.SWIM
            "strength" in s || "gym" in s || "muscu" in s -> SportCategory.STRENGTH
            else -> SportCategory.OTHER
        }
    }

    /** Le tonnage (muscu) vient des séances détaillées, pas de l'activité : voir [StrengthParser.weekly]. */
    enum class Measure { HOURS, KM, TONNAGE }

    fun value(activity: ActivityLogEntity, measure: Measure): Double = when (measure) {
        Measure.HOURS -> (activity.durationSeconds ?: 0) / 3600.0
        Measure.KM -> activity.distanceKm ?: 0.0
        Measure.TONNAGE -> 0.0
    }

    /** Totaux par semaine (lundi) pour un sport et une mesure, sur les [weeks] dernières semaines. */
    fun weeklyFor(
        activities: List<ActivityLogEntity>,
        category: SportCategory,
        measure: Measure,
        weeks: Int,
        today: LocalDate,
    ): List<Pair<LocalDate, Double>> =
        weeklyVolume(activities.filter { category(it.sport) == category }, weeks, today) { value(it, measure) }
            .map { (start, byCategory) -> start to (byCategory[category] ?: 0.0) }

    /** Semaine en cours vs moyenne des 4 semaines précédentes. */
    fun currentVsAverage(weekly: List<Pair<LocalDate, Double>>): Pair<Double, Double?> {
        val current = weekly.lastOrNull()?.second ?: 0.0
        val previous = weekly.dropLast(1).takeLast(4).map { it.second }
        return current to previous.takeIf { it.isNotEmpty() }?.average()
    }

    /** Distance lisible : mètres sous 10 km pour la natation, sinon km à une décimale. */
    fun distanceLabel(km: Double, swim: Boolean): String =
        if (swim && km < 10) "${"%,d".format(Locale.FRENCH, (km * 1000).roundToInt()).replace(',', ' ')} m" else "${"%.1f".format(Locale.FRENCH, km)} km"

    fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Volume par semaine (lundi) et par catégorie, sur les [weeks] dernières semaines (semaine en cours incluse). */
    fun weeklyVolume(
        activities: List<ActivityLogEntity>,
        weeks: Int,
        today: LocalDate,
        metric: (ActivityLogEntity) -> Double = { (it.durationSeconds ?: 0) / 3600.0 },
    ): List<Pair<LocalDate, Map<SportCategory, Double>>> {
        val current = weekStart(today)
        val starts = (weeks - 1 downTo 0).map { current.minusWeeks(it.toLong()) }
        val grouped = activities.groupBy { runCatching { weekStart(LocalDate.parse(it.date)) }.getOrNull() }
        return starts.map { start ->
            val hours = grouped[start].orEmpty()
                .groupBy { category(it.sport) }
                .mapValues { (_, list) -> list.sumOf(metric) }
            start to SportCategory.entries.associateWith { hours[it] ?: 0.0 }
        }
    }

    data class Tile(val label: String, val value: String, val delta: String?, val deltaGood: Boolean?, val info: String? = null)

    fun hm(minutes: Double): String = Durations.hm(minutes.roundToInt())
}
