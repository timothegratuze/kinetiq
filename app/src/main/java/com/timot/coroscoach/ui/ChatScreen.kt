package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import com.timot.coroscoach.agent.ActionSummary
import com.timot.coroscoach.agent.LocalTools
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.agent.Starters
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.ChatLabels
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.Events
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import kotlinx.coroutines.launch
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.Space

/** Exemples de l'écran vide d'une discussion : un toucher préremplit le message, rien ne part seul. */
private val EXAMPLES = listOf("Comment s'est passée ma semaine ?", "Je suis crevé, adapte la séance de demain")

internal sealed interface ChatItem {
    val key: String

    data class Message(val message: MessageEntity) : ChatItem {
        override val key = "m${message.id}"
    }

    data class Tools(val firstId: Long, val names: List<String>) : ChatItem {
        override val key = "t$firstId"
    }

    data class Action(val action: PendingActionEntity) : ChatItem {
        override val key = "a${action.id}"
    }

    /** Propositions d'un même tour du coach (au moins deux), validées ensemble. */
    data class Batch(val actions: List<PendingActionEntity>) : ChatItem {
        override val key = "b${actions.first().id}"
    }
}

internal fun buildItems(messages: List<MessageEntity>, actions: List<PendingActionEntity>): List<ChatItem> {
    val items = mutableListOf<Pair<Long, ChatItem>>()
    var pendingTools: MutableList<String>? = null
    var toolsStart = 0L
    var toolsTime = 0L
    fun flushTools() {
        pendingTools?.let { items += toolsTime to ChatItem.Tools(toolsStart, it.distinct()) }
        pendingTools = null
    }
    messages.forEach { m ->
        when {
            m.role == Role.TOOL -> {
                if (pendingTools == null) {
                    pendingTools = mutableListOf()
                    toolsStart = m.id
                    toolsTime = m.createdAt
                }
                m.toolName?.let { pendingTools!!.add(it) }
            }
            m.hidden -> Unit
            else -> {
                flushTools()
                items += m.createdAt to ChatItem.Message(m)
            }
        }
    }
    flushTools()
    actions.groupBy { it.batchId ?: -it.id }.values.forEach { group ->
        items += group.first().createdAt to (if (group.size >= 2) ChatItem.Batch(group) else ChatItem.Action(group.single()))
    }
    return items.sortedBy { it.first }.map { it.second }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    container: AppContainer,
    conversationId: Long,
    onBack: () -> Unit,
    initialDraft: String? = null,
    /** Écran « Données envoyées » : sans accord d'envoi, le coach ne répond pas. */
    openData: () -> Unit = {},
) {
    // Flux Room créés une fois par discussion (pas une nouvelle requête à chaque recomposition).
    val conversation by remember(conversationId) { container.db.conversations().observe(conversationId) }.collectAsStateWithLifecycle(null)
    val messages by remember(conversationId) { container.db.messages().observe(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val actions by remember(conversationId) { container.db.actions().observe(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val running by container.runner.running.collectAsStateWithLifecycle()
    val busy = conversationId in running
    val stoppable by container.runner.stoppable.collectAsStateWithLifecycle()
    val items = remember(messages, actions) { buildItems(messages, actions) }
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf(initialDraft.orEmpty()) }
    // Discussion ouverte avec un brouillon (agenda) puis quittée sans envoi : on ne la garde pas.
    val activity = LocalActivity.current
    DisposableEffect(conversationId) {
        onDispose {
            // Recréation de l'activité (changement de configuration) : la discussion reste ouverte, on ne la supprime pas.
            if (activity?.isChangingConfigurations == true) return@onDispose
            container.appScope.launch { container.runner.discardIfUnused(conversationId) }
        }
    }
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    val info = conversation?.let { Starters.info(AgentMode.fromKind(it.kind), it.title) }

    // Suivi du bas : un nouvel élément ramène en bas sauf si l'athlète a fait défiler la liste et s'est arrêté plus
    // haut (relecture non interrompue) ; revenir en bas, envoyer un message ou relancer reprend le suivi.
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        // Seul un défilement au doigt compte : celui de l'app (animation, parfois coupée par l'élément suivant) ne change rien.
        var dragged = false
        launch { listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true } }
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                dragged = false
                follow = !listState.canScrollForward
            }
        }
    }
    LaunchedEffect(items.size) {
        // Bilan du mois : les graphiques occupent le premier élément de la liste.
        val offset = if (conversation?.kind == ConversationKind.MONTHLY) 1 else 0
        if (items.isNotEmpty() && follow) listState.animateScrollToItem(items.lastIndex + offset)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(conversation?.title ?: "Discussion", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            info?.let { ModeBanner(it, settings, Modifier.padding(start = Space.m, end = Space.m, top = Space.s)) }
            if (conversation?.focus != null) {
                Text(
                    "Le coach voit les données de l'écran ${conversation!!.title.removePrefix("Question · ")}.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Space.l, end = Space.l, top = Space.s),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                if (conversation?.kind == ConversationKind.MONTHLY) {
                    item(key = "monthly-charts") { MonthlyCharts(container, conversation!!) }
                }
                if (items.isEmpty() && !busy) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                            Text(
                                if (conversation?.focus != null) {
                                    "Pose ta question : le coach a sous les yeux les données de l'écran ${conversation!!.title.removePrefix("Question · ")}."
                                } else {
                                    "Pose ta question au coach, ou pars d'un exemple :"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (conversation?.focus == null && input.isBlank()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                    EXAMPLES.forEach { example -> SuggestionChip(onClick = { input = example }, label = { Text(example) }) }
                                }
                            }
                        }
                    }
                }
                // Tour interrompu (quota, réseau, COROS) : relance en un tap dans la carte de l'échec, sans retaper le message.
                val failed = (items.lastOrNull() as? ChatItem.Message)?.message
                    ?.let { it.role == Role.EVENT && (Events.isFailure(it.content) || it.content == Events.STOPPED) } == true
                items(items, key = { it.key }) { item ->
                    when (item) {
                        is ChatItem.Message -> MessageBubble(
                            item.message,
                            showModel = settings?.showTechDetails == true,
                            onRetry = if (failed && !busy && item === items.last()) {
                                {
                                    follow = true
                                    container.runner.launch(conversationId)
                                }
                            } else null,
                        )
                        is ChatItem.Tools -> ToolsRow(item.names, technical = settings?.showTechDetails == true)
                        is ChatItem.Action -> ActionCard(
                            action = item.action,
                            enabled = !busy,
                            onApprove = { container.runner.approve(item.action.id) },
                            onReject = { container.runner.reject(item.action.id) },
                            onResolve = { applied -> container.runner.resolveUnknown(item.action.id, applied) },
                        )
                        is ChatItem.Batch -> BatchCard(
                            actions = item.actions,
                            enabled = !busy,
                            onApprove = { ids, excluded -> container.runner.approveBatch(ids, excluded) },
                            onApproveOne = { container.runner.approve(it) },
                            onReject = { container.runner.reject(it) },
                            onResolve = { id, applied -> container.runner.resolveUnknown(id, applied) },
                        )
                    }
                }
                if (busy) {
                    item {
                        Text(
                            "Le coach réfléchit…",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                // Réponses suggérées sous la dernière réponse du coach : elles préremplissent le message, rien ne part seul.
                val lastIsReply = (items.lastOrNull() as? ChatItem.Message)?.message?.role == Role.ASSISTANT
                val suggestions = conversation?.kind?.let(ChatLabels::suggestions).orEmpty()
                if (lastIsReply && !busy && suggestions.isNotEmpty() && input.isBlank()) {
                    item(key = "suggestions") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                            verticalArrangement = Arrangement.spacedBy(Space.xs),
                        ) {
                            suggestions.forEach { s -> SuggestionChip(onClick = { input = s }, label = { Text(s) }) }
                        }
                    }
                }
            }
            // Accord d'envoi des données absent : rien ne partirait, dit avant que l'athlète écrive pour rien.
            val consentMissing = settings?.aiConsent == false
            if (consentMissing) {
                Column(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.s)) {
                    Text(
                        "Le coach ne peut pas répondre : tu n'as pas accepté l'envoi de tes données au fournisseur d'IA.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = openData, modifier = Modifier.heightIn(min = Space.touch)) { Text("Voir « Données envoyées »") }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(Space.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Message au coach") },
                    maxLines = 5,
                )
                if (conversationId in stoppable) {
                    IconButton(onClick = { container.runner.stop(conversationId) }) {
                        Icon(Icons.Filled.Stop, contentDescription = "Arrêter la réponse")
                    }
                } else {
                    IconButton(
                        enabled = input.isNotBlank() && !busy && !consentMissing,
                        onClick = {
                            follow = true
                            container.runner.send(conversationId, input.trim())
                            input = ""
                        },
                    ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Envoyer") }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: MessageEntity, showModel: Boolean, onRetry: (() -> Unit)? = null) {
    val text = message.content.orEmpty()
    when (message.role) {
        Role.USER -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = KShapes.bubbleMine,
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                SelectionContainer { Text(text, Modifier.padding(Space.m)) }
            }
        }
        // Réponse arrêtée par l'athlète, dernier élément de la discussion : discret, relance possible.
        Role.EVENT -> if (onRetry != null && text == Events.STOPPED) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false).padding(start = Space.xs),
                )
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = Space.touch)) { Text("Relancer le coach") }
            }
            // Échec à relancer ([onRetry], dernier élément de la discussion) : carte visible, icône et bouton dedans.
        } else if (onRetry != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = KShapes.field,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Icon(Icons.Filled.Warning, contentDescription = null)
                        // Préfixe unique : un échec d'une ancienne version (symbole d'avertissement) ne double pas l'icône.
                        Text(Events.FAILURE + Events.cause(text), style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedButton(onClick = onRetry) { Text("Relancer le coach") }
                }
            }
        } else {
            // Seuls les échecs en rouge ; les traces d'écriture (mémoire, profil, courses, COROS) restent discrètes.
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = if (Events.isFailure(text)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xs),
            )
        }
        else -> Column {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = KShapes.bubbleCoach,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    MarkdownText(text, Modifier.padding(Space.m))
                }
            }
            // Modèle ayant répondu (routage léger / principal / approfondi, ou secours MiMo). Le secours est toujours
            // signalé, même sans les détails techniques : les données sont parties chez un autre fournisseur.
            val viaFallback = message.model?.contains("(secours)") == true
            message.model?.takeIf { showModel || viaFallback }?.let {
                Text(
                    if (showModel) "via $it" else "Réponse du fournisseur de secours (${it.substringBefore(" · ")})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Space.s, top = Space.xxs),
                )
            }
        }
    }
}

