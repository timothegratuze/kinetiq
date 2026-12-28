package com.timot.coroscoach

import com.timot.coroscoach.agent.ActivityDetailSync
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.timot.coroscoach.agent.AgentRunner
import com.timot.coroscoach.agent.CoachAgent
import com.timot.coroscoach.agent.ContextSnapshot
import com.timot.coroscoach.agent.DashboardSync
import com.timot.coroscoach.agent.SwimSync
import com.timot.coroscoach.agent.LocalTools
import com.timot.coroscoach.agent.McpCorosTools
import com.timot.coroscoach.agent.ReadinessParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.StrengthInspector
import com.timot.coroscoach.agent.RaceFinder
import com.timot.coroscoach.agent.SessionLabeler
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthPrograms
import com.timot.coroscoach.agent.StrengthLabeler
import com.timot.coroscoach.agent.StrengthSync
import com.timot.coroscoach.auth.CorosAuth
import com.timot.coroscoach.data.BackupManager
import com.timot.coroscoach.data.AiUsage
import com.timot.coroscoach.data.AutomaticAi
import com.timot.coroscoach.data.GymStore
import com.timot.coroscoach.data.ModelAliases
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.SettingsRepository
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.TodayReadings
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.llm.LlmEndpoint
import com.timot.coroscoach.llm.LlmUrl
import com.timot.coroscoach.llm.ModelSet
import com.timot.coroscoach.llm.OpenAiCompatClient
import com.timot.coroscoach.llm.RoutingConfig
import com.timot.coroscoach.llm.RoutingLlmProvider
import com.timot.coroscoach.mcp.CorosMcpClient
import com.timot.coroscoach.weather.OpenMeteoWeatherTool
import com.timot.coroscoach.weather.WeatherService
import com.timot.coroscoach.widget.WidgetStore
import com.timot.coroscoach.widget.WidgetUpdater
import com.timot.coroscoach.work.AgendaFlow
import com.timot.coroscoach.work.SundayFlow
import com.timot.coroscoach.work.DeepWork
import com.timot.coroscoach.work.HrAnomalyFlow
import com.timot.coroscoach.work.RunTracker
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime

/**
 * Injection de dépendances manuelle (appli mono-module, mono-utilisateur).
 * [secure] et [engine] : tests seulement (stockage sans Keystore, faux serveurs COROS et IA).
 * [clock] : horloge des tâches de fond, de l'instantané COROS et du coach (fixée par les tests).
 * [corosRetryDelayMs] : pause avant le nouvel essai d'une lecture COROS (nulle dans les tests).
 */
