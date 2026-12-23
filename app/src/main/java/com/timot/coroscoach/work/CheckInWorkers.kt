package com.timot.coroscoach.work

import com.timot.coroscoach.agent.ContextSnapshot
import com.timot.coroscoach.agent.Wellbeing
import com.timot.coroscoach.agent.AthleteStatus
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.KeySession
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.R
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.CheckInDecision
import com.timot.coroscoach.agent.CheckInTiming
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.PlanRow
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.SwapPlanner
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.agent.PlanRules
import com.timot.coroscoach.agent.SessionAdjust
import com.timot.coroscoach.agent.SessionWhy
import com.timot.coroscoach.agent.WorkoutTransform
import com.timot.coroscoach.agent.Prompts
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.Readiness
import com.timot.coroscoach.agent.ReadinessParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.data.SecretUnavailableException
import com.timot.coroscoach.data.WellnessWrites
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosUnavailableException
import com.timot.coroscoach.widget.WidgetUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Check-in matinal économe : lecture COROS + règles locales, puis question sur le ressenti.
 * Aucun appel LLM à ce stade ; la décision est prise à la réponse ([CheckInDecisionWorker]).
 */
class MorningCheckInWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        const val KEY_ATTEMPT = "attempt"

        /** Lancé depuis Réglages (bouton de test) : une notification part toujours. */
        const val KEY_MANUAL = "manual"

        /** Avis du coach demandé quelle que soit l'heure (bouton de test des Réglages) ; faux depuis le journal : voir [CheckInTiming]. */
        const val KEY_ANY_TIME = "any_time"

        /** Jusqu'à 3 nouveaux essais espacés de 45 min (2 h 15 après l'heure du check-in au plus tard), puis question sans la nuit. */
        const val NIGHT_RETRIES = 3
        const val NIGHT_RETRY_MINUTES = 45L
    }

    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val log = RunTracker(applicationContext, if (manual) "Check-in à la demande" else "Check-in matinal")
        val container = (applicationContext as CoachApp).container
        // Keystore indisponible : erreur retentée, pas « COROS non connecté » (succès sans nouvel essai).
        val connected = try {
            container.corosAuth.hasSession()
        } catch (e: SecretUnavailableException) {
            return log.error(e, runAttemptCount)
        }
        if (!connected) {
            if (container.corosAuth.wasRevoked()) Notifier.showCorosDisconnected(applicationContext)
            return log.skipped("COROS non connecté")
        }
        runCatchingCancellable { WorkScheduler.realign(applicationContext, container.settings.current()) }
        val date = container.today().toString()
        val sections = try {
            container.snapshot.refresh()
        } catch (e: Exception) {
            return log.error(e, runAttemptCount)
        }
        // COROS en panne (et non nuit absente) : nouvel essai de la tâche, jamais « Nuit absente de COROS ».
        ReadinessParser.corosFailure(sections)?.let { cause ->
            if (runAttemptCount >= 2) Notifier.showCorosUnavailable(applicationContext, "Check-in", cause)
            return log.error(CorosUnavailableException(cause), runAttemptCount)
        }
        CheckInFlow.storeSections(applicationContext, container, sections)
        val readiness = ReadinessParser.parse(sections)
        // Nuit absente : on retente plus tard (réveil, synchro de la montre) avant de poser la question.
        val attempt = inputData.getInt(KEY_ATTEMPT, 0)
        if (!manual && readiness.nightMissing && attempt < NIGHT_RETRIES && container.db.wellness().get(date) == null) {
            val retry = OneTimeWorkRequestBuilder<MorningCheckInWorker>()
                .setInitialDelay(NIGHT_RETRY_MINUTES, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_ATTEMPT to attempt + 1))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(applicationContext).enqueueUniqueWork("checkin_retry_${date}_${attempt + 1}", ExistingWorkPolicy.KEEP, retry)
            return log.skipped("pas encore de données de la nuit : nouvel essai dans $NIGHT_RETRY_MINUTES min (${attempt + 1}/$NIGHT_RETRIES)")
        }
        // Second passage planifié le même jour (recalage) : données rafraîchies, décision déjà prise conservée.
        val previous = container.db.dailyChecks().get(date)
        val coachConversation = previous?.takeIf { manual && it.status == DailyCheckStatus.COACH }?.conversationId
        if (coachConversation != null) {
            // Avis du coach déjà donné : renvoyé tel quel, sans nouvel appel à l'IA.
            val reply = container.runner.visibleReply(coachConversation)
            if (reply != null) {
                CheckInFlow.showCoachReply(applicationContext, container, coachConversation, reply)
                return log.ok("avis du coach du jour renvoyé")
            }
        }
        // Essai manuel sans avis du coach : on repart de zéro, comme un premier passage (le feu vert ne coûte rien).
        val keep = if (manual) null else previous
        val check = CheckInFlow.checkOf(date, readiness, keep, previous)
        container.db.dailyChecks().upsert(check)
        val alerts = readiness.alerts().size
        return if (container.db.wellness().get(date) != null) {
            // Ressenti déjà saisi ce matin : on décide tout de suite.
            try {
                CheckInFlow.decide(applicationContext, container, date, runAttemptCount, anyTime = inputData.getBoolean(KEY_ANY_TIME, false))
            } catch (e: Exception) {
                // Tâche arrêtée : WorkManager la relance, pas de tâche de décision en plus.
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                CheckInFlow.enqueueDecision(applicationContext, date)
                return log.ok("décision confiée à une tâche de relance (${e.message})")
            }
            log.ok("ressenti déjà saisi : décision immédiate ($alerts alerte(s))")
        } else if (keep != null && keep.status != DailyCheckStatus.AWAITING) {
            log.ok("check-in du jour déjà traité (${keep.status}) : données mises à jour")
        } else {
            val load = LoadSignals.lines(container, LocalDate.parse(date), readiness.todayWorkouts)
            val weather = container.weatherTool.today()
            val status = Wellbeing.load(container.db, LocalDate.parse(date), withHabits = false).guidance
            Notifier.showCheckInPrompt(applicationContext, check, container.db.races().on(date), weather, load, status?.title)
            log.ok("question envoyée ($alerts alerte(s), ${load.size} signal(aux) de charge, météo ${weather?.short ?: "indisponible"} : ${check.summary})")
        }
    }
}

