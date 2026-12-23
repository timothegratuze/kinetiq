package com.timot.coroscoach.agent

import androidx.room.withTransaction
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.runCatchingCancellable
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Charpente en base : faits lus dans l'historique (volume des 3 dernières semaines, plus longue sortie des 30 jours,
 * allure d'endurance, jours de course, récupération de la dernière course), calcul par [FramePlanner], enregistrement.
 * Après une course qui clôt un bloc, un brouillon prépare la suite (prochaine course A, sinon une base), à adopter
 * depuis Plan.
 */
object FrameFlow {
    data class Facts(
        val baseKm: Double,
        val longestKm: Double?,
        val easyPaceSec: Double,
        val runDays: Int,
        val recoveryUntil: LocalDate?,
        /** Meilleure moyenne de 4 semaines de course sur les 26 dernières ([LoadReference]), ou null. */
        val referenceKm: Double? = null,
    )

    /** Volume de départ minimal : en dessous, la charpente part de 10 km. */
    const val MIN_BASE_KM = 10.0

    /** Allure d'endurance : milieu de la zone facile ([PlanRules.EASY_RATIO] à [LegSwitch.EASY_SLOW_RATIO], 122 à 129 % du temps au km au seuil). */
    const val EASY_RATIO = 1.25
    private const val DEFAULT_EASY_SEC = 360.0