/** Ce que le coach a consulté, en clair ; les noms d'outils seulement avec les détails techniques (Réglages). */
@Composable
private fun ToolsRow(names: List<String>, technical: Boolean) {
    AssistChip(
        onClick = {},
        leadingIcon = { Icon(Icons.Filled.Build, contentDescription = null) },
        label = { Text(if (technical) names.joinToString(", ") else ChatLabels.tools(names), style = MaterialTheme.typography.labelSmall, maxLines = 2) },
    )
}

/**
 * Proposition d'écriture COROS. Dans l'ordre : ce qui part vraiment, les points de vigilance, la décision ; le résumé
 * du coach et les arguments bruts sont repliés sous les boutons (la décision ne demande pas de défiler).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionCard(
    action: PendingActionEntity,
    enabled: Boolean,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onResolve: (applied: Boolean) -> Unit,
) {
    // Lu dans les arguments réels de l'outil : c'est ce qui sera exécuté, quoi que dise le résumé.
    val real = remember(action.id) { ActionSummary.lines(action.toolName, action.argumentsJson, action.title) }
    // Écriture dans l'app (profil, charpente) plutôt que dans COROS : mêmes boutons, libellés propres.
    val local = action.toolName in LocalTools.NEEDS_APPROVAL
    // Outil sans lecture en clair ou affichage incomplet : le détail s'ouvre d'office, pour ne pas décider à l'aveugle.
    var showDetails by rememberSaveable(action.id) { mutableStateOf(real.isEmpty() || ActionSummary.incomplete(real)) }
    val (statusLabel, statusColor) = when (action.status) {
        ActionStatus.PENDING -> "À valider" to MaterialTheme.colorScheme.tertiary
        ActionStatus.EXECUTING -> (if (local) "Application…" else "Envoi à COROS…") to MaterialTheme.colorScheme.secondary
        ActionStatus.EXECUTED -> (if (local) "Appliqué ✓" else "Appliqué dans COROS ✓") to MaterialTheme.colorScheme.primary
        ActionStatus.REJECTED -> "Refusé" to MaterialTheme.colorScheme.onSurfaceVariant
        ActionStatus.UNKNOWN -> "Issue inconnue" to MaterialTheme.colorScheme.error
        else -> "Échec" to MaterialTheme.colorScheme.error
    }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("Proposition #${action.id} · $statusLabel", style = MaterialTheme.typography.labelMedium, color = statusColor)
            Text(action.title, style = MaterialTheme.typography.titleMedium)
            if (real.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, KShapes.field).padding(Space.m),
                    verticalArrangement = Arrangement.spacedBy(Space.xxs),
                ) {
                    Text(
                        if (local) "CE QUI CHANGE DANS L'APP" else "CE QUI PART VERS COROS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(real.first(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    real.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (local) {
                        // Avant / après calculés par l'app, pas rédigés par le coach : lisibles sans ouvrir le détail.
                        action.before?.let { LabeledText("Avant", it) }
                        action.after?.let { LabeledText("Après", it) }
                    }
                }
            }
            action.replacesLabel?.let { LabeledText("À supprimer à la main dans COROS une fois validée", it) }
            action.warnings?.let { warnings ->
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer, KShapes.field).padding(Space.m),
                    verticalArrangement = Arrangement.spacedBy(Space.xxs),
                ) {
                    Text("POINTS DE VIGILANCE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    warnings.lines().forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer) }
                }
            }
            if (action.status == ActionStatus.FAILED || action.status == ActionStatus.EXECUTED || action.status == ActionStatus.UNKNOWN) {
                action.resultText?.let {
                    Text(it.take(300), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            when (action.status) {
                ActionStatus.PENDING -> FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Button(onClick = onApprove, enabled = enabled) { Text(if (local) "Appliquer" else "Envoyer à COROS") }
                    OutlinedButton(onClick = onReject, enabled = enabled) { Text("Refuser") }
                }
                ActionStatus.FAILED -> TextButton(onClick = onApprove, enabled = enabled) { Text("Réessayer") }
                // Envoi parti sans réponse : seul un coup d'œil dans COROS dit s'il faut renvoyer (sinon doublon).
                ActionStatus.UNKNOWN -> Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(
                        "COROS n'a pas confirmé. Regarde dans l'app COROS si la modification y est avant de la renvoyer.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Button(onClick = { onResolve(true) }, enabled = enabled) { Text("Elle y est") }
                        OutlinedButton(onClick = { onResolve(false) }, enabled = enabled) { Text("Absente : renvoyer") }
                    }
                }
                else -> Unit
            }
            TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Masquer le détail" else "Voir le détail") }
            if (showDetails) {
                // Écriture dans l'app : l'avant / après est déjà affiché plus haut, et il ne vient pas du coach.
                if (!local) {
                    if (action.before != null || action.after != null || action.reason != null) {
                        Text("Résumé du coach", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    action.before?.let { LabeledText("Avant", it) }
                    action.after?.let { LabeledText("Après", it) }
                    action.reason?.let { LabeledText("Pourquoi", it) }
                }
                Text("Arguments complets", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Text(
                        "${action.toolName}\n${action.argumentsJson}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

/**
 * Propositions d'un même tour : une ligne par séance (case à cocher tant qu'elle attend), dépliable en carte complète
 * (arguments, résumé, vigilance, issue inconnue) ; un toucher envoie les cochées et refuse les autres.
 */