/** Décide feu vert local ou analyse du coach, une fois le ressenti connu. */
class CheckInDecisionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, "Décision du check-in")
        val container = (applicationContext as CoachApp).container
        val date = inputData.getString(KEY_DATE) ?: return log.failed("date manquante")
        return try {
            CheckInFlow.decide(applicationContext, container, date, runAttemptCount)
            log.ok(container.db.dailyChecks().get(date)?.status?.let { "décision : $it" })
        } catch (e: Exception) {
            log.error(e, runAttemptCount)
        }
    }

    /** Requis pour le travail « expedited » sur Android < 12 (exécuté en service de premier plan). */
    override suspend fun getForegroundInfo(): ForegroundInfo = Notifier.foreground(applicationContext, Notifier.CHECKIN_PROGRESS_ID, "Analyse du check-in…")

    companion object {
        const val KEY_DATE = "date"
    }
}

/** Réponse rapide depuis les boutons de la notification de check-in. */
/** « Appliquer » / « Garder la séance » de la notification d'allègement : le toucher vaut validation (ou refus). */
class CheckInAdjustReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val actionId = intent.getLongExtra(EXTRA_ACTION, -1L).takeIf { it > 0 } ?: return
        val apply = intent.getBooleanExtra(EXTRA_APPLY, false)
        // Commutation jambes : résultat à son emplacement, avec son propre texte.
        val legs = intent.getIntExtra(EXTRA_LEGS_ID, 0)
        val container = (context.applicationContext as CoachApp).container
        val pending = goAsync()
        fun result(status: String?) = if (legs != 0) Notifier.showLegSwitchResult(context, status, legs) else Notifier.showAdjustResult(context, status)
        container.appScope.launch {
            try {
                if (apply) {
                    val job = container.runner.approve(actionId)
                    withTimeoutOrNull(RESULT_WAIT_MS) { job.join() }
                    result(container.db.actions().get(actionId)?.status)
                } else {
                    container.runner.reject(actionId).join()
                    result(ActionStatus.REJECTED)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.timot.coroscoach.CHECKIN_ADJUST"
        const val EXTRA_ACTION = "action_id"
        const val EXTRA_APPLY = "apply"
        const val EXTRA_LEGS_ID = "legs_notification_id"

        /** Délai d'un récepteur : au-delà, le résultat est dans l'app. */
        private const val RESULT_WAIT_MS = 8_000L
    }
}

class CheckInActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val feeling = intent.getStringExtra(EXTRA_FEELING) ?: return
        val date = intent.getStringExtra(EXTRA_DATE) ?: return
        val container = (context.applicationContext as CoachApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                // Seule la colonne du ressenti change : le journal saisi à l'écran n'est pas écrasé.
                WellnessWrites.setFeeling(container.db, date, feeling)
                runCatchingCancellable { WidgetUpdater.redraw(context) }
                Notifier.showCheckInRecorded(context)
                CheckInFlow.enqueueDecision(context, date)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.timot.coroscoach.CHECKIN_FEELING"
        const val EXTRA_FEELING = "feeling"
        const val EXTRA_DATE = "date"
    }
}

