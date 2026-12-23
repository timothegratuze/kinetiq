package com.timot.coroscoach.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkManager
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.auth.CorosAuthState
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.ModelPrices
import com.timot.coroscoach.llm.RoutingLlmProvider
import com.timot.coroscoach.work.WorkScheduler
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import java.time.LocalDate

internal val DAYS = listOf("Lun", "Mar", "Mer", "Jeu", "Ven", "Sam", "Dim")

/**
 * État partagé des sections de Réglages : brouillon affiché ([s]) et façons de l'enregistrer.
 * [edit] : modifié, enregistré par « Enregistrer les modèles » ; [persistNow] : enregistré tout de suite ;
 * [applyNow] : enregistré et tâches replanifiées.
 */
internal class SettingsState(
    val container: AppContainer,
    val s: Settings,
    val stored: Settings?,
    val saved: Boolean,
    val edit: ((Settings) -> Settings) -> Unit,
    val persistNow: ((Settings) -> Settings) -> Unit,
    val applyNow: ((Settings) -> Settings) -> Unit,
    val updateDraft: ((Settings) -> Settings) -> Unit,
    val setDraft: (Settings) -> Unit,
    val markSaved: () -> Unit,
)

/** Pages de Réglages : la principale, puis les sous-pages (état local à l'écran, pas de route de navigation). */
private enum class SettingsPage(val title: String) {
    MAIN("Réglages"),
    CONNECTIONS("Connexions et clés"),
    WEATHER("Météo et agenda"),
    MODELS("Modèles IA"),
    BACKUP("Sauvegarde"),
    DATA("Données envoyées"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, openDebug: () -> Unit, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val stored by container.settings.flow.collectAsStateWithLifecycle(null)
    var draft by remember { mutableStateOf<Settings?>(null) }
    var saved by remember { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }

    LaunchedEffect(stored) { if (draft == null) draft = stored }
    val s = draft ?: return

    val st = SettingsState(
        container = container,
        s = s,
        stored = stored,
        saved = saved,
        edit = { transform ->
            draft = transform(s)
            saved = false
        },
        // Portée de l'app : l'écriture aboutit même si l'écran se ferme juste après (heure validée en quittant).
        persistNow = { change ->
            draft = change(s)
            container.appScope.launch { container.settings.update(change) }
        },
        // Les interrupteurs s'appliquent tout de suite (planification ou annulation des tours automatiques).
        applyNow = { change ->
            draft = change(s)
            val app = context.applicationContext
            container.appScope.launch {
                container.settings.update(change)
                WorkScheduler.apply(app, container.settings.current(), replace = true)
            }
        },
        updateDraft = { change -> draft = draft?.let(change) },
        setDraft = { draft = it },
        markSaved = { saved = true },
    )
    // URL et modèles ne sont écrits que par « Enregistrer les modèles » : quitter la page des modèles, ou l'écran, avec
    // un écart demande confirmation ; l'abandon remet le brouillon des modèles aux valeurs enregistrées.
    val storedNow = stored
    val dirty = storedNow != null && storedNow.modelFields() != s.modelFields()
    val back = rememberDiscardGuard(dirty) {
        if (page == SettingsPage.MAIN) {
            onBack?.invoke()
        } else {
            storedNow?.let { origin -> draft = draft?.withModelFieldsOf(origin) }
            saved = false
            page = SettingsPage.MAIN
        }
    }
    // Sans écart à perdre, le geste retour d'une sous-page ramène à la page principale.
    BackHandler(enabled = page != SettingsPage.MAIN && !dirty) { page = SettingsPage.MAIN }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page.title) },
                navigationIcon = {
                    if (onBack != null || page != SettingsPage.MAIN) {
                        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") }
                    }
                },
            )
        },
    ) { padding ->
        // Une position de défilement par page : une sous-page s'ouvre toujours en haut.
        key(page) {
            Column(
                Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (page) {
                    SettingsPage.MAIN -> MainPage(st, openDebug) { page = it }
                    SettingsPage.CONNECTIONS -> ConnectionSettings(st)
                    SettingsPage.WEATHER -> WeatherAgendaSettings(st)
                    SettingsPage.MODELS -> ModelSettings(st)
                    SettingsPage.BACKUP -> BackupSettings(st)
                    SettingsPage.DATA -> DataSentContent(container, s, st.persistNow)
                }
            }
        }
    }
}

