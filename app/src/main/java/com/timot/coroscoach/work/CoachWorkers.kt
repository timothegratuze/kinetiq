package com.timot.coroscoach.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.PeriodicWorkRequest
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.DeepLinks
import com.timot.coroscoach.R
import com.timot.coroscoach.agent.AgendaConflict
import com.timot.coroscoach.agent.AgendaRules
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.BlockReview
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DebriefAdvice
import com.timot.coroscoach.agent.GymRest
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.MissedSession
import com.timot.coroscoach.agent.Taper
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.Prompts
import com.timot.coroscoach.data.ExportWriter
import com.timot.coroscoach.data.PrivateExports
import com.timot.coroscoach.data.Retention
import com.timot.coroscoach.data.SecretUnavailableException
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.db.WeekKind
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.MorningWeather
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tour d'agent automatique (bilan hebdo) puis notification. Le check-in matinal est dans CheckInWorkers.kt. */
abstract class CoachRunWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    abstract val mode: AgentMode
    abstract val trigger: String
    abstract val notificationTitle: String

    /** Vrai quand l'athlète a lancé lui-même la tâche (bouton) : ce n'est pas un envoi automatique. */
    protected open val userInitiated: Boolean get() = false

    /** Bilan reporté d'un jour par le plafond de jetons : le reste de la tâche a déjà été fait à son heure. */
    protected val postponed: Boolean get() = inputData.getBoolean(KEY_POSTPONED, false)

    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, notificationTitle)
        val container = (applicationContext as CoachApp).container
        val ready = try {
            // Tâche planifiée : il faut aussi que les analyses automatiques soient activées (« Données envoyées »).
            container.isReady(background = !userInitiated)
        } catch (e: SecretUnavailableException) {
            // Keystore indisponible : nouvel essai, pas « clé manquante ».
            return log.error(e, runAttemptCount, MAX_ATTEMPTS - 1)
        }
        if (!ready && !userInitiated && container.pausedByCap()) {
            WorkScheduler.tomorrow(applicationContext, mode, container.now())
            Notifier.showPostponed(applicationContext, notificationTitle)
            return log.skipped("plafond de jetons du jour atteint, reporté à demain")
        }
        if (!ready) return log.skipped("clé API, accord « Données envoyées » ou COROS manquant")
        return try {
            val conversationId = container.runner.newConversation(mode, trigger, hiddenTrigger = true)
            container.runner.run(conversationId, automatic = !userInitiated)
            val reply = container.runner.visibleReply(conversationId)
            if (reply != null) {
                runCatchingCancellable { onReply(conversationId) }
                Notifier.show(applicationContext, conversationId, notificationTitle, Notifier.summaryLine(reply).take(140), reply.take(600))
                log.ok("notification envoyée")
            } else {
                val reason = container.runner.lastError(conversationId) ?: "aucune réponse du coach"
                container.runner.discardIfEmpty(conversationId)
                // Nouvel essai (délai croissant) ; au dernier, l'athlète est prévenu au lieu d'un silence.
                if (runAttemptCount + 1 >= MAX_ATTEMPTS) Notifier.showFailure(applicationContext, notificationTitle, reason)
                log.error(IllegalStateException(reason), runAttemptCount, MAX_ATTEMPTS - 1)
            }
        } catch (e: Exception) {
            log.error(e, runAttemptCount)
        }
    }

    /** Réponse obtenue, juste avant la notification. */
    protected open suspend fun onReply(conversationId: Long) {}

    companion object {
        const val KEY_POSTPONED = "postponed"
    }
}

/** Essais d'un tour automatique avant d'abandonner (le premier compris). */
private const val MAX_ATTEMPTS = 3

/** Tâche hebdomadaire unique : export JSON (sur option), purge des anciens résultats d'outils et rétention, bilan du coach (sur option). */
class WeeklyReviewWorker(context: Context, params: WorkerParameters) : CoachRunWorker(context, params) {
    override val mode = AgentMode.WEEKLY
    override val trigger = Prompts.WEEKLY_TRIGGER
    override val notificationTitle = "Bilan de la semaine"

    override suspend fun doWork(): Result {
        val container = (applicationContext as CoachApp).container
        val s = container.settings.current()
        // Report d'un bilan : un second export évincerait un des exports conservés.
        if (!postponed) {
            // Après l'export, et seulement s'il a réussi : la sauvegarde de la semaine contient ce qui va être purgé.
            val saved = !s.autoExportEnabled || AutoExportWorker.export(applicationContext) == Result.success()
            if (saved) {
                runCatchingCancellable { container.db.messages().shrinkToolResults(System.currentTimeMillis() - OLD_TOOL_RESULTS_MS) }
                runCatchingCancellable { Retention.purge(container.db, s.retentionMonths) }
            }
        }
        if (!s.weeklyEnabled) return Result.success()
        // Bilan déjà fait avec le brief du dimanche : ni second appel ni seconde notification.
        if (!manual && runCatchingCancellable { SundayFlow.reviewed(container.db, container.today()) }.getOrDefault(false)) {
            return RunTracker(applicationContext, notificationTitle).skipped("fait avec le brief de la semaine")
        }
        return super.doWork()
    }

    /** Bilan programmé (brief du dimanche en échec, ou fait avant lui) : rattaché à la semaine à relire, joint au brief. */
    override suspend fun onReply(conversationId: Long) {
        if (manual) return
        val container = (applicationContext as CoachApp).container
        SundayFlow.link(container.db, SundayFlow.targetStart(container.today()), conversationId)
    }

    private val manual get() = inputData.getBoolean(KEY_MANUAL, false)
    override val userInitiated: Boolean get() = manual

    companion object {
        /** Lancé à la main (bouton de test) : fait même si le brief l'a déjà fait, et rattaché à rien. */
        const val KEY_MANUAL = "manual"

        /** Résultats d'outils de plus de 30 jours raccourcis (le LLM ne les reçoit déjà plus qu'abrégés). */
        private const val OLD_TOOL_RESULTS_MS = 30 * 24 * 3_600_000L
    }
}

/**
 * Bilan du mois écoulé, au début du mois ; replanifie le mois suivant (tâche ponctuelle, un nom par mois). Sauté quand un
 * bilan de fin de bloc vient d'être fait ou arrive ces jours-ci ([BlockReview.coversMonth]).
 */
class MonthlyReviewWorker(context: Context, params: WorkerParameters) : CoachRunWorker(context, params) {
    override val mode = AgentMode.MONTHLY
    override val trigger = Prompts.MONTHLY_TRIGGER
    override val notificationTitle = "Bilan du mois"

    override suspend fun doWork(): Result {
        val scheduled = WorkScheduler.MONTHLY in tags
        val container = (applicationContext as CoachApp).container
        // Réglage coupé entre le report et son exécution.
        if (postponed && !container.settings.current().monthlyEnabled) return RunTracker(applicationContext, notificationTitle).skipped("bilan du mois désactivé")
        val covered = (scheduled || postponed) && runCatchingCancellable { coveredByBlock(container) }.getOrDefault(false)
        val result = if (covered) RunTracker(applicationContext, notificationTitle).skipped("remplacé par le bilan de fin de bloc") else super.doWork()
        // Lancé à la main (bouton de test) : la planification mensuelle n'est pas touchée.
        if (scheduled) {
            runCatchingCancellable { WorkScheduler.scheduleMonthly(applicationContext, (applicationContext as CoachApp).container.settings.current(), after = LocalDateTime.now().plusHours(1)) }
        }
        return result
    }

