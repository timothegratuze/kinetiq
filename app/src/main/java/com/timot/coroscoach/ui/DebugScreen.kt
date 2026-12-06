package com.timot.coroscoach.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.BlockReview
import com.timot.coroscoach.agent.CoachBench
import com.timot.coroscoach.agent.ContextSize
import com.timot.coroscoach.agent.CorosProbe
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.McpCorosTools
import com.timot.coroscoach.data.ExportWriter
import com.timot.coroscoach.data.PrivateExports
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.SchemaSanitizer
import com.timot.coroscoach.mcp.ToolCatalog
import com.timot.coroscoach.work.DebriefFlow
import com.timot.coroscoach.work.KeyWeatherFlow
import com.timot.coroscoach.work.LegSwitchFlow
import com.timot.coroscoach.work.Notifier
import com.timot.coroscoach.work.RaceFlow
import com.timot.coroscoach.work.SundayFlow
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.Space

private val pretty = Json { prettyPrint = true }

/**
 * Passage du banc d'essai, dans la portée de l'app : il continue si l'on quitte l'écran. Le rapport (athlète fictif,
 * aucune donnée réelle) est copié dans Téléchargements/CoachCOROS ; les scores servent de référence au passage suivant.
 */
object BenchRun {
    data class State(val running: Boolean, val text: String)

    val state = kotlinx.coroutines.flow.MutableStateFlow<State?>(null)

    fun start(container: AppContainer, context: android.content.Context) {
        if (state.value?.running == true) return
        val app = context.applicationContext
        state.value = State(true, "Préparation…")
        container.appScope.launch {
            state.value = runCatchingCancellable {
                val settings = container.settings.current()
                val specs = McpCorosTools(container.mcp, container.snapshot).tools().orEmpty()
                val previous = CoachBench.loadScores(app)
                val results = CoachBench.scenarios.mapIndexed { i, s ->
                    state.value = State(true, "Scénario ${i + 1}/${CoachBench.scenarios.size} : ${s.title}…")
                    CoachBench.play(app, container.llm, specs, settings, s)
                }
                val now = java.time.LocalDateTime.now()
                val header = "Banc d'essai du coach, ${now.toLocalDate()} ${now.toLocalTime().withNano(0)} · principal ${settings.llmModel}" +
                    (if (specs.isEmpty()) " · sans outils COROS (non connecté)" else "")
                val text = CoachBench.report(results, header, previous)
                CoachBench.saveScores(app, CoachBench.scores(results))
                val name = "banc-coach-${now.toLocalDate()}-${"%02d%02d".format(now.hour, now.minute)}.txt"
                val where = ExportWriter.write(app, name, text)
                ExportWriter.pruneReports(app)
                State(false, text.lineSequence().take(2).joinToString("\n") + "\nRapport complet : $where")
            }.getOrElse { State(false, "Échec du banc d'essai : ${it.message}") }
        }
    }
}

/** Étiquette « IA » : l'action déclenche un appel au modèle (couleurs du bandeau d'avertissement). */
@Composable
private fun AiTag() {
    Text(
        "IA",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.background(MaterialTheme.colorScheme.tertiaryContainer, KShapes.pill).padding(horizontal = Space.s, vertical = Space.xxs),
    )
}

/** Bouton d'action, suivi de l'étiquette « IA » quand [ai] : l'action appelle réellement le modèle. */
@Composable
private fun ToolAction(ai: Boolean = false, button: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        button()
        if (ai) AiTag()
    }
}