/** Réglages du brouillon ([SettingsState.edit]) : modèles IA et de secours, enregistrés ensemble par un bouton. */
private fun Settings.modelFields() = listOf(
    llmBaseUrl, llmLightModel, llmModel, llmPlanModel, reasoningEffort,
    fallbackBaseUrl, fallbackLightModel, fallbackModel, fallbackPlanModel,
)

/**
 * Champs modèles de [origin], le reste de ces réglages conservé : remet le brouillon aux valeurs enregistrées, ou
 * enregistre les modèles du brouillon sans écraser les autres réglages.
 */
internal fun Settings.withModelFieldsOf(origin: Settings) = copy(
    llmBaseUrl = origin.llmBaseUrl,
    llmLightModel = origin.llmLightModel,
    llmModel = origin.llmModel,
    llmPlanModel = origin.llmPlanModel,
    reasoningEffort = origin.reasoningEffort,
    fallbackBaseUrl = origin.fallbackBaseUrl,
    fallbackLightModel = origin.fallbackLightModel,
    fallbackModel = origin.fallbackModel,
    fallbackPlanModel = origin.fallbackPlanModel,
)

/** Page principale : état des connexions, rendez-vous du coach, puis la liste des sous-pages et des outils. */
@Composable
private fun MainPage(st: SettingsState, openDebug: () -> Unit, open: (SettingsPage) -> Unit) {
    val s = st.s
    ConnectionsBlock(st) { open(SettingsPage.CONNECTIONS) }

    SectionCard(spacing = 10.dp) {
        SectionTitle("Rendez-vous du coach")
        TaskSettings(st)
    }

    SectionCard(spacing = 10.dp) {
        WeekShapeSettings(st)
    }

    SectionCard(spacing = 0.dp) {
        ListRow(title = "Données envoyées", caption = dataSentCaption(s), onClick = { open(SettingsPage.DATA) })
        RowDivider()
        ListRow(title = "Connexions et clés", caption = "Région COROS, connexion, clé Gemini, test", onClick = { open(SettingsPage.CONNECTIONS) })
        RowDivider()
        ListRow(title = "Météo et agenda", caption = "Lieu : ${s.weatherPlaceName}, agenda du téléphone, widget", onClick = { open(SettingsPage.WEATHER) })
        RowDivider()
        ListRow(title = "Modèles IA", caption = "Modèles Gemini, réflexion, secours MiMo, consommation", onClick = { open(SettingsPage.MODELS) })
        RowDivider()
        ListRow(title = "Sauvegarde", caption = "Export, import, export auto, conservation", onClick = { open(SettingsPage.BACKUP) })
        RowDivider()
        // Outils de développement (sonde, données brutes, déclencheurs) : visibles en build debug ou avec les détails techniques.
        if (com.timot.coroscoach.BuildConfig.DEBUG || s.showTechDetails) {
            ListRow(
                title = "Outils",
                caption = "Journal technique, tâches lancées à la demande, sonde et mesures COROS",
                onClick = openDebug,
            )
        } else {
            ListRow(title = "Outils", caption = "Active les détails techniques pour accéder aux outils.")
        }
        RowDivider()
        SwitchRow(
            "Détails techniques des discussions",
            s.showTechDetails,
            { v -> st.applyNow { it.copy(showTechDetails = v) } },
            caption = "Noms des outils, modèle et jetons sous chaque réponse",
        )
    }
}