object CheckInFlow {
    /**
     * Avis du coach au check-in. Déplié : l'avis seul, coupé à la hauteur affichée (la suite est dans la discussion) ;
     * la météo courte passe en tête du texte replié, comme le feu vert (HyperOS n'affiche pas le sous-titre).
     */
    suspend fun showCoachReply(context: Context, container: AppContainer, conversationId: Long, reply: String) {
        val summary = NotificationText.firstLine(reply)
        val weather = container.weatherTool.today()
        Notifier.show(
            context, conversationId, "Check-in : avis du coach", Notifier.withWeather(weather, summary).take(140),
            reply.take(600), Notifier.CHECKIN_ID, subText = weather?.short,
        )
    }

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Historique du tableau de bord et widget à partir des sections lues : sans appel en plus. Seul ce qui a été lu est « à jour ». */
    suspend fun storeSections(context: Context, container: AppContainer, sections: Map<SnapshotSection, String>) {
        runCatchingCancellable {
            container.dashboardSync.store(sections)
            sections[SnapshotSection.ACTIVITIES]?.let { container.dashboardSync.storeActivities(it) }
            fun read(section: SnapshotSection) = sections[section]?.let { !ContextSnapshot.isUnavailable(it) } == true
            val fresh = buildList {
                if (listOf(SnapshotSection.HRV, SnapshotSection.SLEEP, SnapshotSection.RESTING_HR, SnapshotSection.LOAD).all(::read)) {
                    add(com.timot.coroscoach.data.SyncMemo.Kind.WEEK_METRICS)
                }
                if (read(SnapshotSection.ACTIVITIES)) add(com.timot.coroscoach.data.SyncMemo.Kind.ACTIVITIES)
                if (read(SnapshotSection.FITNESS)) add(com.timot.coroscoach.data.SyncMemo.Kind.FITNESS)
            }
            container.syncMemo.mark(*fresh.toTypedArray())
        }
        runCatchingCancellable {
            WidgetUpdater.saveFrom(container, sections)
            WidgetUpdater.redraw(context)
        }
    }

