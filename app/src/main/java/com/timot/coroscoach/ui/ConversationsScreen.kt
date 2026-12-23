package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.BlockReview
import com.timot.coroscoach.agent.Starters
import com.timot.coroscoach.agent.LoadMonitor
import com.timot.coroscoach.agent.PlanRules
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.agent.TodayStatus
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.auth.CorosAuthState
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.ConversationKind
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.work.TodayRefresh
import kotlinx.coroutines.launch
import java.time.LocalDate
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.Space
import androidx.compose.ui.semantics.Role

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ConversationsScreen(
    container: AppContainer,
    /** Lecture de COROS de l'app (bouton, geste « tirer pour rafraîchir », ouverture). */
    pull: QuickPull,
    openChat: (Long) -> Unit,
    openSettings: () -> Unit,
    /** Écran « Données envoyées » (accord d'envoi au fournisseur d'IA). */
    openData: () -> Unit = {},
    openJournal: () -> Unit,
    openDebrief: (String) -> Unit,
    openStrength: (String) -> Unit = {},
    openGym: () -> Unit = {},
    openRaces: () -> Unit,
    openStarter: (AgentMode) -> Unit,
    openAllConversations: () -> Unit = {},
    openDashboard: () -> Unit = {},
) {
    val conversations by remember { container.db.conversations().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val hasKey by container.secure.has(SecureStore.LLM_API_KEY).collectAsStateWithLifecycle(true)
    val auth by container.corosAuth.state.collectAsStateWithLifecycle()
    val running by container.runner.running.collectAsStateWithLifecycle()
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    val date = rememberToday()
    val today = date.toString()
    val todayCheck by remember(today) { container.db.dailyChecks().observe(today) }.collectAsStateWithLifecycle(null)
    val todayWellness by remember(today) { container.db.wellness().observe(today) }.collectAsStateWithLifecycle(null)
    val awaitingDebriefs by remember { container.db.debriefs().observeAwaiting() }.collectAsStateWithLifecycle(emptyList())
    val nextRace by remember(today) { container.db.races().observeNext(today) }.collectAsStateWithLifecycle(null)
    // Historique local (aucun appel réseau) pour les anneaux et les contributeurs.
    val since = date.minusDays(48).toString()
    val metrics by remember(since) { container.db.metrics().observeSince(since) }.collectAsStateWithLifecycle(emptyList())
    val activities by remember(since) { container.db.metrics().observeActivitiesSince(since) }.collectAsStateWithLifecycle(emptyList())
    val debriefs by remember(since) { container.db.debriefs().observeSince(since) }.collectAsStateWithLifecycle(emptyList())
    val strength by remember(since) { container.db.strength().observeSince(since) }.collectAsStateWithLifecycle(emptyList())
    val gym by container.gym.session.collectAsStateWithLifecycle()
    val readRecovery by container.readings.recovery.collectAsStateWithLifecycle()
    val status = remember(todayCheck, todayWellness, metrics, activities, debriefs, strength, date, readRecovery) {
        val day = date
        val latest = readRecovery?.takeIf { it.on(day) }?.percent
        TodayStatus.build(todayCheck, todayWellness, metrics, LoadMonitor.compute(metrics, activities, debriefs, day, strength = strength), day, latest)
    }
    // Récup et charge bougent dans la journée : relues à l'ouverture si la dernière lecture date de plus de 3 h.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        container.appScope.launch { TodayRefresh.ifStale(container) }
    }
    val scope = rememberCoroutineScope()
    val previews = rememberPreviews(container, conversations.take(RECENT).map { it.id })
    // Dernière lecture COROS : séances et historique (mémoire de synchro) ou récup relue à l'ouverture (réactive).
    val syncedAt = listOfNotNull(container.syncMemo.lastAt(), readRecovery?.at).maxOrNull()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Aujourd'hui")
                        Text(
                            LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.FRENCH)) +
                                (SyncAge.line(syncedAt)?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
        RefreshBox(pull.pulling, pull::pull, Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Séance en salle commencée : à reprendre d'un geste, avant tout le reste.
            gym?.let { s -> item(key = "gym") { GymInProgressCard(s, date, openGym) } }
            // Sans accord d'envoi des données, le coach ne répond pas : dernière étape de la configuration.
            val consentMissing = settings?.aiConsent == false
            if (!hasKey || auth != CorosAuthState.Connected || consentMissing) {
                // Il ne manque que l'accord : la carte ouvre directement « Données envoyées ».
                val configure = if (hasKey && auth == CorosAuthState.Connected) openData else openSettings
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Ouvrir les réglages", onClick = configure),
                        // Carte neutre : l'alerte tient dans l'icône, pas dans un aplat rouge.
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        shape = KShapes.card,
                    ) {
                        Row(Modifier.padding(horizontal = Space.cardH, vertical = Space.cardV), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Column {
                                Text("Configuration incomplète", style = MaterialTheme.typography.titleSmall)
                                val steps = buildList {
                                    if (auth != CorosAuthState.Connected) add("connecte COROS")
                                    if (!hasKey) add("ajoute ta clé API Gemini")
                                    if (consentMissing) add("accepte l'envoi de tes données au coach")
                                }
                                Text(
                                    (steps.dropLast(1).joinToString(", ") + (if (steps.size > 1) " et " else "") + steps.last())
                                        .replaceFirstChar { it.uppercase() } + " dans les Réglages.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                // Action visible : la carte entière ouvre aussi les Réglages.
                                TextButton(onClick = configure, modifier = Modifier.heightIn(min = Space.touch)) { Text("Configurer") }
                            }
                        }
                    }
                }
            }
            // En tête, l'état du jour, puis l'action du matin (séance du jour, « Mon check-in ») et ce qui attend une
            // réponse (séance à débriefer, propositions à valider) ; les détails (sommeil, charge, état) viennent après.
            item { TodayHero(status) }
            item {
                TodaySessionCard(
                    status,
                    todayCheck,
                    checkInEnabled = settings?.checkInEnabled != false,
                    onJournal = openJournal,
                    openChat = openChat,
                    analyzing = todayCheck?.conversationId?.let { it in running } == true,
                    onGym = openGym.takeIf { gym == null && status.workouts.any(PlanRules::strengthTitle) && strength.none { it.date == today } },
                ) {
                    QuickPulls(pull)
                }
            }
            // Ce qui attend une réponse passe avant les détails.
            items(awaitingDebriefs.take(3), key = { "debrief-${it.labelId}" }) { debrief ->
                val isStrength = StrengthParser.isStrength(debrief)
                Card(
                    modifier = Modifier.fillMaxWidth().clickable(
                        role = Role.Button,
                        onClickLabel = if (isStrength) "Saisir la séance de muscu" else "Débriefer la séance",
                    ) {
                        if (isStrength) openStrength(debrief.date) else openDebrief(debrief.labelId)
                    },
                ) {
                    ListItem(
                        headlineContent = {
                            Text(
                                if (isStrength) "Séance de muscu à saisir : ${debrief.title}" else "Séance à débriefer : ${debrief.title}",
                                maxLines = 2,
                            )
                        },
                        supportingContent = {
                            if (isStrength) {
                                val head = listOfNotNull(debrief.date, debrief.stats.takeIf { it.isNotBlank() }).joinToString(" · ")
                                Text("$head — exercices, charges et RPE ?")
                            } else {
                                val ask = if (debrief.status == DebriefStatus.CHOICE) "RPE ${debrief.rpe}/10 — analyse du coach ?" else "ton RPE ?"
                                Text("${debrief.date} · ${debrief.stats} — $ask")
                            }
                        },
                    )
                }
            }
            // Propositions de l'app (repères, FC max, allures) : une seule ligne, dépliée au toucher.
            item { ProposalsCard(container) }
            item { StatTiles(status.rings, status.contributors) }
            item { StatusCard(container) }
            nextRace?.let { race ->
                val days = RaceDetector.daysUntil(race) ?: 0
                if (days <= 30) item { NextRaceCard(race, date, onOpen = openRaces) }
            }
            // Sans le sommeil : sa valeur et son statut sont déjà dans la tuile du haut.
            item { ContributorsCard(status.contributors.filter { it.domain == null }, onOpen = openDashboard) }
            // Lanceurs ponctuels (analyse à la demande, nouveau plan) ; bilans hebdo et du mois automatiques.
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Starters.CHECKIN, Starters.PLAN).forEach { starter ->
                        AssistChip(onClick = { openStarter(starter.mode) }, label = { Text(starter.button) })
                    }
                }
            }
            if (conversations.isEmpty()) {
                item {
                    Text(
                        "Aucune discussion. Lance un check-in ou pose une question au coach.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
            if (conversations.isNotEmpty()) {
                item { Text("Discussions récentes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            }
            items(conversations.take(RECENT), key = { it.id }) { conversation ->
                ConversationRow(conversation, conversation.id in running, previews[conversation.id], onOpen = { openChat(conversation.id) }, onDelete = null)
            }
            // Toujours visible : c'est aussi là qu'on supprime une discussion, même s'il y en a 3 ou moins.
            if (conversations.isNotEmpty()) {
                item {
                    TextButton(onClick = openAllConversations) { Text("Toutes les discussions (${conversations.size})") }
                }
            }
        }
        }
        // Parler au coach : toujours sous le pouce, ancré au-dessus des onglets (et du clavier) où que soit la liste.
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            AskCoachField { question ->
                // Sans accord d'envoi des données, la question ne partirait pas : l'écran de l'accord d'abord.
                if (settings?.aiConsent == false) {
                    openData()
                } else {
                    scope.launch {
                        val id = container.runner.newConversation(AgentMode.CHAT)
                        container.runner.send(id, question)
                        openChat(id)
                    }
                }
            }
        }
        }
    }
}