class AppContainer(
    context: Context,
    val secure: SecureStore = SecureStore(context),
    engine: HttpClientEngine? = null,
    val clock: Clock = LiveZoneClock,
    corosRetryDelayMs: (Throwable) -> Long = { CorosMcpClient.defaultRetryDelayMs(it) },
) {
    private val appContext = context.applicationContext

    /** Jour courant selon [clock] : une tâche le lit une fois et le transmet, pas de second appel à minuit passé. */
    fun today(): LocalDate = LocalDate.now(clock)

    fun now(): LocalDateTime = LocalDateTime.now(clock)

    /**
     * Exception non rattrapée dans une coroutine de l'app (bouton de notification, réglage…) : notée au journal technique
     * et signalée, au lieu de fermer l'app.
     */
    private val uncaught = CoroutineExceptionHandler { _, e ->
        // Secrets masqués partout ; journal Android en debug seulement (adb, rapport de bug).
        val detail = TechLog.describe(e)
        if (BuildConfig.DEBUG) Log.e("Kinetiq", "Exception non rattrapée : " + TechLog.redact(e.stackTraceToString()))
        Handler(Looper.getMainLooper()).post { Toast.makeText(appContext, "Erreur inattendue : ${detail.take(120)}", Toast.LENGTH_LONG).show() }
        appScope.launch {
            techLog.note("Tâche de l'app", "erreur", detail)
            RunTracker(appContext, "Tâche de l'app").failed(detail)
        }
    }

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + uncaught)

    val settings = SettingsRepository(context)
    val db = CoachDatabase.build(context)

    private val http = HttpClient(engine ?: OkHttp.create()) {
        expectSuccess = false
        // Une redirection emmènerait clé ou jeton vers un autre hôte : jamais suivie, elle remonte en erreur.
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 180_000
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 180_000
        }
    }

    /** Journal technique hors tâches de fond (connexion COROS, erreurs COROS, premier plan). */
    val techLog = TechLog(db)
    val corosAuth = CorosAuth(secure, settings, http, appScope, techLog)
    val mcp = CorosMcpClient(corosAuth, settings, techLog, engine, corosRetryDelayMs)
    val llm = RoutingLlmProvider(OpenAiCompatClient(http), config = {
        val s = settings.current()
        val primaryKey = secure.get(SecureStore.LLM_API_KEY)?.trim().orEmpty()
        val fallbackKey = secure.get(SecureStore.FALLBACK_API_KEY)?.trim().orEmpty()
        RoutingConfig(
            primary = primaryKey.takeIf { it.isNotEmpty() }?.let {
                LlmEndpoint(if (LlmUrl.isGemini(s.llmBaseUrl)) "Gemini" else "LLM", s.llmBaseUrl, it)
            },
            primaryModels = ModelSet(light = s.llmLightModel, main = s.llmModel, deep = s.llmPlanModel),
            fallback = fallbackKey.takeIf { it.isNotEmpty() && !RoutingLlmProvider.isForbiddenKey(it, s.allowTokenPlan) }?.let {
                LlmEndpoint("MiMo", s.fallbackBaseUrl, it)
            },
            fallbackModels = ModelSet(light = s.fallbackLightModel, main = s.fallbackModel, deep = s.fallbackPlanModel),
            consent = s.aiConsent,
        )
    }, onUsage = { model, r ->
        db.aiUsage().add(
            today().toString(), model,
            prompt = r.promptTokens?.toLong() ?: 0, cached = r.cachedTokens?.toLong() ?: 0, output = r.outputTokens?.toLong() ?: 0,
            automatic = currentCoroutineContext()[AutomaticAi] != null,
        )
    })
    /** Modèles réels derrière les alias « -latest », pour chiffrer la consommation. */
    val modelAliases = ModelAliases(context) { llm.servedModel(it) }

    /** Séance de muscu en cours à la salle. */
    val gym = GymStore.of(context.applicationContext)

    /** Dernière récup COROS lue (accueil). */
    val readings = TodayReadings.of(context.applicationContext)
    val snapshot = ContextSnapshot(mcp, db, onRefresh = { sections ->
        sections[SnapshotSection.RECOVERY]?.let(ReadinessParser::recovery)?.let(readings::save)
    }, clock = clock)
    val strengthSync = StrengthSync(mcp, db)
    val details = ActivityDetailSync(mcp, db)
    val syncMemo = SyncMemo.of(context.applicationContext)
    val dashboardSync = DashboardSync(
        snapshot, db, strengthSync, syncMemo, details,
        formVersion = { settings.current().runningFormVersion },
        setFormVersion = { v -> settings.update { it.copy(runningFormVersion = v) } },
        swim = SwimSync(mcp, db),
    )
    val backup = BackupManager(db, settings)
    val weatherService = WeatherService(http)
    val weatherTool = OpenMeteoWeatherTool(weatherService, settings)
    private val strengthLabeler = StrengthLabeler(db, strengthSync::fetchLaps) { StrengthInspector.findOn(snapshot, it) }
    /** Saisie rapide d'un exercice de muscu (Suivi › Récup). */
    val strengthEntry = StrengthEntry(db, strengthLabeler)
    val strengthPrograms = StrengthPrograms(db)
    private val sessionLabeler = SessionLabeler(db) { details.fetch(it, force = true) }
    private val raceFinder = RaceFinder(db, { snapshot.fetch(SnapshotSection.ACTIVITIES, it) }, dashboardSync::storeActivities, syncMemo)
    val localTools = LocalTools(db, weatherTool, strengthLabeler, sessionLabeler, raceFinder) { snapshot.get(force = true) }
    /** Conversations dont le modèle approfondi prépare la réponse (service de premier plan tant que non vide). */
    val deepRuns = MutableStateFlow<Set<Long>>(emptySet())
    private val deepStarts = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    /** Outils COROS du coach (lecture, liste des outils), aussi pour le correcteur hors discussion (échange de jours). */
    val corosTools = McpCorosTools(mcp, snapshot)
    val agent = CoachAgent(
        llm, corosTools, db, { settings.current() }, localTools,
        weather = { weatherTool.summary() },
        runTemperatures = { HrAnomalyFlow.temperatures(this, it) },
        clock = { ZonedDateTime.now(this@AppContainer.clock) },
        // Agenda relu au brief du dimanche (semaine en cours et suivante) ; sans brief, lecture du téléphone comme avant.
        agenda = { SundayFlow.agenda(db, today()) ?: AgendaFlow.summary(context.applicationContext, settings.current()) },
        deepActivity = { conversationId, active ->
            deepRuns.update { if (active) it + conversationId else it - conversationId }
            if (active) {
                deepStarts[conversationId] = System.currentTimeMillis()
                DeepWork.start(context.applicationContext)
            } else {
                // Réponse rapide : l'athlète est sans doute encore dans la discussion, pas de notification.
                val started = deepStarts.remove(conversationId) ?: 0L
                if (System.currentTimeMillis() - started >= 30_000L) DeepWork.notifyDone(context.applicationContext, conversationId)
            }
        },
    )
    val widgetStore = WidgetStore(context)
    val runner = AgentRunner(
        appScope,
        db,
        agent,
        writeCoros = { name, args -> mcp.callTool(name, args, idempotent = false) },
        invalidateCache = {
            snapshot.invalidate()
            agent.invalidateCaches()
        },
        // Séance modifiée dans COROS : le widget se réactualise.
        onCorosChanged = { WidgetUpdater.requestRefresh(context.applicationContext) },
        log = techLog,
        clock = clock,
    )

    /** Clé LLM présente et COROS connecté. */
    suspend fun isReady(background: Boolean = false): Boolean = aiAllowed(background) && corosAuth.hasSession()

    /**
     * Le coach peut-il être appelé ? Clé IA présente et envoi des données accepté (« Données envoyées ») ; en tâche de
     * fond ([background]), il faut aussi que les analyses automatiques aient été activées et que le plafond de jetons du
     * jour ne soit pas atteint ([aiCapReached]).
     */
    suspend fun aiAllowed(background: Boolean): Boolean {
        if (!secure.has(SecureStore.LLM_API_KEY).first()) return false
        val s = settings.current()
        if (!s.aiConsent || !background) return s.aiConsent
        if (!s.autoAi) return false
        return !aiCapReached()
    }

    /** Seul le plafond du jour empêche une analyse automatique : elle est à reporter, pas à abandonner. */
    suspend fun pausedByCap(): Boolean = aiAllowed(background = false) && settings.current().autoAi && aiCapReached()

    /** Plafond du jour atteint par les seules analyses automatiques : ce que l'athlète demande n'y compte pas. */
    suspend fun aiCapReached(): Boolean =
        AiUsage.reached(db.aiUsage().automaticOn(today().toString()), settings.current().aiDailyCap)
}