    /** Check-in du jour à partir de la lecture du matin ; [keep] : statut et discussion conservés. */
    fun checkOf(date: String, readiness: Readiness, keep: DailyCheckEntity?, previous: DailyCheckEntity?) = DailyCheckEntity(
        date = date,
        summary = readiness.summary(),
        alerts = readiness.alerts().joinToString("\n"),
        todayWorkouts = readiness.todayWorkouts.joinToString("\n"),
        status = keep?.status ?: DailyCheckStatus.AWAITING,
        conversationId = keep?.conversationId,
        createdAt = previous?.createdAt ?: System.currentTimeMillis(),
    )

    /**
     * Ouverture de l'app sans check-in du jour : même lecture COROS que le check-in du matin, sans notification (l'app
     * ouvre le journal pour le ressenti). Ressenti déjà saisi : décision tout de suite. Faux si COROS n'a pas répondu.
     */
    suspend fun readOnOpen(context: Context, container: AppContainer): Boolean {
        val date = container.today().toString()
        val sections = container.snapshot.refresh()
        if (ReadinessParser.corosFailure(sections) != null) return false
        storeSections(context, container, sections)
        val previous = container.db.dailyChecks().get(date)
        container.db.dailyChecks().upsert(checkOf(date, ReadinessParser.parse(sections), previous, previous))
        if (container.db.wellness().get(date) != null) enqueueDecision(context, date)
        return true
    }

    private const val INTERRUPTED = "analyse du coach interrompue à plusieurs reprises"

    private fun turnKey(date: String) = "checkin:$date"