/** Discussions affichées sur l'accueil ; les autres sont dans « Toutes les discussions ». */
private const val RECENT = 3

/**
 * Dernière réponse du coach de chaque discussion, réduite à un aperçu (texte brut, sans mise en forme) ; [ids] null :
 * toutes les discussions. Seul le début du message est lu en base.
 */
@Composable
private fun rememberPreviews(container: AppContainer, ids: List<Long>?): Map<Long, String> {
    val replies by remember(ids) {
        val messages = container.db.messages()
        if (ids == null) messages.observeAllLastReplies(PREVIEW_SOURCE_CHARS) else messages.observeLastReplies(ids, PREVIEW_SOURCE_CHARS)
    }.collectAsStateWithLifecycle(emptyList())
    return remember(replies) { replies.associate { it.conversationId to preview(it.content) } }
}

/** « 4 x 1000 m très propres à 4:21/km de moyenne… » : premières lignes sans Markdown, 140 caractères au plus. */
internal fun preview(markdown: String): String {
    val text = markdown.lines()
        .map { it.replace(Regex("""[*_#>`]"""), "").removePrefix("- ").trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    return if (text.length <= PREVIEW_CHARS) text else text.take(PREVIEW_CHARS).substringBeforeLast(' ') + "…"
}

private const val PREVIEW_CHARS = 140

/** Début de réponse lu pour l'aperçu : de quoi garder 140 caractères une fois le Markdown retiré. */
private const val PREVIEW_SOURCE_CHARS = 600

private val CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.FRENCH)
private val SHORT_DAY = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.FRENCH)