/** Outils : journal technique, tâches de fond lancées à la demande, outils COROS réels et leurs schémas, mesures du coach. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DebugScreen(container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var tools by remember { mutableStateOf<List<Tool>>(emptyList()) }
    var output by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    val runLog by remember(50) { container.db.runLog().observeRecent(50) }.collectAsStateWithLifecycle(emptyList())
    val benchState by BenchRun.state.collectAsStateWithLifecycle()
    var hasProbe by remember { mutableStateOf(PrivateExports.latest(context, PrivateExports.PROBE_PREFIX) != null) }
    // Copie de la dernière sonde (données de santé brutes) là où l'athlète la choisit.
    val probeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val probe = PrivateExports.latest(context, PrivateExports.PROBE_PREFIX)
        if (uri == null || probe == null) return@rememberLauncherForActivityResult
        scope.launch {
            output = runCatchingCancellable {
                withContext(Dispatchers.IO) { PrivateExports.copyTo(context, probe, uri) }
                "Sonde copiée."
            }.getOrElse { "Copie impossible : ${it.message}" }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Outils") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(Space.screen),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            // Bloc de tête : ce que coûtent ces écrans.
            item {
                // Carte du thème (pas d'aplat ambre) : l'étiquette elle-même sert de légende.
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        AiTag()
                        Text(
                            "Les outils marqués IA consomment des appels à l'IA.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            item {
                CollapsibleCard("Journal technique", caption = "${runLog.size} dernières tâches de fond", initiallyOpen = true) {
                    if (runLog.isEmpty()) Text("Aucune tâche exécutée pour l'instant.", style = MaterialTheme.typography.bodySmall)
                    runLog.forEach { entry ->
                        val time = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.FRENCH).format(java.util.Date(entry.at))
                        Column(Modifier.fillMaxWidth().padding(vertical = Space.xxs)) {
                            Text(
                                "$time · ${entry.task} · ${entry.status} (${entry.durationMs / 1000} s)",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (entry.status.startsWith("ok") || entry.status == "ignoré") {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                            entry.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
            // Tâches lancées tout de suite, comme à leur heure : elles finissent par leur notification.
            // Étiquette IA : bilans hebdo et du mois, bilan de bloc (un tour de coach chacun). Le check-in et le brief de la
            // semaine n'ont pas d'étiquette : sans IA par défaut, l'appel au modèle n'est que conditionnel.
            item {
                SectionCard(spacing = Space.s) {
                    Text("Tests (notification)", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ToolAction { RunNowButton(AgentMode.CHECKIN, "Check-in", "Check-in") }
                        ToolAction(ai = true) { RunNowButton(AgentMode.WEEKLY, "Bilan hebdo", "Bilan hebdo") }
                        ToolAction(ai = true) { RunNowButton(AgentMode.MONTHLY, "Bilan du mois", "Bilan du mois") }
                        ToolAction {
                            OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                                scope.launch {
                                    output = "Recherche de la dernière séance…"
                                    output = runCatchingCancellable { DebriefFlow.debriefLatest(context, container) }.fold(
                                        onSuccess = { d -> d?.let { "Notification envoyée : ${it.title}" } ?: "Aucune séance course/vélo sur 7 jours" },
                                        onFailure = { "Échec : ${it.message}" },
                                    )
                                }
                            }) { Text("Débrief dernière séance") }
                        }
                        ToolAction {
                            OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                                scope.launch {
                                    output = "Lecture du calendrier COROS et de la météo…"
                                    output = runCatchingCancellable {
                                        val warnings = KeyWeatherFlow.check(context, container)
                                        if (warnings.isEmpty()) "Pas de séance clé gênée par la météo demain."
                                        else warnings.joinToString("\n") { KeyWeather.describe(it, LocalDate.now()) }
                                    }.getOrElse { "Échec : ${it.message}" }
                                }
                            }) { Text("Météo de demain") }
                        }
                        // Commutation jambes de la séance clé de demain, sans dédoublonnage (notification comprise).
                        ToolAction {
                            OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                                scope.launch {
                                    output = "Lecture du calendrier COROS et de la muscu…"
                                    output = runCatchingCancellable {
                                        when (val r = LegSwitchFlow.check(container, LocalDate.now().plusDays(1), force = true)) {
                                            is LegSwitchFlow.Result.Proposed -> {
                                                Notifier.showLegSwitch(context, r)
                                                "Proposé (${r.kind}) : ${r.text}"
                                            }
                                            is LegSwitchFlow.Result.Refused -> "Aucune commutation possible :\n" + r.reasons.joinToString("\n")
                                            LegSwitchFlow.Result.NoConflict -> "Pas de séance clé demain sur des jambes chargées."
                                            LegSwitchFlow.Result.NoSchedule -> "Calendrier COROS illisible."
                                            LegSwitchFlow.Result.RaceDay -> "Course prévue demain : pas de commutation."
                                            LegSwitchFlow.Result.Unwell -> "Douleur ou ressenti négatif déclaré aujourd'hui : pas de commutation, le coach d'abord."
                                            is LegSwitchFlow.Result.AlreadyProposed -> "Déjà proposé : ${r.key}"
                                        }
                                    }.getOrElse { "Échec : ${it.message}" }
                                }
                            }) { Text("Jambes demain") }
                        }
                        // Bilan de fin de bloc de la dernière course A ou B passée qui en clôt un (discussion, sans notification).
                        ToolAction(ai = true) {
                            OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                                scope.launch {
                                    output = "Recherche de la dernière course qui clôt un bloc…"
                                    output = runCatchingCancellable {
                                        val races = container.db.races().all()
                                        val race = races.filter { it.date < LocalDate.now().toString() && BlockReview.period(it, races) != null }.maxByOrNull { it.date }
                                        if (race == null) {
                                            "Aucune course A ou B passée ne clôt un bloc d'au moins 4 semaines."
                                        } else {
                                            val existing = race.blockReviewConversationId?.takeIf { container.db.conversations().get(it) != null }
                                            if (existing == null) container.runner.launch(RaceFlow.startBlockReview(container, race))
                                            "Bilan de bloc ${if (existing == null) "lancé" else "déjà fait"} : ${race.name} (${BlockReview.period(race, races)?.label}). La discussion est sur l'accueil."
                                        }
                                    }.getOrElse { "Échec : ${it.message}" }
                                }
                            }) { Text("Bilan de bloc") }
                        }
                        // Brief du dimanche à la demande (semaine qui commence ; lundi : celle du jour), notification comprise.
                        // Marqué IA : il lance le bilan hebdo (un tour du coach) si celui de la semaine n'est pas fait.
                        ToolAction(ai = true) {
                            OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                                scope.launch {
                                    output = runCatchingCancellable { SundayFlow.prepare(context, container, LocalDate.now()) }.getOrElse { "Échec : ${it.message}" }
                                }
                            }) { Text("Brief de la semaine") }
                        }
                    }
                    Text(
                        "Check-in : notification en quelques secondes (sans IA). Bilans : ≈ 20-40 s (Gemini), la discussion apparaît sur l'accueil. Bilan de bloc : dernière course A ou B passée qui clôt un bloc, sans notification.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SectionCard(spacing = Space.s) {
                    Text("COROS et coach", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                        scope.launch {
                            output = "Construction de l'instantané…"
                            output = runCatchingCancellable { container.snapshot.get(force = true) ?: "COROS indisponible" }
                                .getOrElse { "Échec : ${it.message}" }
                        }
                    }) { Text("Instantané") }
                    // Réponses brutes des outils de détail et de santé (sans IA) : gardées dans l'app, copie à la demande ;
                    // puis la liste des outils annoncés, avec leur schéma COROS et celui envoyé à l'IA.
                    OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                        scope.launch {
                            output = "Sonde COROS en cours (une douzaine d'appels)…"
                            output = runCatchingCancellable {
                                val text = CorosProbe.run(container.mcp, container.db)
                                PrivateExports.write(context, "${PrivateExports.PROBE_PREFIX}${LocalDate.now()}.txt", text)
                                PrivateExports.prune(context, PrivateExports.PROBE_PREFIX, PrivateExports.PROBE_KEEP, ".txt")
                                hasProbe = true
                                tools = container.mcp.listTools()
                                "Sonde gardée dans l'app (${text.length / 1024} Ko) : « Enregistrer la sonde » en fait une copie où tu veux. " +
                                    "${tools.size} outils COROS ci-dessous (touche-en un pour ses schémas)."
                            }.getOrElse { "Échec : ${it.message}" }
                        }
                    }) { Text("Sonder les données COROS") }
                    if (hasProbe) {
                        OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                            PrivateExports.latest(context, PrivateExports.PROBE_PREFIX)?.let { probeLauncher.launch(it.name) }
                        }) { Text("Enregistrer la sonde") }
                    }
                    // Sorties absentes du graphique d'efficacité : ce qui est gardé et chaque condition du calcul.
                    OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                        scope.launch {
                            output = "Relecture des courses récentes…"
                            output = runCatchingCancellable { CorosProbe.efficiency(container.mcp, container.db) }.getOrElse { "Échec : ${it.message}" }
                        }
                    }) { Text("Efficacité des footings récents") }
                    // Ce qui part à l'IA, par mode et par section, sans appel à l'IA ; copie dans Téléchargements/CoachCOROS.
                    OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), onClick = {
                        scope.launch {
                            output = "Mesure des requêtes…"
                            output = runCatchingCancellable {
                                val modes = listOf(
                                    AgentMode.CHAT to "Discussion",
                                    AgentMode.CHECKIN to "Check-in",
                                    AgentMode.DEBRIEF to "Débrief",
                                    AgentMode.WEEKLY to "Bilan hebdo",
                                    AgentMode.MONTHLY to "Bilan du mois",
                                    AgentMode.RACE to "Briefing",
                                    AgentMode.PLAN to "Plan",
                                )
                                val reports = modes.map { (mode, label) -> label to container.agent.measure(mode) }
                                val days = 14
                                val sizes = container.db.messages().toolResultSizes(System.currentTimeMillis() - days * 86_400_000L)
                                val captions = container.db.messages().recentCaptions(10)
                                val text = buildString {
                                    appendLine("Taille des requêtes au coach, ${LocalDate.now()} (premier appel d'une nouvelle discussion ; jetons estimés à ${ContextSize.CHARS_PER_TOKEN.toInt()} caractères par jeton).")
                                    appendLine()
                                    reports.forEach { (label, r) -> appendLine(ContextSize.summary(label, r)) }
                                    appendLine()
                                    appendLine(ContextSize.detail("Détail · Discussion", reports[0].second))
                                    appendLine()
                                    appendLine(ContextSize.detail("Détail · Check-in", reports[1].second))
                                    appendLine()
                                    appendLine(ContextSize.toolResults(sizes, days))
                                    appendLine()
                                    appendLine("Jetons réels des dernières réponses :")
                                    if (captions.isEmpty()) appendLine("  aucune")
                                    captions.forEach { appendLine("  - $it") }
                                }.trim()
                                val where = ExportWriter.write(context, "taille-requetes-${LocalDate.now()}.txt", text)
                                ExportWriter.pruneReports(context)
                                "$text\n\nEnregistré : $where"
                            }.getOrElse { "Échec : ${it.message}" }
                        }
                    }) { Text("Mesurer les requêtes au coach") }
                    // Scénarios fixes sur un athlète fictif (base à part, faux COROS) : seuls les appels à l'IA sont réels.
                    ToolAction(ai = true) {
                        OutlinedButton(modifier = Modifier.heightIn(min = Space.touch), enabled = benchState?.running != true, onClick = { BenchRun.start(container, context) }) {
                            Text("Banc d'essai du coach (${CoachBench.scenarios.size} scénarios)")
                        }
                    }
                    benchState?.let { b ->
                        Text(b.text, style = MaterialTheme.typography.bodySmall, color = if (b.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            output?.let { text ->
                item {
                    SectionCard {
                        SelectionContainer {
                            Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
            items(tools, key = { it.name }) { tool ->
                val kind = ToolCatalog.classify(tool)
                SectionCard(onClick = { expanded = if (expanded == tool.name) null else tool.name }, onClickLabel = "Voir le schéma", spacing = Space.xs) {
                    Text("${tool.name} · ${kind.name}", style = MaterialTheme.typography.titleSmall)
                    tool.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = if (expanded == tool.name) 50 else 2) }
                    if (expanded == tool.name) {
                        val raw = CorosProbe.rawSchema(tool)
                        val sanitized = SchemaSanitizer.forTool(tool.inputSchema.properties, tool.inputSchema.required, tool.inputSchema.defs)
                        SelectionContainer {
                            Text(
                                "Schéma MCP :\n" + pretty.encodeToString(JsonObject.serializer(), raw) +
                                    "\n\nEnvoyé au LLM :\n" + pretty.encodeToString(JsonObject.serializer(), sanitized),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}