/** Bloc de tête : état de COROS, de la clé IA et des notifications ; un tap ouvre ce qui permet de corriger. */
@Composable
private fun ConnectionsBlock(st: SettingsState, openConnections: () -> Unit) {
    val container = st.container
    val context = LocalContext.current
    val auth by container.corosAuth.state.collectAsStateWithLifecycle()
    val hasKey by container.secure.has(SecureStore.LLM_API_KEY).collectAsStateWithLifecycle(false)
    var notificationsOn by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    // Relu au retour des réglages Android : l'autorisation a pu changer pendant ce temps.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val problem = MaterialTheme.colorScheme.error

    SectionCard(spacing = 0.dp) {
        SectionTitle("Connexions", Modifier.padding(bottom = 4.dp))
        ListRow(
            title = "COROS",
            value = when (auth) {
                CorosAuthState.Connected -> "Connecté"
                CorosAuthState.Connecting -> "Connexion en cours…"
                CorosAuthState.Disconnected -> "Non connecté"
                is CorosAuthState.Error -> "Erreur"
            },
            valueColor = if (auth == CorosAuthState.Connected || auth == CorosAuthState.Connecting) MaterialTheme.colorScheme.onSurfaceVariant else problem,
            onClick = openConnections,
        )
        RowDivider()
        ListRow(
            title = "Clé IA (Gemini)",
            value = if (hasKey) "Enregistrée" else "Absente",
            valueColor = if (hasKey) MaterialTheme.colorScheme.onSurfaceVariant else problem,
            onClick = openConnections,
        )
        RowDivider()
        if (notificationsOn) {
            ListRow(title = "Notifications", value = "Activées")
        } else {
            ListRow(
                title = "Notifications",
                caption = "Touche pour les autoriser dans les réglages Android",
                value = "Bloquées",
                valueColor = problem,
                onClick = {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
            )
        }
    }
}

/** Résultat du test d'un fournisseur : nombre de modèles et modèles configurés introuvables. */
/**
 * Test d'un fournisseur : appel réel de chaque modèle configuré (en parallèle, 30 s maximum chacun), puis
 * modèles texte de la clé avec leurs prix. [show] reçoit le compte rendu à chaque réponse.
 */
internal suspend fun modelReport(
    container: AppContainer,
    light: String,
    main: String,
    deep: String,
    useFallback: Boolean,
    show: (String) -> Unit,
) = coroutineScope {
    val configured = listOf("léger" to light, "principal" to main, "approfondi" to deep)
    var available: Result<List<String>>? = null
    val probes = mutableMapOf<String, Result<RoutingLlmProvider.Probe>>()
    fun refresh() = show(ModelPrices.report(available, configured, probes.toMap(), LocalDate.now()))
    refresh()
    launch {
        available = runCatchingCancellable { withTimeout(RoutingLlmProvider.PROBE_TIMEOUT_MS) { container.llm.listModels(useFallback) } }
        refresh()
    }
    configured.map { it.second }.distinct().forEach { model ->
        launch {
            val timeout = if (model == deep) RoutingLlmProvider.DEEP_PROBE_TIMEOUT_MS else RoutingLlmProvider.PROBE_TIMEOUT_MS
            probes[model] = container.llm.probe(model, useFallback, timeout)
            refresh()
        }
    }
}

@Composable
internal fun RunNowButton(mode: AgentMode, shortLabel: String, label: String) {
    val context = LocalContext.current
    val infos by remember(mode) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WorkScheduler.runNowName(mode))
    }.collectAsStateWithLifecycle(emptyList())
    val busy = infos.any { !it.state.isFinished }
    OutlinedButton(enabled = !busy, modifier = Modifier.heightIn(min = 48.dp), onClick = { WorkScheduler.runNow(context, mode) }) {
        Text(if (busy) "$shortLabel en cours…" else label)
    }
}

/** Clé API : clavier « mot de passe », sans correction ni mémorisation par le clavier. */
internal val SECRET_KEYBOARD = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done)

@Composable
internal fun NumberField(value: Int, range: IntRange, onChange: (Int) -> Unit) {
    // Saisie libre pendant la frappe ; validée (et replanifiée) une seule fois : touche OK ou sortie du champ.
    var text by remember { mutableStateOf(value.toString().padStart(2, '0')) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(value) { if (!focused) text = value.toString().padStart(2, '0') }
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onChange)
    fun commit() {
        val v = text.toIntOrNull()?.takeIf { it in range }
        if (v != null && v != latestValue) latestOnChange(v)
        text = (v ?: latestValue).toString().padStart(2, '0')
    }
    // Écran quitté le champ encore actif : la saisie n'est pas perdue.
    DisposableEffect(Unit) { onDispose { if (focused) commit() } }
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = text,
        onValueChange = { v -> text = v.filter(Char::isDigit).take(2) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        modifier = Modifier.width(64.dp).onFocusChanged { state ->
            if (focused && !state.isFocused) commit()
            focused = state.isFocused
        },
    )
}