/** « aujourd'hui 20:11 », « hier 23:38 », « 21 oct. 10:16 ». */
private fun whenShort(millis: Long): String {
    val at = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = when (at.toLocalDate()) {
        today -> "aujourd'hui"
        today.minusDays(1) -> "hier"
        else -> at.format(SHORT_DAY)
    }
    return "$day ${at.format(CLOCK)}"
}

/** Prochaine course (30 jours) : badge de priorité, date lisible, nom court, objectif, état du briefing. */
@Composable
private fun NextRaceCard(race: com.timot.coroscoach.data.db.RaceEntity, today: LocalDate, onOpen: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Ouvrir la fiche de la course", onClick = onOpen)) {
        Row(Modifier.padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PriorityBadge(race.priority, size = 34)
            Column(Modifier.weight(1f)) {
                Text(RaceLabels.whenText(race.date, today), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(RaceLabels.shortName(race.name), style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text(
                    listOfNotNull(
                        race.goal.takeIf { it.isNotBlank() }?.let { "objectif $it" },
                        when {
                            race.briefConversationId != null -> "briefing prêt"
                            race.priority == "C" -> "sortie, sans briefing"
                            else -> "briefing à J-2"
                        },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun ConversationRow(conversation: ConversationEntity, running: Boolean, preview: String?, onOpen: () -> Unit, onDelete: (() -> Unit)?) {
    val kind = when (conversation.kind) {
        ConversationKind.CHECKIN -> "Check-in"
        ConversationKind.WEEKLY -> "Bilan"
        ConversationKind.MONTHLY -> if (BlockReview.isBlockTitle(conversation.title)) "Bilan de bloc" else "Bilan du mois"
        ConversationKind.PLAN -> "Plan"
        ConversationKind.DEBRIEF -> "Débrief"
        ConversationKind.RACE -> "Course"
        else -> "Discussion"
    }
    val status = if (running) " · le coach réfléchit…" else ""
    SectionCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(conversation.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                preview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                Text("$kind · ${whenShort(conversation.updatedAt)}$status", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            onDelete?.let { delete ->
                IconButton(onClick = delete) { Icon(Icons.Filled.Delete, contentDescription = "Supprimer") }
            }
        }
    }
}

/** Libellé de filtre d'une discussion : les bilans du mois et de bloc sont rangés sous « Bilan ». */
private fun filterLabel(conversation: ConversationEntity): String = when (conversation.kind) {
    ConversationKind.CHECKIN -> "Check-in"
    ConversationKind.WEEKLY, ConversationKind.MONTHLY -> "Bilan"
    ConversationKind.PLAN -> "Plan"
    ConversationKind.DEBRIEF -> "Débrief"
    ConversationKind.RACE -> "Course"
    else -> "Discussion"
}

private val FILTER_ORDER = listOf("Check-in", "Bilan", "Plan", "Débrief", "Course", "Discussion")

/** Groupe de date d'une discussion, d'après sa dernière activité. */
private fun dateGroup(updatedAt: Long, today: LocalDate): String {
    val day = java.time.Instant.ofEpochMilli(updatedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return when {
        day == today -> "Aujourd'hui"
        day.isAfter(today.minusDays(7)) -> "7 derniers jours"
        else -> "Plus tôt"
    }
}

private val DATE_GROUPS = listOf("Aujourd'hui", "7 derniers jours", "Plus tôt")

/** Toutes les discussions, avec suppression. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllConversationsScreen(container: AppContainer, onBack: () -> Unit, openChat: (Long) -> Unit) {
    val conversations by remember { container.db.conversations().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val running by container.runner.running.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val previews = rememberPreviews(container, ids = null)
    var toDelete by remember { mutableStateOf<ConversationEntity?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    toDelete?.let { conversation ->
        ConfirmDialog(
            title = "Supprimer la discussion ?",
            text = "« ${conversation.title} » et ses propositions seront effacées. Les séances déjà envoyées à COROS restent.",
            confirmLabel = "Supprimer",
            onConfirm = { scope.launch { container.db.conversations().delete(conversation.id) } },
            onDismiss = { toDelete = null },
        )
    }
    // Seuls les types présents ; un filtre dont le dernier élément vient d'être supprimé retombe sur « Toutes ».
    val present = FILTER_ORDER.filter { label -> conversations.any { filterLabel(it) == label } }
    val filter = selected?.takeIf { it in present }
    val shown = if (filter == null) conversations else conversations.filter { filterLabel(it) == filter }
    val today = rememberToday()
    val grouped = shown.groupBy { dateGroup(it.updatedAt, today) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Discussions") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (present.size > 1) {
                item(key = "filters") {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (listOf<String?>(null) + present).forEach { label ->
                            FilterChip(
                                selected = filter == label,
                                onClick = { selected = label },
                                label = { Text(label ?: "Toutes") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                item(key = "empty") {
                    Text("Aucune discussion.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp))
                }
            }
            DATE_GROUPS.forEach { group ->
                val rows = grouped[group].orEmpty()
                if (rows.isNotEmpty()) {
                    item(key = "header-$group") { BlockLabel(group, Modifier.padding(top = 8.dp)) }
                    items(rows, key = { it.id }) { conversation ->
                        ConversationRow(
                            conversation,
                            conversation.id in running,
                            previews[conversation.id],
                            onOpen = { openChat(conversation.id) },
                            onDelete = { toDelete = conversation },
                        )
                    }
                }
            }
        }
    }
}
