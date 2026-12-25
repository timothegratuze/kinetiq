package com.timot.coroscoach.work

import com.timot.coroscoach.agent.ActivityDetailParser
import com.timot.coroscoach.agent.ActivityDetailSync
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import com.timot.coroscoach.data.SecretUnavailableException
import com.timot.coroscoach.data.runCatchingCancellable
import java.util.concurrent.TimeUnit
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
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.R
import com.timot.coroscoach.agent.ActivityRecord
import com.timot.coroscoach.agent.ActivityRecordsParser
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.HrAnomaly
import com.timot.coroscoach.agent.KeySession
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.ChatLabels
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.db.Role
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Tâche du soir (22 h par défaut), un seul réveil : séances course/vélo du jour et de la veille (RPE), courses et
 * briefing J-2, agenda et météo du lendemain, widget ([EveningFlow]). Sans LLM, sauf le briefing.
 */
class ActivityWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, "Tâche du soir")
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
        val s = container.settings.current()
        if (!s.debriefEnabled && !s.eveningEnabled) return log.skipped("débrief, courses, agenda et météo désactivés")
        return try {
            // Briefing de course (Argon, plusieurs minutes) : en premier plan pour ne pas être interrompu.
            log.ok(EveningFlow.run(applicationContext, container) { setForeground(getForegroundInfo()) })
        } catch (e: Exception) {
            log.error(e, runAttemptCount)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifier.foreground(applicationContext, Notifier.DEEP_PROGRESS_ID, "Briefing de course…", silent = true)
}

/** Applique le choix de l'athlète : séance enregistrée seule, ou débrief du coach (LLM). */
class DebriefDecisionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, "Débrief de séance")
        val container = (applicationContext as CoachApp).container
        val labelId = inputData.getString(KEY_LABEL) ?: return log.failed("séance manquante")
        return try {
            DebriefFlow.decide(
                applicationContext, container, labelId, inputData.getBoolean(KEY_ANALYZE, false), runAttemptCount,
                asked = inputData.getBoolean(KEY_ASKED, false),
            )
            log.ok(container.db.debriefs().get(labelId)?.let { "${it.title} : ${it.status}" })
        } catch (e: Exception) {
            log.error(e, runAttemptCount)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = Notifier.foreground(applicationContext, Notifier.DEBRIEF_PROGRESS_ID, "Débrief de séance…")

    companion object {
        const val KEY_LABEL = "label_id"
        const val KEY_ANALYZE = "analyze"

        /** Analyse demandée par l'athlète (bouton « Analyse IA »), et non décidée par un réglage. */
        const val KEY_ASKED = "asked"
    }
}