    suspend fun facts(db: CoachDatabase, today: LocalDate): Facts {
        val monday = PlanRules.monday(today)
        val since = minOf(monday.minusWeeks(LoadReference.WEEKS.toLong()), today.minusDays(PaceCalibration.RECENT_DAYS))
        val activities = db.metrics().activitiesBetween(since.toString(), today.toString())
        val runs = activities.filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN && (it.distanceKm ?: 0.0) > 0 }
        fun inRange(date: String, from: LocalDate, until: LocalDate) = date >= from.toString() && date < until.toString()
        val base = runs.filter { inRange(it.date, monday.minusWeeks(3), monday) }.sumOf { it.distanceKm!! } / 3
        val longest = runs.filter { inRange(it.date, today.minusDays(30), today) }.maxOfOrNull { it.distanceKm!! }
        val month = runs.filter { inRange(it.date, today.minusDays(28), today) }
        val runDays = (month.map { it.date }.distinct().size / 4.0).roundToInt().coerceIn(3, 6)
        val races = db.races().all()
        val threshold = PaceCalibration.calibrate(
            races, activities, IntensityMix.threshold(db.predictions().since(today.minusDays(90).toString()), today.toString()), null, today,
        )?.thresholdSec
        val monthPace = month.filter { (it.durationSeconds ?: 0) > 0 }.takeIf { it.isNotEmpty() }?.let { r -> r.sumOf { it.durationSeconds!! } / r.sumOf { it.distanceKm!! } }
        val easy = threshold?.let { it * EASY_RATIO } ?: monthPace ?: DEFAULT_EASY_SEC
        val recovery = races.filter { !it.dismissed && it.priority != RacePriority.C && it.date <= today.toString() && RaceHistory.km(it) != null }
            .maxByOrNull { it.date }?.let(::recoveryUntil)?.takeIf { it.isAfter(today) }
        val reference = LoadReference.compute(LoadReference.weekly(runs.map { it.date to it.distanceKm!! }), today)?.km
        return Facts(base, longest, easy, runDays, recovery, reference)
    }

    /** Allures de référence du jour (course ou test récents, sinon seuil COROS ; Riegel par défaut), recalage compris. */
    suspend fun paces(db: CoachDatabase, today: LocalDate): PaceCalibration.PaceSet? = PaceCalibration.calibrate(
        db.races().all(),
        db.metrics().activitiesBetween(today.minusDays(PaceCalibration.RECENT_DAYS).toString(), today.toString()),
        IntensityMix.threshold(db.predictions().since(today.minusDays(90).toString()), today.toString()),
        null,
        today,
    )?.let { offset(db, it) }

    /** Recalage de la charpente active appliqué aux allures. */
    suspend fun offset(db: CoachDatabase, set: PaceCalibration.PaceSet): PaceCalibration.PaceSet {
        val frame = db.frames().active() ?: return set
        return PaceCalibration.withOffset(set, frame.paceOffsetSec, frame.paceOffsetDate?.let(LocalDate::parse))
    }

    fun recoveryUntil(race: RaceEntity): LocalDate = LocalDate.parse(race.date).plusDays(RecoveryRules.days(RaceHistory.km(race) ?: 10.0).toLong())

    /**
     * Calcule et enregistre une charpente pour [race] (null : base de 4 semaines). Active : elle remplace l'active et
     * les brouillons ; brouillon : il remplace les brouillons.
     */
    suspend fun create(
        db: CoachDatabase,
        race: RaceEntity?,
        runDays: Int?,
        today: LocalDate,
        status: String = FrameStatus.ACTIVE,
        sourceRaceId: Long? = null,
        recoveryUntil: LocalDate? = null,
    ): Pair<PlanFrameEntity, List<FrameWeekEntity>> {
        val (entity, weeks) = plan(db, race, runDays, today, status, sourceRaceId, recoveryUntil)
        return db.withTransaction {
            if (status == FrameStatus.ACTIVE) db.frames().archiveCurrent() else db.frames().archiveDrafts()
            val id = db.frames().insert(entity)
            val stored = weeks.map { it.copy(frameId = id) }
            db.frames().insertWeeks(stored)
            entity.copy(id = id) to stored
        }
    }

    /** Charpente calculée comme par [create], sans rien écrire (aperçu d'une proposition à valider) : identifiants à 0. */
    suspend fun plan(
        db: CoachDatabase,
        race: RaceEntity?,
        runDays: Int?,
        today: LocalDate,
        status: String = FrameStatus.ACTIVE,
        sourceRaceId: Long? = null,
        recoveryUntil: LocalDate? = null,
    ): Pair<PlanFrameEntity, List<FrameWeekEntity>> {
        val f = facts(db, today)
        val frame = FramePlanner.build(
            FramePlanner.Inputs(
                today = today,
                race = race,
                baseKm = max(f.baseKm, MIN_BASE_KM),
                longestKm = f.longestKm,
                easyPaceSec = f.easyPaceSec,
                runDays = runDays ?: f.runDays,
                races = db.races().all(),
                recoveryUntil = recoveryUntil ?: f.recoveryUntil,
                referenceKm = f.referenceKm,
            ),
        )
        val notes = frame.notes + listOfNotNull(
            "Volume récent sous 10 km par semaine : charpente partie de 10 km.".takeIf { f.baseKm < MIN_BASE_KM },
        )
        val entity = PlanFrameEntity(
            raceId = race?.id,
            raceName = race?.name,
            raceDate = race?.date,
            distance = frame.model?.distance?.name,
            startDate = frame.start.toString(),
            status = status,
            runDays = runDays ?: f.runDays,
            baseKm = frame.baseKm,
            peakKm = frame.peakKm,
            notes = notes.joinToString("\n"),
            sourceRaceId = sourceRaceId,
        )
        val weeks = frame.weeks.map { w ->
            FrameWeekEntity(
                frameId = 0,
                weekStart = w.start.toString(),
                phase = w.phase.name,
                deload = w.deload,
                targetKm = w.targetKm,
                longRunMaxMin = w.longRunMaxMin,
                keys = w.keys.joinToString(",") { it.name },
                why = w.why,
                raceNote = w.raceNote,
            )
        }
        return entity to weeks
    }

    /**
     * Après [race], qui clôt un bloc : brouillon de la suite, une fois par course. Prochaine course A, sinon (ou si
     * elle est trop proche pour une charpente) une base de 4 semaines ; récupération de [race] en tête.
     */
    suspend fun afterRace(db: CoachDatabase, race: RaceEntity, today: LocalDate): PlanFrameEntity? {
        if (db.frames().fromRace(race.id) != null) return null
        val next = RaceLabels.nextTarget(db.races().all(), LocalDate.parse(race.date).plusDays(1))
        val recovery = recoveryUntil(race)
        return runCatchingCancellable { create(db, next, null, today, FrameStatus.DRAFT, race.id, recovery).first }
            .recoverCatching { create(db, null, null, today, FrameStatus.DRAFT, race.id, recovery).first }
            .getOrNull()
    }

    /** Écart répété entre le réalisé et la charpente active, et les semaines à venir avant et après adaptation. */
    data class Adaptation(val frame: PlanFrameEntity, val trend: FrameAdapt.Trend, val before: List<FrameWeekEntity>, val after: List<FrameWeekEntity>) {
        /** Constat pour le coach, là où il peut proposer la carte. */
        fun line(): String = "Écart répété (calculé par l'app) : ${FrameAdapt.describe(trend)}."
    }

    /** Adaptation possible aujourd'hui ([FrameAdapt]), sans rien écrire ; null sans charpente active ou sans écart répété, ou pour une hausse pendant un statut en cours. */
    suspend fun adaptation(db: CoachDatabase, today: LocalDate): Adaptation? {
        val frame = db.frames().active() ?: return null
        val weeks = db.frames().weeks(frame.id)
        val done = LoadReference.weekly(
            db.metrics().activitiesBetween(PlanRules.monday(today).minusWeeks(16).toString(), today.toString())
                .filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN && (it.distanceKm ?: 0.0) > 0 }
                .map { it.date to it.distanceKm!! },
        )
        val statuses = db.status().all()
        val trend = FrameAdapt.trend(frame, weeks, done, statuses, today) ?: return null
        if (trend.above && AthleteStatus.active(db.status().current(), today) != null) return null
        val after = FrameAdapt.recompute(frame, weeks, done, trend, statuses, today)
        val changed = after.map { it.weekStart }.toSet()
        return Adaptation(frame, trend, weeks.filter { it.weekStart in changed }, after)
    }

    /** Adaptation validée par l'athlète : volumes des semaines à venir, pic et note de la charpente. */
    suspend fun adapt(db: CoachDatabase, a: Adaptation, today: LocalDate) = db.withTransaction {
        a.after.forEach { db.frames().updateWeek(it) }
        val notes = listOf(FrameAdapt.note(a.trend, today)) + a.frame.notes.lines().filter { it.isNotBlank() && !it.startsWith(FrameAdapt.NOTE) }
        db.frames().updateFrame(
            a.frame.copy(peakKm = db.frames().weeks(a.frame.id).maxOf { it.targetKm }, notes = notes.joinToString("\n"), adaptedOn = today.toString()),
        )
    }

    /** Brouillon adopté : il devient la charpente active. */
    suspend fun adopt(db: CoachDatabase, id: Long) = db.withTransaction {
        db.frames().archiveActive()
        db.frames().setStatus(id, FrameStatus.ACTIVE)
    }
}