    /** Les bilans de bloc suivent le réglage des courses (tâche du soir) : coupés, le bilan du mois reste. */
    private suspend fun coveredByBlock(container: AppContainer): Boolean {
        val s = container.settings.current()
        return s.eveningEnabled && s.racePrepEnabled && BlockReview.coversMonth(container.db.races().all(), container.today())
    }
}

/** Export JSON (sans LLM ni réseau) : chaque semaine avec le bilan, ou tout de suite (bouton de test). */
class AutoExportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = export(applicationContext, runAttemptCount)

    companion object {
        const val TASK = "Export hebdo"
        const val KEEP = 8

        suspend fun export(context: Context, attempt: Int = 0): Result {
            val log = RunTracker(context, TASK)
            val container = (context.applicationContext as CoachApp).container
            return try {
                val text = container.backup.export(container.settings.current().autoExportConversations)
                // Données de santé : gardées dans l'app, une copie s'enregistre à la demande (Réglages → Sauvegarde).
                PrivateExports.write(context, ExportWriter.fileName(), text)
                val kept = PrivateExports.prune(context, ExportWriter.PREFIX, KEEP, ".json")
                log.ok("dans l'app (${text.length / 1024} Ko) — $kept export(s) conservé(s)")
            } catch (e: Exception) {
                // Avant l'arrêt demandé par le système (annulation), pas de fausse alerte : RunTracker le relance.
                if (e !is kotlinx.coroutines.CancellationException) Notifier.showExportFailure(context, com.timot.coroscoach.data.TechLog.redact(e.message ?: e.javaClass.simpleName))
                log.error(e, attempt)
            }
        }
    }
}

object WorkScheduler {
    private const val CHECKIN = "morning_checkin"
    private const val WEEKLY = "weekly_review"
    private const val ACTIVITY_WATCH = "activity_watch_daily"
    private const val PLANNING = "sunday_planning"

    /** Anciennes tâches (surveillance toutes les 30 min, 19 h, export séparé, widget toutes les 4 h) : annulées. */
    private const val LEGACY_ACTIVITY_WATCH = "activity_watch"
    private const val LEGACY_WIDGET = "widget_refresh"
    private const val RACE_PREP = "race_prep"
    const val MONTHLY = "monthly_review"
    private const val AUTO_EXPORT = "auto_export"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * [replace] = true après un changement de réglages (recalcule l'heure de déclenchement) ;
     * [force] : tâches à recaler seules (les autres sont conservées telles quelles).
     */
    fun apply(context: Context, settings: Settings, replace: Boolean, force: Set<String> = emptySet()) {
        val wm = WorkManager.getInstance(context)
        val now = ZonedDateTime.now()
        val targets = targets(settings)

        /**
         * Tâche à recaler : mise à jour sur place (jamais annulée, même en cours d'exécution) avec un prochain passage
         * fixé à l'heure locale réglée ; sinon conservée telle quelle.
         */
        fun enqueue(name: String, builder: PeriodicWorkRequest.Builder) {
            val (time, day) = targets.getValue(name)
            val next = nextRun(now, time, day)
            val update = replace || name in force
            builder.setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS).setConstraints(network)
            if (update) builder.setNextScheduleTimeOverride(next.toInstant().toEpochMilli())
            val policy = if (update) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
            wm.enqueueUniquePeriodicWork(name, policy, builder.build())
        }

        if (settings.checkInEnabled) {
            // COROS en panne : nouvel essai 10 puis 20 min plus tard (le défaut, 30 s, retomberait sur la panne).
            enqueue(CHECKIN, PeriodicWorkRequestBuilder<MorningCheckInWorker>(1, TimeUnit.DAYS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES))
        } else {
            wm.cancelUniqueWork(CHECKIN)
        }

        // Tâche du soir unique : séances (RPE), courses et briefing J-2, agenda et météo du lendemain, widget.
        if (settings.debriefEnabled || settings.eveningEnabled) {
            enqueue(ACTIVITY_WATCH, PeriodicWorkRequestBuilder<ActivityWatchWorker>(1, TimeUnit.DAYS))
        } else {
            wm.cancelUniqueWork(ACTIVITY_WATCH)
        }
        wm.cancelUniqueWork(LEGACY_ACTIVITY_WATCH)
        wm.cancelUniqueWork(AUTO_EXPORT)
        wm.cancelUniqueWork(RACE_PREP)
        wm.cancelUniqueWork(LEGACY_WIDGET)

        if (replace || !settings.monthlyEnabled) wm.cancelAllWorkByTag(MONTHLY)
        if (settings.monthlyEnabled) scheduleMonthly(context, settings)

        // Brief de la semaine, le dimanche à l'heure réglée.
        if (settings.planningEnabled) {
            enqueue(PLANNING, PeriodicWorkRequestBuilder<SundayPlanningWorker>(7, TimeUnit.DAYS))
        } else {
            wm.cancelUniqueWork(PLANNING)
        }

        // Tâche hebdomadaire unique : export, purge, bilan.
        if (settings.weeklyEnabled || settings.autoExportEnabled) {
            // Bilan en échec (quota, réseau) : nouvel essai 10 puis 20 min plus tard.
            enqueue(WEEKLY, PeriodicWorkRequestBuilder<WeeklyReviewWorker>(7, TimeUnit.DAYS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES))
        } else {
            wm.cancelUniqueWork(WEEKLY)
        }
    }

    /**
     * Heure locale réglée de chaque tâche (jour de la semaine pour les hebdomadaires). Heures bornées : une valeur hors
     * plage (sauvegarde ancienne ou abîmée) ne fait pas planter la planification.
     */
    internal fun targets(settings: Settings): Map<String, Pair<LocalTime, DayOfWeek?>> = buildMap {
        if (settings.checkInEnabled) put(CHECKIN, LocalTime.of(settings.checkInHour.coerceIn(0, 23), settings.checkInMinute.coerceIn(0, 59)) to null)
        if (settings.debriefEnabled || settings.eveningEnabled) put(ACTIVITY_WATCH, LocalTime.of(settings.debriefHour.coerceIn(0, 23), 0) to null)
        if (settings.weeklyEnabled || settings.autoExportEnabled) put(WEEKLY, LocalTime.of(settings.weeklyHour.coerceIn(0, 23), 0) to DayOfWeek.of(settings.weeklyDay.coerceIn(1, 7)))
        if (settings.planningEnabled) put(PLANNING, LocalTime.of(settings.planningHour.coerceIn(0, 23), 0) to DayOfWeek.SUNDAY)
    }

    /**
     * Prochain passage à [time] (heure locale), le jour [day] pour une tâche hebdomadaire. Calcul en ZonedDateTime :
     * le délai reste juste quand un changement d'heure tombe entre maintenant et le déclenchement.
     */
    internal fun nextRun(now: ZonedDateTime, time: LocalTime, day: DayOfWeek? = null): ZonedDateTime {
        var next = now.with(time)
        if (day != null) next = next.with(TemporalAdjusters.nextOrSame(day)).with(time)
        if (!next.isAfter(now)) next = if (day != null) next.plusWeeks(1) else next.plusDays(1)
        return next
    }