/** Boutons des notifications de séance : RPE rapide, puis choix de l'analyse IA. */
class DebriefActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val labelId = intent.getStringExtra(EXTRA_LABEL) ?: return
        val container = (context.applicationContext as CoachApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                val debrief = container.db.debriefs().get(labelId) ?: return@launch
                when (intent.action) {
                    ACTION_ANALYSIS -> DebriefFlow.choose(context, container, debrief, intent.getBooleanExtra(EXTRA_ANALYZE, false))
                    else -> {
                        val rpe = intent.getIntExtra(EXTRA_RPE, -1).takeIf { it in 1..10 } ?: return@launch
                        DebriefFlow.recordRpe(context, container, debrief, rpe)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.timot.coroscoach.DEBRIEF_RPE"
        const val ACTION_ANALYSIS = "com.timot.coroscoach.DEBRIEF_ANALYSIS"
        const val EXTRA_LABEL = "label_id"
        const val EXTRA_RPE = "rpe"
        const val EXTRA_ANALYZE = "analyze"
    }
}

object DebriefFlow {
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Séance encore en cours : sa fin est attendue 4 jours (le plus long des ultras), et cherchée jusqu'à 7 jours en arrière. */
    private const val LIVE_MAX_DAYS = 4L
    private const val LIVE_WINDOW_DAYS = 7L

    /** RPE rapide : on demande ensuite si l'athlète veut l'analyse IA (sauf réglage « toujours analyser »). */
    suspend fun recordRpe(context: Context, container: AppContainer, debrief: ActivityDebriefEntity, rpe: Int) {
        val withRpe = debrief.copy(rpe = rpe)
        // « Toujours analyser » est un envoi automatique : sans les analyses automatiques (« Données envoyées »),
        // l'athlète garde le choix, et son tap sur « Analyse IA » vaut demande.
        if (container.settings.current().debriefAll && container.aiAllowed(background = true)) {
            container.db.debriefs().upsert(withRpe)
            Notifier.showAnalysisStarted(context, withRpe)
            enqueueDecision(context, debrief.labelId, analyze = true)
        } else {
            container.db.debriefs().upsert(withRpe.copy(status = if (debrief.status == DebriefStatus.COACH) DebriefStatus.COACH else DebriefStatus.CHOICE))
            Notifier.showAnalysisChoice(context, withRpe, rpe)
        }
    }

    /** Choix de l'athlète (notification ou écran Débrief) : analyse IA ou séance enregistrée seule. */
    suspend fun choose(context: Context, container: AppContainer, debrief: ActivityDebriefEntity, analyze: Boolean) {
        if (analyze) {
            Notifier.showAnalysisStarted(context, debrief)
            enqueueDecision(context, debrief.labelId, analyze = true, asked = true)
        } else {
            if (debrief.status != DebriefStatus.COACH) container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.LOCAL))
            Notifier.showDebriefLocal(context, debrief, debrief.rpe, missingKey = false)
        }
    }

    /** [asked] : analyse demandée par l'athlète lui-même (bouton), pas par le réglage « toujours analyser ». */
    fun enqueueDecision(context: Context, labelId: String, analyze: Boolean, asked: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<DebriefDecisionWorker>()
            .setInputData(
                workDataOf(
                    DebriefDecisionWorker.KEY_LABEL to labelId,
                    DebriefDecisionWorker.KEY_ANALYZE to analyze,
                    DebriefDecisionWorker.KEY_ASKED to asked,
                ),
            )
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            // Coach indisponible (quota, réseau) : nouvel essai 5 puis 10 min plus tard.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("debrief_$labelId", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Interroge COROS (hier + aujourd'hui) et notifie chaque nouvelle séance course/vélo.
     * Premier passage (table vide) : tout est marqué « déjà vu » pour ne pas notifier l'historique.
     * Les autres sports (salle, padel…) sont enregistrés sans notification.
     */
    suspend fun scan(context: Context, container: AppContainer): Int = scanNew(context, container, notify = true).size

    /**
     * Comme [scan], renvoie les nouvelles séances course/vélo. [notify] false (« Récupérer ma séance ») : aucune
     * notification, l'app ouvre l'écran Débrief ; un ressenti déjà saisi dans COROS y est prérempli.
     */
    suspend fun scanNew(context: Context, container: AppContainer, notify: Boolean): List<ActivityDebriefEntity> {
        val today = container.today()
        // Séance encore en cours à la dernière lecture (course de plus d'un jour, montre resynchronisée tard) : relue même
        // partie avant hier, sinon elle finirait sans débrief ni résultat de course.
        val live = container.syncMemo.live()?.takeIf { (day, _) -> !day.isBefore(today.minusDays(LIVE_WINDOW_DAYS)) }
        val back = live?.let { ChronoUnit.DAYS.between(it.first, today).toInt() } ?: 0
        val text = container.snapshot.fetch(SnapshotSection.ACTIVITIES, DateWindow(-maxOf(1, back), 0)) ?: return emptyList()
        runCatchingCancellable {
            container.dashboardSync.storeActivities(text)
            container.syncMemo.mark(com.timot.coroscoach.data.SyncMemo.Kind.ACTIVITIES)
        }
        val known = container.db.debriefs().allIds().toSet()
        val firstRun = known.isEmpty()
        val days = setOf(today.toString(), today.minusDays(1).toString())
        val news = mutableListOf<ActivityDebriefEntity>()
        val records = ActivityRecordsParser.parse(text)
        var running: ActivityRecord? = null
        records.forEach { record ->
            if (record.labelId in known) {
                if (record.date in days) refreshMeasures(container, record)
                return@forEach
            }
            val recent = record.date in days || record.labelId == live?.second
            // Détail COROS des séances du jour et de la veille (tous sports) : charge, effets, ressenti, tours.
            val reading = if (recent) readDetail(container, record) else null
            // Encore en cours sur la montre : distance et durée partielles, sous le même identifiant que la séance finie.
            // Rien n'est noté (ni débrief, ni résultat de course) : la prochaine lecture la prendra comme nouvelle. Vue en
            // cours la dernière fois et fiche illisible aujourd'hui : on ne sait pas si elle est finie, même attente. Au-delà
            // de quelques jours, COROS n'aura jamais la fin : notée avec ce qu'il a.
            val unfinished = reading is ActivityDetailSync.Reading.InProgress ||
                record.labelId == live?.second && reading !is ActivityDetailSync.Reading.Done
            if (unfinished && record.date >= today.minusDays(LIVE_MAX_DAYS).toString()) {
                running = record
                return@forEach
            }
            val isStrength = record.isStrength
            val alreadyEntered = isStrength && container.db.strength().on(record.date).any { StrengthParser.labels(it).isNotEmpty() }
            val freshRunOrBike = !firstRun && record.isRunOrBike && recent
            val freshStrength = !firstRun && isStrength && recent && !alreadyEntered
            val fresh = freshRunOrBike || freshStrength
            val race = if (record.isRunOrBike) container.db.races().on(record.date) else null
            val entity = ActivityDebriefEntity(
                labelId = record.labelId,
                date = record.date,
                sport = record.sport,
                sportType = record.sportType,
                title = record.title,
                stats = record.stats(),
                details = record.block,
                keySession = if (record.isRunOrBike) race != null || KeySession.matches(record) else false,
                status = if (fresh) DebriefStatus.AWAITING else DebriefStatus.BASELINE,
            )
            container.db.debriefs().upsert(entity)
            race?.let { recordRaceResult(container, it, record) }
            val detail = (reading as? ActivityDetailSync.Reading.Done)?.detail
            if (freshStrength) {
                if (notify) Notifier.showStrengthPrompt(context, entity)
                news += entity
            } else if (freshRunOrBike) {
                val corosRpe = ActivityDetailParser.rpe(detail?.perceivedEffort)
                when {
                    !notify -> {
                        val shown = if (corosRpe != null) entity.copy(rpe = corosRpe, status = DebriefStatus.CHOICE).also { container.db.debriefs().upsert(it) } else entity
                        news += shown
                        return@forEach
                    }
                    race != null -> Notifier.showRaceDebriefPrompt(context, entity, race)
                    // Ressenti déjà saisi dans COROS : pas de question, on passe directement au choix de l'analyse.
                    corosRpe != null -> recordRpe(context, container, entity, corosRpe)
                    else -> Notifier.showDebriefPrompt(context, entity)
                }
                news += entity
            }
        }
        // Séance suivie que COROS n'a pas rendue cette fois : elle reste suivie.
        val followed = running
        when {
            followed != null -> container.syncMemo.markLive(LocalDate.parse(followed.date), followed.labelId)
            records.any { it.labelId == live?.second } -> container.syncMemo.markLive()
        }
        return news
    }

    private suspend fun readDetail(container: AppContainer, record: ActivityRecord, force: Boolean = false): ActivityDetailSync.Reading? =
        container.db.metrics().activity(record.labelId)?.let { runCatchingCancellable { container.details.read(it, force) }.getOrNull() }

    /**
     * Séance déjà notée dont COROS donne maintenant d'autres mesures (lue une première fois avant la fin, ou corrigée dans
     * l'app COROS) : chiffres, fiche, tours, séries et résultat de course relus. Le ressenti, la note et l'analyse du
     * coach ne changent pas. COROS sans réponse (fiche ou séries) : rien ne change, nouvel essai à la prochaine lecture.
     */
    private suspend fun refreshMeasures(container: AppContainer, record: ActivityRecord) {
        val debrief = container.db.debriefs().get(record.labelId) ?: return
        if (debrief.stats == record.stats()) return
        if (readDetail(container, record, force = true) !is ActivityDetailSync.Reading.Done) return
        if (record.isStrength) {
            val reread = runCatchingCancellable { container.strengthSync.enrich(since = record.date, reread = setOf(record.labelId)) }.getOrDefault(0)
            if (reread == 0) return
        }
        container.db.debriefs().setMeasures(record.labelId, record.stats(), record.block)
        if (record.isRunOrBike) container.db.races().on(record.date)?.takeIf { it.debriefLabelId == record.labelId }?.let { recordRaceResult(container, it, record) }
    }

    /** Bouton de test : notifie la dernière séance course/vélo (7 j) ; une séance déjà connue garde son RPE, sa note et son débrief. */
    suspend fun debriefLatest(context: Context, container: AppContainer): ActivityDebriefEntity? {
        val text = container.snapshot.fetch(SnapshotSection.ACTIVITIES, DateWindow(-6, 0)) ?: return null
        val record = ActivityRecordsParser.parse(text).filter { it.isRunOrBike }.maxByOrNull { it.date } ?: return null
        // Séance déjà connue (RPE, note, débrief du coach) : renvoyée telle quelle, jamais remise à zéro par le test.
        container.db.debriefs().get(record.labelId)?.let { known ->
            val knownRace = container.db.races().on(record.date)
            if (knownRace != null) Notifier.showRaceDebriefPrompt(context, known, knownRace) else Notifier.showDebriefPrompt(context, known)
            return known
        }
        val entity = ActivityDebriefEntity(
            labelId = record.labelId,
            date = record.date,
            sport = record.sport,
            sportType = record.sportType,
            title = record.title,
            stats = record.stats(),
            details = record.block,
            keySession = KeySession.matches(record),
            status = DebriefStatus.AWAITING,
        )
        container.db.debriefs().upsert(entity)
        val race = container.db.races().on(record.date)
        race?.let { recordRaceResult(container, it, record) }
        if (race != null) Notifier.showRaceDebriefPrompt(context, entity, race) else Notifier.showDebriefPrompt(context, entity)
        return entity
    }

    /** Temps, distance, allure et FC de la course, repris de l'activité COROS. */
    private suspend fun recordRaceResult(container: AppContainer, race: RaceEntity, record: ActivityRecord) {
        if (race.debriefLabelId != null && race.debriefLabelId != record.labelId) return
        container.db.races().update(
            race.copy(
                debriefLabelId = record.labelId,
                resultSeconds = record.durationSeconds,
                resultDistanceKm = RaceResults.distanceKm(record.distance),
                resultPace = record.pace ?: record.speed,
                resultAvgHr = record.avgHr,
            ),
        )
    }

    /**
     * Débrief du coach seulement si l'athlète l'a demandé ([analyze]) ; sinon séance enregistrée seule.
     * Déjà confié au coach → rien (pas de seconde analyse).
     */
    suspend fun decide(
        context: Context,
        container: AppContainer,
        labelId: String,
        analyze: Boolean,
        attempt: Int = 0,
        /** Analyse demandée par l'athlète (bouton « Analyse IA ») : la clé et l'accord d'envoi suffisent. */
        asked: Boolean = false,
    ) {
        var debrief = container.db.debriefs().get(labelId) ?: return
        val rpe = debrief.rpe
        if (debrief.status == DebriefStatus.COACH) {
            if (!BackgroundTurn.orphaned(container.runner, container.db, turnKey(labelId), debrief.conversationId)) return
            // Tour interrompu par la mort du processus : discussion vide écartée, débrief de nouveau à traiter.
            debrief.conversationId?.let { container.runner.discardIfEmpty(it) }
            val status = if (rpe != null) DebriefStatus.CHOICE else DebriefStatus.AWAITING
            debrief = debrief.copy(status = status, conversationId = null).also { container.db.debriefs().upsert(it) }
        }
        // Analyse décidée par un réglage : clé, accord d'envoi et analyses automatiques (« Données envoyées ») ;
        // demandée par l'athlète : la clé et l'accord suffisent.
        val allowed = container.aiAllowed(background = !asked)
        if (!analyze || !allowed) {
            container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.LOCAL))
            // Rappel de configuration seulement s'il manque la clé ou l'accord ; analyses automatiques coupées = choix.
            Notifier.showDebriefLocal(context, debrief, rpe, missingKey = analyze && !container.aiAllowed(background = false), capped = analyze && !asked && container.pausedByCap())
            return
        }
        if (attempt >= BackgroundTurn.MAX_ATTEMPTS) {
            // Tâche déjà arrêtée plusieurs fois pendant l'analyse : séance enregistrée seule, sans nouvel appel à l'IA.
            container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.LOCAL))
            Notifier.showDebriefLocal(context, debrief, rpe, missingKey = false, failure = "analyse du coach interrompue à plusieurs reprises")
            return
        }
        var conversationId: Long? = null
        BackgroundTurn.run(
            turnKey(labelId),
            // Tâche arrêtée (limite de 10 min, veille, réseau) : débrief de nouveau à traiter au prochain essai.
            release = {
                conversationId?.let { container.runner.discardIfEmpty(it) }
                container.db.debriefs().get(labelId)?.let { container.db.debriefs().upsert(it.copy(status = debrief.status, conversationId = null)) }
            },
        ) {
            coachTurn(context, container, debrief, rpe, automatic = !asked) { conversationId = it }
        }
    }

    private fun turnKey(labelId: String) = "debrief:$labelId"

    /**
     * « Enregistrer + analyse IA » depuis l'écran Débrief : la discussion est créée tout de suite et le tour part dans
     * l'app, pour l'ouvrir pendant que le coach réfléchit. Null sans clé API (séance enregistrée seule).
     * Analyse déjà confiée au coach (notification touchée juste avant) : sa discussion est renvoyée.
     */
    suspend fun analyzeNow(context: Context, container: AppContainer, debrief: ActivityDebriefEntity): Long? {
        // Demandée par l'athlète : la clé et l'accord d'envoi suffisent.
        if (!container.aiAllowed(background = false)) {
            if (debrief.status != DebriefStatus.COACH) container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.LOCAL))
            Notifier.showDebriefLocal(context, debrief, debrief.rpe, missingKey = true)
            return null
        }
        // « Analyse IA » touché dans la notification, tâche pas encore partie : on la remplace par le tour dans l'app.
        WorkManager.getInstance(context).cancelUniqueWork("debrief_${debrief.labelId}")
        val current = container.db.debriefs().get(debrief.labelId) ?: debrief
        if (current.status == DebriefStatus.COACH) current.conversationId?.let { return it }
        androidx.core.app.NotificationManagerCompat.from(context).cancel(Notifier.debriefId(debrief.labelId))
        val id = openCoach(container, current.copy(rpe = debrief.rpe, pain = debrief.pain, painNote = debrief.painNote, note = debrief.note), debrief.rpe)
        container.runner.launch(id)
        return id
    }

    /** « Enregistrer sans analyse » depuis l'écran Débrief : séance gardée seule, question de la notification retirée. */
    suspend fun keepLocal(context: Context, container: AppContainer, debrief: ActivityDebriefEntity) {
        if (debrief.status != DebriefStatus.COACH) container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.LOCAL))
        androidx.core.app.NotificationManagerCompat.from(context).cancel(Notifier.debriefId(debrief.labelId))
    }

    /** Discussion du débrief : message caché (séance, ressenti, course), débrief rattaché au coach. */
    private suspend fun openCoach(container: AppContainer, debrief: ActivityDebriefEntity, rpe: Int?): Long {
        val labelId = debrief.labelId
        container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.COACH))
        val planned = container.db.dailyChecks().get(debrief.date)?.todayWorkouts?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val race = container.db.races().on(debrief.date)?.takeIf { it.debriefLabelId == null || it.debriefLabelId == labelId }
        race?.takeIf { it.debriefLabelId == null }?.let { container.db.races().update(it.copy(debriefLabelId = labelId)) }
        val brief = race?.let { RaceFlow.briefExcerpt(container, it) }
        val detail = container.db.details().get(debrief.labelId)
        val hrAnomalyLine = if (!HrAnomaly.isAvailable) null else runCatchingCancellable {
            val debriefDate = LocalDate.parse(debrief.date)
            val recentActs = container.db.metrics().activitiesBetween(debriefDate.minusDays(30).toString(), debrief.date)
            val activity = recentActs.firstOrNull { it.labelId == labelId } ?: container.db.metrics().activity(labelId) ?: return@runCatchingCancellable null
            HrAnomalyFlow.assess(container, activity, recentActs, detail, race)?.summary
        }.getOrNull()
        val trigger = buildString {
            appendLine("[Débrief automatique] Séance réalisée :")
            // Titre choisi dans COROS : une donnée, qui ne peut pas imiter les bornes du contexte.
            appendLine(com.timot.coroscoach.agent.Prompts.neutralize(debrief.details))
            appendLine()
            appendLine("labelId : ${debrief.labelId} · sportType : ${debrief.sportType}")
            if (planned.isNotEmpty()) appendLine("Séance(s) prévue(s) ce jour-là : ${planned.joinToString(" + ")}")
            detail?.let { d ->
                ActivityDetailParser.describe(d).takeIf { it.isNotBlank() }?.let { appendLine("Fiche COROS : $it") }
                d.lapSummary.takeIf { it.isNotBlank() }?.let { appendLine("Analyse des tours (calculée par l'app) :\n$it") }
            }
            hrAnomalyLine?.let { appendLine("Anomalie FC (modèle personnel) : $it") }
            append(rpe?.let { "Mon RPE : $it/10" } ?: "RPE non renseigné")
            if (debrief.pain) append(" · douleur" + debrief.painNote.takeIf { it.isNotBlank() }?.let { " : $it" }.orEmpty())
            if (debrief.note.isNotBlank()) append(" · note : ${debrief.note}")
            if (race != null) {
                appendLine()
                appendLine()
                appendLine("C'est ma course : ${RaceDetector.describe(race)}.")
                RaceResults.feelings(race).takeIf { it.isNotBlank() }?.let { appendLine("Mon ressenti de course : $it.") }
                brief?.let { appendLine("Briefing d'avant-course (extrait) :\n$it") }
                append(
                    "Débrief de course : compare au plan d'allure kilomètre par kilomètre (queryActivityLapData), " +
                        "analyse la gestion (départ, régularité, finish, FC) en tenant compte de mon ressenti, puis replanifie la reprise " +
                        "des 3 à 5 prochains jours selon la distance et mon RPE (propositions à valider). " +
                        "Termine en appelant save_race_lessons (race_id ${race.id}) avec 3 leçons maximum, concrètes et réutilisables pour les prochaines courses.",
                )
            }
        }
        val conversationId = container.runner.newConversation(
            AgentMode.DEBRIEF,
            trigger,
            hiddenTrigger = true,
            title = ChatLabels.debriefTitle(race?.let { RaceLabels.shortName(it.name) } ?: debrief.title, debrief.date),
        )
        container.db.debriefs().upsert(debrief.copy(status = DebriefStatus.COACH, conversationId = conversationId))
        return conversationId
    }

    private suspend fun coachTurn(
        context: Context,
        container: AppContainer,
        debrief: ActivityDebriefEntity,
        rpe: Int?,
        automatic: Boolean,
        started: (conversationId: Long) -> Unit,
    ) {
        val labelId = debrief.labelId
        val race = container.db.races().on(debrief.date)?.takeIf { it.debriefLabelId == null || it.debriefLabelId == labelId }
        val conversationId = openCoach(container, debrief, rpe)
        started(conversationId)
        container.runner.run(conversationId, automatic = automatic)
        val reply = container.runner.visibleReply(conversationId)
        if (reply != null) {
            val summary = reply.lineSequence().map { it.trim().trim('*', '#', ' ') }.firstOrNull { it.isNotBlank() } ?: reply
            val label = if (race != null) "Débrief de course" else "Débrief"
            Notifier.show(context, conversationId, "$label : ${debrief.title}", summary.take(140), reply.take(600), Notifier.debriefId(labelId))
        } else {
            val reason = container.runner.lastError(conversationId) ?: "aucune réponse du coach"
            container.runner.discardIfEmpty(conversationId)
            container.db.debriefs().get(labelId)?.let { container.db.debriefs().upsert(it.copy(status = debrief.status, conversationId = null)) }
            Notifier.showDebriefLocal(context, debrief, rpe, missingKey = false, failure = reason)
            throw IllegalStateException("Débrief du coach indisponible : $reason")
        }
    }
}