@Composable
internal fun BatchCard(
    actions: List<PendingActionEntity>,
    enabled: Boolean,
    onApprove: (ids: List<Long>, excluded: Set<Long>) -> Unit,
    onApproveOne: (Long) -> Unit,
    onReject: (Long) -> Unit,
    onResolve: (id: Long, applied: Boolean) -> Unit,
) {
    var excluded by rememberSaveable { mutableStateOf(emptySet<Long>()) }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmReject by rememberSaveable { mutableStateOf(false) }
    val pending = actions.filter { it.status == ActionStatus.PENDING }
    if (confirmReject && pending.isNotEmpty()) {
        // Un refus ne se reprend pas : une semaine entière peut avoir demandé jusqu'à 30 min au modèle approfondi.
        ConfirmDialog(
            title = if (pending.size > 1) "Refuser les ${pending.size} propositions ?" else "Refuser cette proposition ?",
            text = "Rien ne part vers COROS. Pour les retrouver, il faudra les redemander au coach.",
            confirmLabel = "Refuser",
            onConfirm = { pending.forEach { onReject(it.id) } },
            onDismiss = { confirmReject = false },
        )
    }
    val chosen = pending.count { it.id !in excluded }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(
                "${actions.size} propositions · " + if (pending.isEmpty()) "traitées" else "${pending.size} à valider",
                style = MaterialTheme.typography.labelMedium,
                color = if (pending.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary,
            )
            actions.forEach { action ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = if (open == action.id) "Masquer le détail" else "Voir le détail") { open = if (open == action.id) null else action.id }) {
                    if (action.status == ActionStatus.PENDING) {
                        Checkbox(
                            checked = action.id !in excluded,
                            onCheckedChange = { on -> excluded = if (on) excluded - action.id else excluded + action.id },
                            enabled = enabled,
                            modifier = Modifier.semantics { contentDescription = "Envoyer « ${action.title} »" },
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(action.title, style = MaterialTheme.typography.titleSmall)
                        val line = remember(action.id) {
                            val real = ActionSummary.lines(action.toolName, action.argumentsJson, action.title)
                            // Le titre est rédigé par le coach : le nom réellement envoyé est montré à côté.
                            listOfNotNull(
                                real.firstOrNull(),
                                real.firstOrNull { it.startsWith("Date : ") }?.removePrefix("Date : "),
                                real.firstOrNull { it.startsWith("Nom : ") }?.removePrefix("Nom : ")?.let { "« $it »" },
                                "affichage incomplet, ouvre le détail".takeIf { ActionSummary.incomplete(real) },
                            ).joinToString(" · ").ifEmpty { null }
                        }
                        val status = when (action.status) {
                            ActionStatus.PENDING -> null
                            ActionStatus.EXECUTING -> "envoi à COROS…"
                            ActionStatus.EXECUTED -> "appliqué dans COROS"
                            ActionStatus.REJECTED -> "refusé"
                            ActionStatus.UNKNOWN -> "issue inconnue : à vérifier"
                            else -> "échec"
                        }
                        val warnings = action.warnings?.lines()?.size ?: 0
                        Text(
                            listOfNotNull(line, status, if (warnings > 0) "$warnings point(s) de vigilance" else null).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (open == action.id) {
                    ActionCard(
                        action = action,
                        enabled = enabled,
                        onApprove = { onApproveOne(action.id) },
                        onReject = { onReject(action.id) },
                        onResolve = { applied -> onResolve(action.id, applied) },
                    )
                }
            }
            if (pending.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Button(
                        onClick = { onApprove(pending.map { it.id }, pending.map { it.id }.filter { it in excluded }.toSet()) },
                        enabled = enabled && chosen > 0,
                    ) { Text(if (chosen == pending.size) "Tout envoyer ($chosen)" else "Envoyer la sélection ($chosen)") }
                    OutlinedButton(onClick = { confirmReject = true }, enabled = enabled) { Text("Tout refuser") }
                }
            }
        }
    }
}

@Composable
private fun LabeledText(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