    /**
     * Vrai si un déclenchement prévu à [scheduled] (heure locale du téléphone) s'écarte de plus de
     * [toleranceMin] de l'heure réglée : changement d'heure, voyage, horloge modifiée.
     */
    internal fun drifted(scheduled: LocalDateTime, target: LocalTime, day: DayOfWeek?, toleranceMin: Long = 10): Boolean {
        val diff = Math.floorMod(Duration.between(target, scheduled.toLocalTime()).toMinutes(), 24 * 60L)
        val off = minOf(diff, 24 * 60L - diff)
        return off > toleranceMin || (day != null && off <= toleranceMin && scheduled.dayOfWeek != day)
    }

    /**
     * Les tâches quotidiennes sont des cycles de 24 h (7 j pour les hebdomadaires) : ils suivent le temps absolu
     * et se décalent d'une heure au changement d'heure ou en voyage. Recale les tâches en attente dont le
     * prochain déclenchement ne tombe plus à l'heure locale réglée ; une tâche en cours ou en retard n'est
     * jamais touchée.
     */
    suspend fun realign(context: Context, settings: Settings): Set<String> {
        val wm = WorkManager.getInstance(context)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val stale = targets(settings).filter { (name, target) ->
            val info = wm.getWorkInfosForUniqueWorkFlow(name).first().singleOrNull() ?: return@filter false
            val next = info.nextScheduleTimeMillis
            info.state == WorkInfo.State.ENQUEUED && next != Long.MAX_VALUE && next > now + 10 * 60_000L &&
                drifted(LocalDateTime.ofInstant(Instant.ofEpochMilli(next), zone), target.first, target.second)
        }.keys
        if (stale.isNotEmpty()) apply(context, settings, replace = false, force = stale)
        // Bilan mensuel (tâche ponctuelle, délai absolu) : replanifié s'il ne tombe plus le jour et à l'heure attendus.
        // Jamais un bilan déjà en nouvel essai (runAttemptCount > 0), ni un déclenchement trop proche.
        if (settings.monthlyEnabled) {
            val expected = nextMonthly(LocalDateTime.now(), settings.weeklyHour, reviewDays(settings)).atZone(zone).toInstant().toEpochMilli()
            val monthlyStale = wm.getWorkInfosByTagFlow(MONTHLY).first().any { info ->
                info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 0 &&
                    info.nextScheduleTimeMillis in (now + 24 * 3_600_000L)..<Long.MAX_VALUE &&
                    kotlin.math.abs(info.nextScheduleTimeMillis - expected) > 10 * 60_000L
            }
            if (monthlyStale) {
                wm.cancelAllWorkByTag(MONTHLY)
                scheduleMonthly(context, settings)
                return stale + MONTHLY
            }
        }
        return stale
    }

    /** Jours qui ont déjà leur discussion automatique : bilan hebdo, et dimanche pour le brief de la semaine. */
    internal fun reviewDays(settings: Settings): Set<DayOfWeek> = buildSet {
        if (settings.weeklyEnabled) add(DayOfWeek.of(settings.weeklyDay.coerceIn(1, 7)))
        if (settings.planningEnabled) add(DayOfWeek.SUNDAY)
    }

    /**
     * Prochain bilan du mois à l'heure du bilan hebdo, strictement après [after] : le 1er, ou le premier jour suivant sans
     * autre bilan ([busy], deux jours au plus : le 3 au plus tard, le bilan porte encore sur le mois civil écoulé).
     */
    internal fun nextMonthly(after: LocalDateTime, hour: Int, busy: Set<DayOfWeek> = emptySet()): LocalDateTime {
        fun of(month: LocalDateTime): LocalDateTime {
            val first = month.withDayOfMonth(1).withHour(hour.coerceIn(0, 23)).withMinute(0).withSecond(0).withNano(0)
            return (0L..2L).map(first::plusDays).firstOrNull { it.dayOfWeek !in busy } ?: first
        }
        return of(after).takeIf { it.isAfter(after) } ?: of(after.withDayOfMonth(1).plusMonths(1))
    }