    fun enqueueDecision(context: Context, date: String) {
        val request = OneTimeWorkRequestBuilder<CheckInDecisionWorker>()
            .setInputData(workDataOf(CheckInDecisionWorker.KEY_DATE to date))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            // Coach indisponible (quota, réseau) : nouvel essai 5 puis 10 min plus tard.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("checkin_decision_$date", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Feu vert local si signaux COROS et ressenti sont bons ; sinon tour d'agent (LLM).
     * Déjà confié au coach → rien ; feu vert déjà donné → ré-évalué seulement si le ressenti s'est dégradé.
     * Séance déjà faite ou soirée ([CheckInTiming]) : ressenti noté, sans discussion, sauf ressenti négatif ou [anyTime].
     */
    suspend fun decide(context: Context, container: AppContainer, date: String, attempt: Int = 0, anyTime: Boolean = false) {
        var check = container.db.dailyChecks().get(date) ?: return
        if (check.status == DailyCheckStatus.COACH) {
            if (!BackgroundTurn.orphaned(container.runner, container.db, turnKey(date), check.conversationId)) return
            // Tour interrompu par la mort du processus : discussion vide écartée, décision reprise.
            check.conversationId?.let { container.runner.discardIfEmpty(it) }
            check = check.copy(status = DailyCheckStatus.AWAITING, conversationId = null).also { container.db.dailyChecks().upsert(it) }
        }
        val wellness = container.db.wellness().get(date)
        val day = LocalDate.parse(date)
        val guidance = Wellbeing.load(container.db, day, withHabits = false).guidance
        // Malade : consignes du statut, sans appel à l'IA (la cause des signaux est connue).
        if (guidance != null && guidance.kind in setOf(AthleteStatus.Kind.SICK_HEAD, AthleteStatus.Kind.SICK_BODY)) {
            if (check.status == DailyCheckStatus.LOCAL) return
            container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
            Notifier.showStatusCheckIn(context, check, guidance, container.weatherTool.today())
            return
        }
        // Voyage : VFC, FC repos et sommeil perturbés pour une raison connue, ils ne déclenchent pas le coach.
        val alerts = if (guidance?.mutePhysioAlerts == true) emptyList() else check.alerts.lines().filter { it.isNotBlank() }
        // Charge (Foster, VFC 7/28 j, ratio COROS) : affichée sans déclencher l'IA, transmise si le coach est appelé.
        val load = LoadSignals.lines(container, day, check.todayWorkouts.lines().filter { it.isNotBlank() })
        val done = doneToday(container, date)
        val over = when {
            anyTime -> null
            day.isBefore(container.today()) -> CheckInTiming.DAY_OVER
            else -> CheckInTiming.over(check.todayWorkouts.lines(), done, container.now().toLocalTime())
        }
        val unwell = CheckInDecision.decide(emptyList(), wellness) is CheckInDecision.Outcome.AskCoach
        if (over != null && !unwell) {
            if (check.status == DailyCheckStatus.LOCAL) return
            container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
            Notifier.showCheckInNoted(context, check, over, alerts)
            return
        }
        // Séance clé du jour sur des jambes chargées : commutation sans IA, prioritaire sur le feu vert et l'allègement.
        // Douleur ou ressenti négatif déclaré : pas de commutation (LegSwitchFlow.Result.Unwell), le coach est appelé.
        if (runCatchingCancellable { legSwitch(context, container, check, day) }.getOrDefault(false)) return
        when (val outcome = CheckInDecision.decide(alerts, wellness)) {
            is CheckInDecision.Outcome.GreenLight -> {
                if (check.status == DailyCheckStatus.LOCAL) return
                container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
                Notifier.showGreenLight(context, check, outcome.caution, container.db.races().on(date), container.weatherTool.today(), load)
            }
            is CheckInDecision.Outcome.AskCoach -> {
                // Signal faible et séance du jour écrite par l'app : traité sans IA (séance allégée ou gardée).
                if (runCatchingCancellable { localAdjust(context, container, check, alerts, outcome.reasons, load) }.getOrDefault(false)) return
                askCoach(context, container, check, wellness, outcome.reasons, load, attempt, CheckInTiming.describe(done, container.now().toLocalTime()))
            }
        }
    }

    /**
     * Activités du jour, relues dans COROS si la dernière lecture a plus de 10 min (check-in rempli après la séance) ;
     * celles déjà en base quand COROS ne répond pas.
     */
    private suspend fun doneToday(container: AppContainer, date: String): List<ActivityLogEntity> {
        val recent = container.syncMemo.lastAt(SyncMemo.Kind.ACTIVITIES)?.let { System.currentTimeMillis() - it < ACTIVITIES_FRESH_MS } == true
        if (!recent && date == container.today().toString()) {
            runCatchingCancellable {
                container.snapshot.fetch(SnapshotSection.ACTIVITIES, DateWindow(0, 0))?.let { container.dashboardSync.storeActivities(it) }
            }
        }
        return container.db.metrics().activitiesBetween(date, date)
    }

    private const val ACTIVITIES_FRESH_MS = 10 * 60_000L

    /**
     * Commutation jambes de la séance clé du jour ([LegSwitchFlow]) : carte et notification à la place du check-in.
     * Vrai si une proposition est faite. Rien si une carte est déjà proposée pour ce check-in, ni sans séance clé au
     * programme du jour (aucune lecture COROS dans ce cas).
     */
    private suspend fun legSwitch(context: Context, container: AppContainer, check: DailyCheckEntity, day: LocalDate): Boolean {
        if (day != container.today() || check.status == DailyCheckStatus.LOCAL && check.conversationId != null) return false
        if (check.todayWorkouts.lines().none { it.isNotBlank() && KeySession.matches(it, null, runOrBike = true) }) return false
        val proposed = LegSwitchFlow.check(container, day, today = day) as? LegSwitchFlow.Result.Proposed ?: return false
        container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL, conversationId = proposed.conversationId))
        Notifier.showLegSwitch(context, proposed, Notifier.CHECKIN_ID)
        return true
    }

    /**
     * Séance de course écrite par l'app et présente ce jour-là dans le calendrier COROS, ses arguments (à la date du jour)
     * et sa lecture par le correcteur ; la séance clé d'abord. Calendrier relu : une séance déplacée ou supprimée dans
     * COROS depuis son écriture n'est plus celle du jour. Lecture en échec : les séances lues ce matin.
     */
    private suspend fun todaySession(container: AppContainer, check: DailyCheckEntity): Triple<PendingActionEntity, JsonObject, PlanRules.Proposed>? {
        val rows = runCatchingCancellable { container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(0, 0)) }.getOrNull()
            ?.let(ScheduleParser::parse)?.filter { it.isoDate == check.date }
            ?: check.todayWorkouts.lines().filter { it.isNotBlank() }.map { PlanRow(it, null, "", check.date) }
        val sessions = container.db.actions().executedWrites().mapNotNull { a ->
            val args = runCatching { Json.parseToJsonElement(a.argumentsJson).jsonObject }.getOrNull() ?: return@mapNotNull null
            val p = PlanRules.parse(a.toolName, args, null)?.takeIf { it.sport == PlanRules.Sport.RUN } ?: return@mapNotNull null
            val id = SessionWhy.idInPlan(a.resultText)
            val listed = rows.any { r ->
                id != null && id == r.idInPlan?.toString() || p.date.toString() == check.date && p.name.trim() == r.title.trim()
            }
            if (listed) Triple(a, SwapPlanner.move(args, LocalDate.parse(check.date)), p) else null
        }
        return sessions.firstOrNull { it.third.key } ?: sessions.firstOrNull()
    }

    /**
     * Check-in par règles ([SessionAdjust]) : séance clé allégée de 25 % proposée (carte et notification « Appliquer »,
     * nouvelle séance, l'ancienne à supprimer), footing gardé. False : au coach. Jour de course : jamais d'allègement
     * sans IA, le coach tranche.
     */
    private suspend fun localAdjust(
        context: Context,
        container: AppContainer,
        check: DailyCheckEntity,
        alerts: List<String>,
        reasons: List<String>,
        load: List<String>,
    ): Boolean {
        val subjective = reasons.size > alerts.size
        // Calendrier relu seulement si la règle peut s'appliquer : un seul signal, faible, sans ressenti négatif.
        val session = if (!subjective && alerts.singleOrNull()?.let(SessionAdjust::isWeak) == true) todaySession(container, check) else null
        when (SessionAdjust.decide(alerts, subjective, key = session?.third?.key)) {
            SessionAdjust.Decision.ASK_COACH -> return false
            SessionAdjust.Decision.KEEP -> {
                if (check.status == DailyCheckStatus.LOCAL) return true
                container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
                Notifier.showGreenLight(context, check, caution = true, race = container.db.races().on(check.date), weather = container.weatherTool.today(), load = load)
                return true
            }
            SessionAdjust.Decision.REDUCE -> {
                // Déjà proposée pour ce check-in : rien de plus.
                if (check.status == DailyCheckStatus.LOCAL && check.conversationId != null) return true
                if (container.db.races().on(check.date) != null) return false
                val (original, args, proposed) = session!!
                val reduced = WorkoutTransform.reduce(args) ?: return false
                val name = proposed.name.ifBlank { original.title }
                val signal = alerts.single()
                val conversationId = container.runner.newConversation(AgentMode.CHECKIN, trigger = "[Check-in] Signal faible au réveil : $signal. Séance du jour : $name.")
                container.db.messages().insert(
                    MessageEntity(
                        conversationId = conversationId,
                        role = Role.EVENT,
                        content = "Signal faible au réveil ($signal) : séance clé allégée de 25 % par l'app, sans IA. Valide la carte ou touche " +
                            "« Appliquer » sur la notification ; l'ancienne séance est à supprimer dans COROS. Écris au coach si tu préfères autre chose.",
                    ),
                )
                val oldId = SessionWhy.idInPlan(original.resultText)
                val actionId = container.db.actions().insert(
                    PendingActionEntity(
                        conversationId = conversationId,
                        toolCallId = "checkin-${check.date}",
                        toolName = original.toolName,
                        argumentsJson = reduced.toString(),
                        title = "Aujourd'hui : $name allégée",
                        before = name,
                        after = "Même séance, travail réduit de 25 % (répétitions ou bloc), échauffement et retour au calme inchangés.",
                        reason = "Signal faible au réveil : $signal. Règle de l'app, sans IA : une seule alerte et aucun ressenti négatif.",
                        replacesIdInPlan = oldId,
                        replacesLabel = "« $name » d'aujourd'hui" + (oldId?.let { " (idInPlan $it)" } ?: ""),
                    ),
                )
                container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL, conversationId = conversationId))
                Notifier.showAdjust(context, conversationId, actionId, name, signal)
                return true
            }
        }
    }

    private suspend fun askCoach(
        context: Context,
        container: AppContainer,
        check: DailyCheckEntity,
        wellness: WellnessEntity?,
        reasons: List<String>,
        load: List<String>,
        attempt: Int,
        timing: String?,
    ) {
        // Coach non appelable en tâche de fond (clé, accord d'envoi ou analyses automatiques) : les signaux seuls.
        if (!container.aiAllowed(background = true)) {
            container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
            val capped = "plafond de jetons du jour atteint, tu peux demander au coach dans l'app".takeIf { container.pausedByCap() }
            Notifier.showSignals(context, check, reasons, load, failure = capped, weather = container.weatherTool.today())
            return
        }
        if (attempt >= BackgroundTurn.MAX_ATTEMPTS) {
            // Tâche déjà arrêtée plusieurs fois pendant l'analyse : les signaux seuls, sans nouvel appel à l'IA.
            container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL))
            Notifier.showSignals(context, check, reasons, load, failure = INTERRUPTED, weather = container.weatherTool.today())
            return
        }
        var conversationId: Long? = null
        BackgroundTurn.run(
            turnKey(check.date),
            // Tâche arrêtée (limite de 10 min, veille, réseau) : check-in de nouveau à traiter au prochain essai.
            release = {
                conversationId?.let { container.runner.discardIfEmpty(it) }
                container.db.dailyChecks().upsert(check)
            },
        ) {
            coachTurn(context, container, check, wellness, reasons, load, timing) { conversationId = it }
        }
    }

    private suspend fun coachTurn(
        context: Context,
        container: AppContainer,
        check: DailyCheckEntity,
        wellness: WellnessEntity?,
        reasons: List<String>,
        load: List<String>,
        timing: String?,
        started: (conversationId: Long) -> Unit,
    ) {
        // Statut posé avant l'appel LLM pour éviter un double tour si plusieurs réponses arrivent.
        container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.COACH))
        val trigger = buildString {
            append(Prompts.CHECKIN_TRIGGER)
            append("\n\nSignaux relevés par l'app : ${reasons.joinToString(" ; ")}.")
            append("\nDonnées du jour : ${check.summary}.")
            if (load.isNotEmpty()) append("\nSignaux de charge : ${load.joinToString(" ; ") { it.removePrefix("Alerte : ").removePrefix("• ") }}.")
            wellness?.let { append("\nMon ressenti : ${CheckInDecision.describe(it)}.") }
            timing?.let { append("\n$it") }
            container.db.races().on(check.date)?.let { append("\nC'est le jour de ma course : ${RaceDetector.describe(it)}.") }
        }
        val conversationId = container.runner.newConversation(AgentMode.CHECKIN, trigger, hiddenTrigger = true)
        started(conversationId)
        container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.COACH, conversationId = conversationId))
        container.runner.run(conversationId, automatic = true)
        val reply = container.runner.visibleReply(conversationId)
        if (reply != null) {
            showCoachReply(context, container, conversationId, reply)
        } else {
            // Coach indisponible : les signaux remplacent « Analyse en cours… », la tâche de décision retentera.
            val reason = container.runner.lastError(conversationId) ?: "aucune réponse du coach"
            container.runner.discardIfEmpty(conversationId)
            container.db.dailyChecks().upsert(check.copy(status = DailyCheckStatus.LOCAL, conversationId = null))
            Notifier.showSignals(context, check, reasons, load, failure = reason, weather = container.weatherTool.today())
            throw IllegalStateException("Analyse du coach indisponible : $reason")
        }
    }
}