    /**
     * Bilan mensuel : tâche ponctuelle nommée par mois (« monthly_review_2026-11 »), pour que le bilan en cours
     * puisse planifier le suivant sans s'annuler lui-même.
     */
    fun scheduleMonthly(context: Context, settings: Settings, after: LocalDateTime = LocalDateTime.now()) {
        val now = ZonedDateTime.now()
        val next = nextMonthly(maxOf(after, now.toLocalDateTime()), settings.weeklyHour, reviewDays(settings))
        val request = OneTimeWorkRequestBuilder<MonthlyReviewWorker>()
            .setInitialDelay(Duration.between(now, next.atZone(now.zone)).toMillis(), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .setConstraints(network)
            .addTag(MONTHLY)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("${MONTHLY}_${next.toLocalDate().withDayOfMonth(1).toString().take(7)}", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Bilan empêché par le plafond de jetons du jour : refait le lendemain matin, comme analyse automatique. Un nom par
     * jour : un report peut se reporter lui-même. Sans l'étiquette [MONTHLY], il ne touche pas à la planification du mois.
     */
    fun tomorrow(context: Context, mode: AgentMode, now: LocalDateTime) {
        val at = now.toLocalDate().plusDays(1).atTime(POSTPONED_HOUR, 0)
        val request = (if (mode == AgentMode.MONTHLY) OneTimeWorkRequestBuilder<MonthlyReviewWorker>() else OneTimeWorkRequestBuilder<WeeklyReviewWorker>())
            .setInputData(workDataOf(CoachRunWorker.KEY_POSTPONED to true))
            .setInitialDelay(Duration.between(now, at).toMillis(), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(tomorrowName(mode, at.toLocalDate()), ExistingWorkPolicy.KEEP, request)
    }

    internal fun tomorrowName(mode: AgentMode, day: LocalDate) = "postponed_${mode.kind}_$day"

    const val POSTPONED_HOUR = 9

    fun runNowName(mode: AgentMode) = "run_now_${mode.kind}"

    /**
     * Déclenchement immédiat (bouton de test). Ignoré si un tour du même type est déjà en cours. [anyTime] faux (ressenti
     * enregistré dans le journal) : pas d'avis du check-in si la séance du jour est faite ou le soir.
     */
    fun runNow(context: Context, mode: AgentMode, anyTime: Boolean = true) {
        val request = when (mode) {
            AgentMode.WEEKLY -> OneTimeWorkRequestBuilder<WeeklyReviewWorker>().setInputData(workDataOf(WeeklyReviewWorker.KEY_MANUAL to true))
            AgentMode.MONTHLY -> OneTimeWorkRequestBuilder<MonthlyReviewWorker>()
            else -> OneTimeWorkRequestBuilder<MorningCheckInWorker>().setInputData(workDataOf(MorningCheckInWorker.KEY_MANUAL to true, MorningCheckInWorker.KEY_ANY_TIME to anyTime))
        }.setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(runNowName(mode), ExistingWorkPolicy.KEEP, request)
    }
}

object Notifier {
    /** Messages du coach et rappels : l'identifiant d'origine, dont l'athlète a pu régler le son. */
    const val CHANNEL = "coach"

    /** Pannes et connexions à rétablir ; tâche en cours (sans son). */
    const val CHANNEL_PROBLEMS = "problems"
    const val CHANNEL_PROGRESS = "progress"

    /** Fin de repos à la salle : son et vibration, réglables à part. */
    const val CHANNEL_REST = "rest"
    const val EXTRA_CONVERSATION = "conversation_id"
    const val EXTRA_OPEN_JOURNAL = "open_journal"

    /** Une seule notification de check-in par jour : question, puis résultat au même emplacement. */
    const val CHECKIN_ID = 1001
    const val CHECKIN_PROGRESS_ID = 1002
    const val DEBRIEF_PROGRESS_ID = 1003
    const val EXTRA_DEBRIEF = "debrief_label_id"
    const val EXTRA_OPEN_RACES = "open_races"
    const val DEEP_PROGRESS_ID = 1006
    const val AGENDA_ID = 1007
    const val FAILURE_ID = 1008
    const val COROS_DISCONNECTED_ID = 1009
    const val WEEK_BRIEF_ID = 1010

    /** Commutation jambes proposée le soir (celle du matin prend la place du check-in). */
    const val LEG_SWITCH_ID = 1011
    const val EXPORT_FAILURE_ID = 1012

    /** Séance en salle : compte à rebours du repos (sans son), puis fin du repos. */
    const val GYM_REST_ID = 1013
    const val GYM_REST_OVER_ID = 1014
    const val GYM_IDLE_ID = 1015
    const val AI_PAUSED_ID = 1050
    const val EXTRA_OPEN_WEEK = "open_week"
    const val EXTRA_OPEN_SETTINGS = "open_settings"
    const val EXTRA_AGENDA_DRAFT = "agenda_draft"
    const val EXTRA_OPEN_STRENGTH_DATE = "open_strength_date"
    const val EXTRA_OPEN_GYM = "open_gym"

    /*
     * Identifiants en plages disjointes (notification et PendingIntent) : fixes 1001-1009, séances 100 000+,
     * rappels de course 200 000+, discussions 1 000 000+. Deux notifications ne s'écrasent plus et un tap ouvre
     * toujours le bon écran (des PendingIntent de même code partageraient leurs extras).
     */
    private const val DEBRIEF_BASE = 100_000
    private const val RACE_BASE = 200_000
    private const val CONVERSATION_BASE = 1_000_000

    /** Une notification par séance : question RPE, puis débrief au même emplacement. */
    fun debriefId(labelId: String): Int = DEBRIEF_BASE + (labelId.hashCode() and 0xFFFF)

    fun conversationNotificationId(conversationId: Long): Int = CONVERSATION_BASE + (conversationId % 1_000_000_000L).toInt()

    fun raceReminderId(raceId: Long): Int = RACE_BASE + (raceId % 100_000L).toInt()

    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.channel_coach),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = context.getString(R.string.channel_coach_desc) }
        val problems = NotificationChannel(CHANNEL_PROBLEMS, context.getString(R.string.channel_problems), NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = context.getString(R.string.channel_problems_desc) }
        val progress = NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW)
            .apply { description = context.getString(R.string.channel_progress_desc) }
        val rest = NotificationChannel(CHANNEL_REST, context.getString(R.string.channel_rest), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.channel_rest_desc)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(channel, problems, progress, rest))
    }

    /** Repos en cours à la salle : compte à rebours tenu par le système, visible écran verrouillé. */
    fun showRest(context: Context, session: GymSession, rest: GymRest) {
        val next = GymFlow.nextLine(session) ?: return
        NotificationManagerCompat.from(context).cancel(GYM_REST_OVER_ID)
        val open = activityIntent(context, DeepLinks.intent(context).putExtra(EXTRA_OPEN_GYM, true), GYM_REST_ID)
        fun countdown(b: NotificationCompat.Builder) = b.setOngoing(true).setAutoCancel(false).setSilent(true)
            .setShowWhen(true).setWhen(rest.endsAt).setUsesChronometer(true).setChronometerCountDown(true)
        val builder = countdown(base(context, "Repos", "Ensuite : $next", "Ensuite : $next", open, CHANNEL_PROGRESS))
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .addAction(0, "+30 s", GymFlow.broadcast(context, GymReceiver.ACTION_MORE, GYM_REST_ID + 20))
            .addAction(0, "Passer", GymFlow.broadcast(context, GymReceiver.ACTION_SKIP, GYM_REST_ID + 21))
        post(context, GYM_REST_ID, builder, countdown(gymPublic(context, "Repos", CHANNEL_PROGRESS)).build())
    }

    /** Fin du repos : la série suivante, à noter d'un bouton sans déverrouiller. */
    fun showRestOver(context: Context, session: GymSession) {
        NotificationManagerCompat.from(context).cancel(GYM_REST_ID)
        val next = GymFlow.nextLine(session) ?: return
        val open = activityIntent(context, DeepLinks.intent(context).putExtra(EXTRA_OPEN_GYM, true), GYM_REST_OVER_ID)
        val builder = base(context, "Repos terminé", next, next, open, CHANNEL_REST)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setTimeoutAfter(REST_OVER_TIMEOUT_MS)
        session.exercise?.takeIf { it.next != null }
            ?.let { builder.addAction(0, "Série faite", GymFlow.broadcast(context, GymReceiver.ACTION_DONE, GYM_REST_OVER_ID + 20, announced = it)) }
        post(context, GYM_REST_OVER_ID, builder, gymPublic(context, "Repos terminé", CHANNEL_REST).build())
    }

    /** Séance laissée là sans être enregistrée : ses séries ne comptent encore nulle part. */
    fun showGymIdle(context: Context, session: GymSession) {
        val title = "Séance pas encore enregistrée"
        val text = "${session.title} : ${session.progress}. Touche pour l'enregistrer."
        val open = activityIntent(context, DeepLinks.intent(context).putExtra(EXTRA_OPEN_GYM, true), GYM_IDLE_ID)
        post(context, GYM_IDLE_ID, base(context, title, text, text, open), gymPublic(context, title, CHANNEL).build())
    }

    fun cancelGymIdle(context: Context) = NotificationManagerCompat.from(context).cancel(GYM_IDLE_ID)

    fun cancelRest(context: Context) = NotificationManagerCompat.from(context).cancel(GYM_REST_ID)

    fun cancelGym(context: Context) {
        cancelRest(context)
        NotificationManagerCompat.from(context).cancel(GYM_REST_OVER_ID)
    }

    /** Séance déjà notée : sa question disparaît. */
    fun cancelDebrief(context: Context, labelId: String) = NotificationManagerCompat.from(context).cancel(debriefId(labelId))

    /** Fin de repos restée sans réponse : elle ne dit plus rien d'utile après 10 min. */
    private const val REST_OVER_TIMEOUT_MS = 10 * 60_000L

    /** Écran verrouillé qui masque les contenus sensibles : le minuteur, sans exercice ni charge. */
    private fun gymPublic(context: Context, title: String, channel: String) =
        NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_stat_coach).setContentTitle(title).setContentText("Séance en salle")

    fun show(
        context: Context,
        conversationId: Long,
        title: String,
        text: String,
        bigText: String,
        notificationId: Int = conversationNotificationId(conversationId),
        subText: String? = null,
    ) {
        val intent = DeepLinks.intent(context).putExtra(EXTRA_CONVERSATION, conversationId)
        // Réponse du coach en Markdown : texte simple, coupé à la hauteur affichée (base).
        val big = NotificationText.plain(bigText)
        post(context, notificationId, base(context, title, text, big, activityIntent(context, intent, conversationNotificationId(conversationId))).setSubText(subText))
    }

    /** Ligne de résumé d'une réponse du coach (sa première ligne, sans Markdown) : texte court de la notification. */
    fun summaryLine(reply: String): String =
        reply.lineSequence().map { it.trim().trim('*', '#', ' ') }.firstOrNull { it.isNotBlank() } ?: reply

    /**
     * Dimanche, une notification en deux parties : bilan de la semaine écoulée ([review], réponse du coach) puis brief
     * de la suivante (cibles, agenda relevé). Un tap ouvre « Semaine prochaine », trois raccourcis notent le type de
     * semaine. Sans envoi, le brief part tel quel à 22 h, bilan joint. [recovery] : annonce d'une semaine de récup.
     */
    fun showWeekBrief(context: Context, week: FrameWeekEntity, review: String? = null, alert: String? = null, recovery: String? = null) {
        val start = java.time.LocalDate.parse(week.weekStart).format(java.time.format.DateTimeFormatter.ofPattern("d/MM"))
        val name = if (week.deload) "semaine de récup" else "semaine"
        val title = if (review != null) "Bilan et $name du $start à relire avant l'envoi" else "${name.replaceFirstChar(Char::uppercase)} du $start : à relire avant l'envoi"
        val targets = com.timot.coroscoach.agent.FrameText.line(week, withReason = false)
        val text = review?.let(::summaryLine)?.take(140) ?: targets
        val big = buildString {
            recovery?.let { appendLine(it) }
            review?.let { appendLine("Semaine écoulée : ${summaryLine(it)}") }
            appendLine(if (review != null) "Semaine du $start : $targets" else targets)
            alert?.let { appendLine(it) }
            com.timot.coroscoach.agent.FrameText.kindLabel(week.weekKind)?.let { appendLine("Noté : $it.") }
            week.agendaSummary?.takeIf { it.isNotBlank() }?.let { appendLine("Agenda : " + it.lines().joinToString(" ; ")) }
            if (review != null) appendLine("Le bilan complet est dans l'app et part au coach avec le brief.")
            append("Relis et modifie, puis envoie au coach. Sans envoi, le brief part tel quel à 22 h.")
        }
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_WEEK, true)
        val builder = base(context, title, text, big, activityIntent(context, open, WEEK_BRIEF_ID))
            .addAction(0, "Normale", weekKindIntent(context, week.weekStart, WeekKind.NORMAL, WEEK_BRIEF_ID + 1))
            .addAction(0, "Chargée", weekKindIntent(context, week.weekStart, WeekKind.BUSY, WEEK_BRIEF_ID + 2))
            .addAction(0, "Vacances", weekKindIntent(context, week.weekStart, WeekKind.HOLIDAY, WEEK_BRIEF_ID + 3))
        post(context, WEEK_BRIEF_ID, builder)
    }

    private fun weekKindIntent(context: Context, weekStart: String, kind: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, WeekKindReceiver::class.java)
                .setAction(WeekKindReceiver.ACTION)
                .putExtra(WeekKindReceiver.EXTRA_KIND, kind)
                .putExtra(WeekKindReceiver.EXTRA_WEEK, weekStart),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Séance clé allégée par règles au check-in : « Appliquer » la crée dans COROS, « Garder la séance » la refuse. */
    fun showAdjust(context: Context, conversationId: Long, actionId: Long, session: String, signal: String) {
        val title = "Séance allégée proposée : $session"
        val text = "$signal : travail −25 %, sans IA."
        val big = "$text\n« Appliquer » crée la séance allégée dans COROS (supprime ensuite l'ancienne dans l'app COROS). « Garder la séance » ne change rien."
        val open = DeepLinks.intent(context).putExtra(EXTRA_CONVERSATION, conversationId)
        val builder = base(context, title, text, big, activityIntent(context, open, CHECKIN_ID))
            .addAction(0, "Appliquer", adjustIntent(context, actionId, apply = true, requestCode = CHECKIN_ID + 20))
            .addAction(0, "Garder la séance", adjustIntent(context, actionId, apply = false, requestCode = CHECKIN_ID + 21))
        post(context, CHECKIN_ID, builder)
    }

    /**
     * Séance clé sur des jambes chargées ([LegSwitchFlow]) : écriture unique (déplacement, footing) → « Appliquer » et
     * « Garder la séance » ; échange (deux écritures) → la carte, à valider dans l'app. [id] : emplacement (check-in du
     * matin, ou [LEG_SWITCH_ID] le soir).
     */
    fun showLegSwitch(context: Context, proposed: LegSwitchFlow.Result.Proposed, id: Int = LEG_SWITCH_ID) {
        val title = "Jambes chargées : « ${proposed.session} »"
        val text = proposed.text.removePrefix("« ${proposed.session} » ").replaceFirstChar(Char::uppercase)
        val action = proposed.actionId
        val big = "$text\nProposé par l'app, sans IA. " +
            if (action != null) "« Appliquer » crée la séance dans COROS (supprime ensuite l'ancienne dans l'app COROS). « Garder la séance » ne change rien."
            else "Échange de deux séances : valide la carte dans l'app, puis supprime les deux anciennes dans l'app COROS."
        val open = DeepLinks.intent(context).putExtra(EXTRA_CONVERSATION, proposed.conversationId)
        val builder = base(context, title, text, big, activityIntent(context, open, id))
        if (action != null) {
            builder
                .addAction(0, "Appliquer", adjustIntent(context, action, apply = true, requestCode = id + 30, legs = id))
                .addAction(0, "Garder la séance", adjustIntent(context, action, apply = false, requestCode = id + 31, legs = id))
        } else {
            builder.addAction(0, "Ouvrir", activityIntent(context, open, id + 32))
        }
        post(context, id, builder)
    }

    /** Carte encore à valider : la vérification avant l'envoi n'est pas finie, rien n'est parti. */
    private val NOT_SENT_YET = "Séance pas encore envoyée" to "Vérification en cours. Ouvre l'app pour voir le résultat."

    fun showLegSwitchResult(context: Context, status: String?, id: Int) {
        val (title, text) = when (status) {
            ActionStatus.EXECUTED -> "Séance créée dans COROS" to "Synchronise la montre, puis supprime l'ancienne séance dans l'app COROS."
            ActionStatus.REJECTED -> "Séance gardée telle quelle" to "Rien n'a changé dans COROS."
            ActionStatus.PENDING -> NOT_SENT_YET
            ActionStatus.FAILED -> "Séance non créée dans COROS" to "Ouvre l'app pour voir la raison."
            else -> "Séance en cours d'envoi" to "Le résultat s'affiche dans l'app."
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        post(context, id, builder)
    }

    fun showAdjustResult(context: Context, status: String?) {
        val (title, text) = when (status) {
            ActionStatus.EXECUTED -> "Séance allégée dans COROS" to "Synchronise la montre, puis supprime l'ancienne séance dans l'app COROS."
            ActionStatus.REJECTED -> "Séance gardée telle quelle" to "Rien n'a changé dans COROS."
            ActionStatus.PENDING -> NOT_SENT_YET
            ActionStatus.FAILED -> "Allègement non appliqué" to "Ouvre l'app pour voir la raison."
            else -> "Allègement en cours d'envoi" to "Le résultat s'affiche dans l'app."
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        post(context, CHECKIN_ID, builder)
    }

    /** [legs] : emplacement d'une commutation jambes ([showLegSwitch]), dont le résultat a son propre texte ; 0 sinon. */
    private fun adjustIntent(context: Context, actionId: Long, apply: Boolean, requestCode: Int, legs: Int = 0): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, CheckInAdjustReceiver::class.java)
                .setAction(CheckInAdjustReceiver.ACTION)
                .putExtra(CheckInAdjustReceiver.EXTRA_ACTION, actionId)
                .putExtra(CheckInAdjustReceiver.EXTRA_APPLY, apply)
                .putExtra(CheckInAdjustReceiver.EXTRA_LEGS_ID, legs),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Question du matin : signaux COROS, météo du jour + 3 réponses rapides ; un tap ouvre le journal détaillé. */
    fun showCheckInPrompt(
        context: Context,
        check: DailyCheckEntity,
        race: RaceEntity? = null,
        weather: MorningWeather? = null,
        load: List<String> = emptyList(),
        status: String? = null,
    ) {
        val alerts = check.alerts.lines().filter { it.isNotBlank() }
        val workouts = check.todayWorkouts.lines().filter { it.isNotBlank() }
        val title = when {
            race != null -> "Jour de course : ${race.name} — comment tu te sens ?"
            status != null -> "$status — comment tu te sens ?"
            alerts.isEmpty() -> "Check-in : comment tu te sens ?"
            else -> "Check-in : ${alerts.first()}"
        }
        // Par priorité : la séance, les autres alertes (la première est dans le titre), la nuit, la charge, la météo.
        val big = morning(
            listOf(if (workouts.isEmpty()) "Pas de séance prévue aujourd'hui." else "Au programme : ${workouts.joinToString(" + ")}") +
                alerts.drop(1).map { "• $it" } +
                listOfNotNull(check.summary, loadLine(load)),
            weather,
        )
        val journal = DeepLinks.intent(context).putExtra(EXTRA_OPEN_JOURNAL, true)
        val builder = base(context, title, withWeather(weather, check.summary), big, activityIntent(context, journal, CHECKIN_ID))
            .setSubText(weather?.short)
            .addAction(0, "En forme", feelingIntent(context, check.date, Feeling.GOOD, 1))
            .addAction(0, "Moyen", feelingIntent(context, check.date, Feeling.OK, 2))
            .addAction(0, "Fatigué / douleur", feelingIntent(context, check.date, Feeling.BAD, 3))
        post(context, CHECKIN_ID, builder)
    }

    fun showCheckInRecorded(context: Context) {
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle("Ressenti enregistré")
            .setContentText("Analyse en cours…")
            .setOnlyAlertOnce(true)
            .setSilent(true)
        post(context, CHECKIN_ID, builder)
    }

    /** Check-in rempli après la séance ou le soir ([why]) : ressenti noté, sans avis du coach. */
    fun showCheckInNoted(context: Context, check: DailyCheckEntity, why: String, alerts: List<String>) {
        val text = why.replaceFirstChar { it.uppercase() } + " : pas d'avis du matin."
        val big = (listOf(text) + alerts.map { "• $it" } + check.summary + "Ton ressenti est transmis au coach au prochain débrief.").joinToString("\n")
        val journal = DeepLinks.intent(context).putExtra(EXTRA_OPEN_JOURNAL, true)
        post(context, CHECKIN_ID, base(context, "Ressenti enregistré", text, big, activityIntent(context, journal, CHECKIN_ID)))
    }

    /** Feu vert sans LLM. */
    fun showGreenLight(context: Context, check: DailyCheckEntity, caution: Boolean, race: RaceEntity? = null, weather: MorningWeather? = null, load: List<String> = emptyList()) {
        val workouts = check.todayWorkouts.lines().filter { it.isNotBlank() }
        val title = when {
            race != null -> "Feu vert pour ${race.name} — bonne course !"
            workouts.isEmpty() -> "Feu vert — jour de repos prévu"
            caution -> "Feu vert, reste à l'écoute"
            load.isNotEmpty() -> "Feu vert, charge à surveiller"
            else -> "Feu vert — bonne séance !"
        }
        val text = withWeather(weather, if (workouts.isEmpty()) check.summary else workouts.joinToString(" + "))
        val big = morning(
            listOfNotNull(
                workouts.takeIf { it.isNotEmpty() }?.let { "Au programme : ${it.joinToString(" + ")}" },
                "Ressenti moyen : échauffement progressif, et lève le pied si les sensations ne viennent pas.".takeIf { caution },
                check.summary,
                loadLine(load),
            ),
            weather,
        )
        val journal = DeepLinks.intent(context).putExtra(EXTRA_OPEN_JOURNAL, true)
        post(context, CHECKIN_ID, base(context, title, text, big, activityIntent(context, journal, CHECKIN_ID)).setSubText(weather?.short))
    }

    /** Check-in pendant une maladie : consignes du statut (IOC, BJSM), sans IA ; un tap ouvre le journal. */
    fun showStatusCheckIn(context: Context, check: DailyCheckEntity, guidance: com.timot.coroscoach.agent.AthleteStatus.Guidance, weather: MorningWeather? = null) {
        val big = morning(guidance.advice.map { "• $it" } + check.summary, weather)
        val journal = DeepLinks.intent(context).putExtra(EXTRA_OPEN_JOURNAL, true)
        post(
            context,
            CHECKIN_ID,
            base(context, guidance.title, withWeather(weather, guidance.advice.first()), big, activityIntent(context, journal, CHECKIN_ID)).setSubText(weather?.short),
        )
    }

    /** Signaux anormaux sans analyse du coach (pas de clé LLM, ou coach indisponible : [failure]). */
    fun showSignals(
        context: Context,
        check: DailyCheckEntity,
        reasons: List<String>,
        load: List<String> = emptyList(),
        failure: String? = null,
        weather: MorningWeather? = null,
    ) {
        val big = morning(
            reasons.map { "• $it" } + listOfNotNull(
                check.summary,
                loadLine(load),
                failure?.let { "Analyse du coach indisponible (${it.take(120)})." } ?: "Ajoute une clé API dans Réglages pour l'analyse du coach.",
            ),
            weather,
        )
        val journal = DeepLinks.intent(context).putExtra(EXTRA_OPEN_JOURNAL, true)
        post(
            context,
            CHECKIN_ID,
            base(context, "Check-in : signaux à surveiller", withWeather(weather, reasons.first()), big, activityIntent(context, journal, CHECKIN_ID)).setSubText(weather?.short),
        )
    }

    /** Ligne repliée : la météo en tête (le sous-titre d'en-tête n'est pas affiché par toutes les surcouches, dont HyperOS). */
    internal fun withWeather(weather: MorningWeather?, text: String): String = weather?.let { "${it.short} · $text" } ?: text

    /** Nouvelle séance course/vélo : ton RPE ? (3 réponses rapides ; un tap ouvre l'écran de débrief). */
    fun showDebriefPrompt(context: Context, debrief: ActivityDebriefEntity) {
        val open = DeepLinks.intent(context).putExtra(EXTRA_DEBRIEF, debrief.labelId)
        val id = debriefId(debrief.labelId)
        val builder = base(
            context,
            "Séance : ${debrief.title}",
            "${debrief.stats} — ton RPE ?",
            "${debrief.stats}\nComment c'était ? Choisis ton ressenti d'effort, ou touche pour le détail (RPE 1-10, douleur). " +
                "Tu choisiras ensuite si tu veux l'analyse du coach.",
            activityIntent(context, open, id),
        )
            .addAction(0, "Facile", rpeIntent(context, debrief.labelId, 3, id * 10 + 1))
            .addAction(0, "Moyen", rpeIntent(context, debrief.labelId, 6, id * 10 + 2))
            .addAction(0, "Dur", rpeIntent(context, debrief.labelId, 8, id * 10 + 3))
        post(context, id, builder)
    }

    /** Nouvelle séance de muscu : propose d'ouvrir l'écran de saisie série par série pour le jour donné. */
    fun showStrengthPrompt(context: Context, debrief: ActivityDebriefEntity) {
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_STRENGTH_DATE, debrief.date)
        val id = debriefId(debrief.labelId)
        val summary = debrief.stats.ifBlank { debrief.date }
        val pending = activityIntent(context, open, id)
        val builder = base(
            context,
            "Muscu : ${debrief.title}",
            "$summary — saisir tes exercices et RPE ?",
            "$summary\nTouche pour vérifier tes séries, nommer tes exercices et noter ton RPE.",
            pending,
        )
            .addAction(0, "Saisir la séance", pending)
        post(context, id, builder)
    }

    /** Course terminée : un tap ouvre le questionnaire de course (pas de RPE rapide). */
    fun showRaceDebriefPrompt(context: Context, debrief: ActivityDebriefEntity, race: RaceEntity) {
        val open = DeepLinks.intent(context).putExtra(EXTRA_DEBRIEF, debrief.labelId)
        val id = debriefId(debrief.labelId)
        val text = "${debrief.stats} — comment s'est passée ta course ?"
        post(
            context,
            id,
            base(context, "Course : ${race.name}", text, "$text\nTouche pour le débrief : RPE, objectif, départ, gestion, nutrition.", activityIntent(context, open, id)),
        )
    }

    /** Signaux de charge (calcul local) pour les notifications du check-in : une seule ligne. */
    private fun loadLine(load: List<String>): String? =
        load.map { it.trim().removePrefix("•").trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { "Charge : " + it.joinToString(" ; ") }

    /**
     * Texte déplié du matin : [lines] par priorité, puis la météo détaillée si elle tient, sinon sa forme courte
     * (le détail de la pluie reste dans l'app).
     */
    internal fun morning(lines: List<String>, weather: MorningWeather?): String {
        if (weather == null) return NotificationText.fit(lines)
        val detailed = lines + weather.long
        return NotificationText.fit(if (NotificationText.fits(detailed)) detailed else lines + "Météo : ${weather.short}")
    }

    /**
     * Le soir, une seule notification pour ce qui est à adapter : séance clé du jour non faite, affûtage hors repère,
     * météo défavorable sur une séance clé, jours d'agenda difficiles avec une séance prévue. Nouveaux éléments
     * seulement (ce qui a déjà été signalé n'y figure plus). Un tap ouvre une discussion préremplie (rien n'est envoyé).
     */
    fun showTomorrow(
        context: Context,
        warnings: List<KeyWeather.Warning>,
        conflicts: List<AgendaConflict>,
        missed: List<MissedSession.Missed> = emptyList(),
        taper: Taper.Assessment? = null,
        today: LocalDate = LocalDate.now(),
    ) {
        val draft = listOfNotNull(
            missed.takeIf { it.isNotEmpty() }?.let { MissedSession.draft(it, today) },
            taper?.let { Taper.draft(it, today) },
            warnings.takeIf { it.isNotEmpty() }?.let { KeyWeather.draft(it, today) },
            conflicts.takeIf { it.isNotEmpty() }?.let { AgendaRules.draft(it) },
        ).joinToString("\n\n")
        val open = DeepLinks.intent(context).putExtra(EXTRA_AGENDA_DRAFT, draft)
        val pending = activityIntent(context, open, AGENDA_ID)
        // Un seul sujet : titre détaillé ; plusieurs : leurs intitulés courts à la suite.
        val subjects = listOfNotNull(
            missed.firstOrNull()?.let { "Séance clé non faite : ${it.row.title}" to "séance clé non faite" },
            taper?.let { "Affûtage de ${it.race.name} à ajuster" to "affûtage à ajuster" },
            warnings.firstOrNull()?.let { w ->
                "Météo défavorable ${KeyWeather.dayLabel(w.planned.date, today)} : ${w.planned.row.title}" to "météo défavorable ${KeyWeather.dayLabel(w.planned.date, today)}"
            },
            conflicts.takeIf { it.isNotEmpty() }?.let { "Agenda : ${it.size} nouveau(x) jour(s) à adapter" to "agenda : ${it.size} jour(s) à adapter" },
        )
        val title = subjects.singleOrNull()?.first ?: subjects.joinToString(" · ") { it.second }.replaceFirstChar { it.uppercase() }
        val missedHint = "Faite ? Synchronise ta montre. Sinon, adapte la suite avec le coach."
        val text = when {
            missed.isNotEmpty() -> missedHint
            taper != null -> "Volume ${taper.cutPct?.let(Taper::change)} (${Taper.band(taper)})" + if (taper.keySessions == 0) ", sans intensité" else ""
            else -> warnings.firstOrNull()?.usual?.issues?.joinToString(", ") ?: conflicts.joinToString(", ") { AgendaRules.label(it.date) }
        }
        val big = (
            missed.map { MissedSession.describe(it, today) + " " + missedHint } +
                listOfNotNull(taper?.let { Taper.describe(it, today) }) +
                warnings.map { KeyWeather.describe(it, today) } +
                conflicts.map { "${AgendaRules.label(it.date)} : ${it.reasons.first()} — prévu : ${it.workouts.joinToString(" + ")}" }
            ).joinToString("\n")
        post(context, AGENDA_ID, base(context, title, text, big, pending).addAction(0, "Adapter avec le coach", pending))
    }

    /** Après le RPE : l'athlète choisit l'analyse IA ; le conseil signale les séances où elle a le plus d'intérêt. */
    fun showAnalysisChoice(context: Context, debrief: ActivityDebriefEntity, rpe: Int) {
        val open = DeepLinks.intent(context).putExtra(EXTRA_DEBRIEF, debrief.labelId)
        val id = debriefId(debrief.labelId)
        val hint = DebriefAdvice.hint(debrief.keySession, rpe, debrief.pain)
        val text = hint ?: "${debrief.title} · ${debrief.stats}"
        val builder = base(context, "RPE $rpe/10 enregistré — analyse du coach ?", text, listOfNotNull(debrief.title + " · " + debrief.stats, hint).joinToString("\n"), activityIntent(context, open, id))
            .addAction(0, "Analyse IA", analysisIntent(context, debrief.labelId, true, id * 10 + 4))
            .addAction(0, "Non merci", analysisIntent(context, debrief.labelId, false, id * 10 + 5))
            .setOnlyAlertOnce(true)
        post(context, id, builder)
    }

    fun showAnalysisStarted(context: Context, debrief: ActivityDebriefEntity) {
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle("Analyse du coach en cours…")
            .setContentText(debrief.title)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        post(context, debriefId(debrief.labelId), builder)
    }

    /**
     * COROS déconnecté (session révoquée, jeton refusé) : les tâches de fond s'arrêtent en silence, donc une
     * notification par jour au plus, qui ouvre les réglages.
     */
    /** Notification d'une tâche en premier plan (type dataSync dès Android 10) : même canal (silencieux) et même icône pour toutes. */
    fun foreground(context: Context, id: Int, title: String, text: String? = null, silent: Boolean = false, ongoing: Boolean = false): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle(title)
            .apply { text?.let { setContentText(it) } }
            .setOngoing(ongoing)
            .setSilent(silent)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    /** Bilan ([task]) empêché par le plafond de jetons du jour, refait le lendemain matin. */
    fun showPostponed(context: Context, task: String) {
        val text = "Plafond de jetons du jour atteint : nouvel essai demain à ${WorkScheduler.POSTPONED_HOUR} h."
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_SETTINGS, true)
        post(context, AI_PAUSED_ID, base(context, "$task reporté", text, "$text Le plafond se règle dans Réglages › Modèles IA.", activityIntent(context, open, AI_PAUSED_ID), CHANNEL_PROBLEMS))
    }

    /** Dimanche 22 h, plafond de jetons atteint ou coach sans réponse ([cause]) : l'athlète peut envoyer la semaine lui-même. */
    fun showWeekNotSent(context: Context, cause: String = "Plafond de jetons du jour atteint") {
        val text = "$cause : la semaine prochaine n'est pas partie au coach. Touche pour l'envoyer."
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_WEEK, true)
        post(context, WEEK_BRIEF_ID, base(context, "Semaine non envoyée", text, text, activityIntent(context, open, WEEK_BRIEF_ID)))
    }

    /** Sauvegarde de la semaine en échec : rien n'a été purgé, l'athlète peut en enregistrer une à la main. */
    fun showExportFailure(context: Context, reason: String) {
        val text = "La sauvegarde de la semaine n'a pas pu s'écrire (${reason.take(120)}). Rien n'a été effacé. Enregistre une copie depuis Réglages → Sauvegarde."
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_SETTINGS, true)
        post(context, EXPORT_FAILURE_ID, base(context, "Sauvegarde en échec", text, text, activityIntent(context, open, EXPORT_FAILURE_ID), CHANNEL_PROBLEMS))
    }

    fun showCorosDisconnected(context: Context) {
        val memo = context.getSharedPreferences("notification_memo", Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toString()
        if (memo.getString("coros_disconnected", null) == today) return
        memo.edit().putString("coros_disconnected", today).apply()
        val text = "Check-in, débriefs et plan sont en pause. Reconnecte COROS dans Réglages."
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_SETTINGS, true)
        post(context, COROS_DISCONNECTED_ID, base(context, "COROS déconnecté", text, text, activityIntent(context, open, COROS_DISCONNECTED_ID), CHANNEL_PROBLEMS))
    }

    /** Tâche automatique du coach abandonnée après plusieurs essais : l'athlète le sait, avec la cause. */
    /** Tâche sans IA (check-in) qui n'a pas pu lire COROS après ses nouveaux essais. */
    fun showCorosUnavailable(context: Context, task: String, cause: String) {
        val text = "COROS ne répond pas (${cause.take(140)}). Rien n'a été conclu sur ta nuit."
        post(context, FAILURE_ID, base(context, "$task impossible", text, "$text\nRéessaie plus tard depuis l'app.", activityIntent(context, DeepLinks.intent(context), FAILURE_ID), CHANNEL_PROBLEMS))
    }

    fun showFailure(context: Context, task: String, reason: String) {
        val text = "Le coach n'a pas pu répondre : ${reason.take(160)}"
        val open = DeepLinks.intent(context)
        post(context, FAILURE_ID, base(context, "$task indisponible", text, "$text\nTu peux lui poser la question depuis l'app.", activityIntent(context, open, FAILURE_ID), CHANNEL_PROBLEMS))
    }

    /** Séance enregistrée sans analyse IA (choix de l'athlète, pas de clé API, ou coach indisponible : [failure]). */
    fun showDebriefLocal(context: Context, debrief: ActivityDebriefEntity, rpe: Int?, missingKey: Boolean, failure: String? = null, capped: Boolean = false) {
        val open = DeepLinks.intent(context).putExtra(EXTRA_DEBRIEF, debrief.labelId)
        val text = when {
            missingKey -> "Débrief du coach indisponible : vérifie la clé API et « Données envoyées » dans les Réglages."
            capped -> "Plafond de jetons du jour atteint : pas d'analyse automatique. Touche pour la demander."
            failure != null -> "Débrief du coach indisponible (${failure.take(120)}) : nouvel essai plus tard."
            else -> debrief.stats + (rpe?.let { " · RPE $it/10" } ?: "")
        }
        val builder = base(context, "Séance enregistrée : ${debrief.title}", text, text, activityIntent(context, open, debriefId(debrief.labelId)))
            .setSilent(true)
        post(context, debriefId(debrief.labelId), builder)
    }

    /** Course de priorité C (ou sans clé API) : simple rappel, sans briefing IA. */
    fun showRaceReminder(context: Context, race: RaceEntity) {
        val days = RaceDetector.daysUntil(race) ?: 0
        val whenText = if (days > 0) "dans $days jour(s)" else "aujourd'hui"
        val text = listOfNotNull(race.goal.takeIf { it.isNotBlank() }, race.notes.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifEmpty { "Pense à ton échauffement et à ta récupération après." }
        val open = DeepLinks.intent(context).putExtra(EXTRA_OPEN_RACES, true)
        post(context, raceReminderId(race.id), base(context, "${race.name} $whenText", text, text, activityIntent(context, open, raceReminderId(race.id))))
    }

    private fun analysisIntent(context: Context, labelId: String, analyze: Boolean, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, DebriefActionReceiver::class.java)
                .setAction(DebriefActionReceiver.ACTION_ANALYSIS)
                .putExtra(DebriefActionReceiver.EXTRA_LABEL, labelId)
                .putExtra(DebriefActionReceiver.EXTRA_ANALYZE, analyze),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun rpeIntent(context: Context, labelId: String, rpe: Int, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, DebriefActionReceiver::class.java)
                .setAction(DebriefActionReceiver.ACTION)
                .putExtra(DebriefActionReceiver.EXTRA_LABEL, labelId)
                .putExtra(DebriefActionReceiver.EXTRA_RPE, rpe),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun base(context: Context, title: String, text: String, bigText: String, contentIntent: PendingIntent, channel: String = CHANNEL) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle(title)
            .setContentText(text)
            // Garde-fou pour toutes les notifications : jamais de fin coupée sans le dire.
            .setStyle(NotificationCompat.BigTextStyle().bigText(NotificationText.fit(bigText)))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)

    private fun activityIntent(context: Context, intent: Intent, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun feelingIntent(context: Context, date: String, feeling: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, CheckInActionReceiver::class.java)
                .setAction(CheckInActionReceiver.ACTION)
                .putExtra(CheckInActionReceiver.EXTRA_FEELING, feeling)
                .putExtra(CheckInActionReceiver.EXTRA_DATE, date),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun post(context: Context, id: Int, builder: NotificationCompat.Builder, public: android.app.Notification = publicVersion(context)) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        // Écran verrouillé avec « masquer le contenu sensible » : ni VFC, ni douleur, ni avis du coach, juste un signal.
        builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    private fun publicVersion(context: Context) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_coach)
            .setContentTitle("KINÉTIQ")
            .setContentText("Nouveau message du coach")
            .build()
}
