package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.FrameText
import com.timot.coroscoach.agent.WeekBrief
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.WeekKind
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.work.Notifier
import com.timot.coroscoach.work.SundayFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.timot.coroscoach.ui.theme.Space

/** Aperçu du brief relu après une pause de saisie (une lecture du calendrier COROS). */
private const val PREVIEW_DEBOUNCE_MS = 800L

private val WEEKDAYS = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")
private val KINDS = listOf(WeekKind.NORMAL to "Normale", WeekKind.BUSY to "Chargée", WeekKind.HOLIDAY to "Vacances")

/**
 * « Semaine prochaine », en deux parties : bilan de la semaine écoulée (s'il est fait), puis tout ce qui part au coach,
 * relu et modifiable (type de semaine, jours de course possibles,
 * agenda, notes), cibles de la charpente en lecture seule, aperçu du texte exact du brief, envoi. Chaque modification
 * est gardée tout de suite : l'envoi automatique de 22 h part avec.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WeekBriefScreen(
    container: AppContainer,
    onBack: () -> Unit,
    openChat: (Long) -> Unit,
    onSent: (Long) -> Unit = openChat,
    openCreatePlan: () -> Unit = {},
) {
    val snack = LocalSnack.current
    val today = remember { LocalDate.now() }
    val start = remember { SundayFlow.targetStart(today) }
    val frame by remember { container.db.frames().observeActive() }.collectAsStateWithLifecycle(null)
    val weeks by remember(frame?.id) { frame?.let { container.db.frames().observeWeeks(it.id) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val week = weeks.firstOrNull { it.weekStart == start.toString() }
    val scope = rememberCoroutineScope()
    fun save(update: (FrameWeekEntity) -> FrameWeekEntity) {
        val current = week ?: return
        scope.launch { container.db.frames().updateWeek(update(current)) }
    }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showPreview, week) {
        if (!showPreview || week == null) return@LaunchedEffect
        // Aperçu déjà affiché : relu une fois la saisie arrêtée, pas une lecture COROS par caractère tapé.
        if (preview != null) delay(PREVIEW_DEBOUNCE_MS)
        preview = runCatchingCancellable { SundayFlow.brief(container, start, today) }.getOrNull() ?: "Brief indisponible."
    }
    var sending by remember { mutableStateOf(false) }
    val reviewId = week?.reviewConversationId
    var review by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reviewId) { review = reviewId?.let { runCatchingCancellable { container.runner.visibleReply(it) }.getOrNull() } }

    // Semaine de récup : annonce relue si les cibles changent.
    var recovery by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(week?.weekStart, week?.deload, week?.effectiveKm) { recovery = week?.let { SundayFlow.recovery(container, it)?.notice } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Semaine du ${start.format(DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH))}") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            if (frame == null || week == null) {
                item {
                    SectionCard(spacing = Space.m) {
                        Text("Pas de charpente active pour cette semaine : crée d'abord une préparation (Créer un plan).", style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = openCreatePlan) { Text("Créer un plan") }
                    }
                }
                return@LazyColumn
            }
            val w = week
            val reviewText = review
            // Bloc de tête : ce qui cadre la semaine (cibles du plan).
            item {
                SectionCard {
                    BlockLabel("Cibles de la semaine", color = MaterialTheme.colorScheme.primary)
                    Text("calculées depuis ton plan", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(FrameText.line(w), style = MaterialTheme.typography.bodyLarge)
                    recovery?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Text(w.why + (w.raceNote?.let { " $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (reviewId != null && reviewText != null) {
                item { ReviewCard(reviewText, onOpen = { openChat(reviewId) }) }
            }
            item {
                SectionCard(spacing = Space.s) {
                    Text("Type de semaine", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        KINDS.forEach { (kind, label) ->
                            FilterChip(
                                selected = (w.weekKind ?: WeekKind.NORMAL) == kind,
                                onClick = { save { it.copy(weekKind = kind) } },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = Space.touch),
                            )
                        }
                    }
                    FrameText.kindLabel(w.weekKind)?.let { Text(it.replaceFirstChar(Char::uppercase), style = MaterialTheme.typography.bodySmall) }
                }
            }
            item {
                SectionCard(spacing = Space.s) {
                    Text("Jours de course possibles", style = MaterialTheme.typography.titleSmall)
                    val open = WeekBrief.days(w.openDays).ifEmpty { (1..7).toList() }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        WEEKDAYS.forEachIndexed { i, label ->
                            val day = i + 1
                            FilterChip(
                                selected = day in open,
                                onClick = {
                                    val next = if (day in open) open - day else (open + day).sorted()
                                    // Tous les jours cochés : rien à transmettre.
                                    save { it.copy(openDays = next.takeIf { d -> d.size in 1..6 }?.joinToString(",")) }
                                },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = Space.touch),
                            )
                        }
                    }
                }
            }
            item {
                SectionCard(spacing = Space.xs) {
                    Text("Agenda de la semaine", style = MaterialTheme.typography.titleSmall)
                    val lines = w.agendaSummary.orEmpty().lines().filter { it.isNotBlank() }
                    if (lines.isEmpty()) Text("Rien de relevé.", style = MaterialTheme.typography.bodySmall)
                    lines.forEach { line ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = { save { it.copy(agendaSummary = (lines - line).joinToString("\n").ifBlank { null }) } }) {
                                Icon(Icons.Filled.Close, contentDescription = "Retirer « $line »")
                            }
                        }
                    }
                    var added by rememberSaveable(w.weekStart) { mutableStateOf("") }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        OutlinedTextField(added, { added = it }, Modifier.weight(1f), placeholder = { Text("ex. jeu. : déplacement, pas de course") }, singleLine = true)
                        OutlinedButton(onClick = {
                            val text = added.trim()
                            if (text.isNotEmpty()) save { it.copy(agendaSummary = (lines + text).joinToString("\n")) }
                            added = ""
                        }) { Text("Ajouter") }
                    }
                }
            }
            item {
                SectionCard(spacing = Space.s) {
                    Text("Notes pour le plan", style = MaterialTheme.typography.titleSmall)
                    var notes by rememberSaveable(w.weekStart) { mutableStateOf(w.athleteNotes.orEmpty()) }
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { text ->
                            notes = text
                            scope.launch { container.db.frames().updateNotes(w.frameId, w.weekStart, text.ifBlank { null }) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("ex. pas de piste, vélo samedi, sortie longue en trail") },
                        minLines = 2,
                    )
                }
            }
            item {
                Column {
                    TextButton(onClick = { showPreview = !showPreview }) {
                        Text(if (showPreview) "Masquer le texte envoyé" else "Voir le texte exact envoyé")
                    }
                    if (showPreview) {
                        SelectionContainer {
                            Text(preview ?: "Lecture du calendrier COROS…", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
            item {
                val sentTo = w.briefConversationId
                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    if (w.briefSentAt != null && sentTo != null) {
                        Text("Envoyé : les séances arrivent dans la discussion, en une carte à valider.", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { openChat(sentTo) }, modifier = Modifier.fillMaxWidth()) { Text("Ouvrir la discussion") }
                    } else if (w.briefSentAt != null) {
                        Text("Envoyé ; sa discussion a été supprimée.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Button(
                            enabled = !sending,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                sending = true
                                scope.launch {
                                    val result = runCatchingCancellable {
                                        check(container.aiAllowed(background = false)) {
                                            "clé API absente ou envoi des données non accepté (Réglages → Données envoyées)"
                                        }
                                        SundayFlow.send(container, start, today, wait = false)
                                    }
                                    sending = false
                                    val id = result.getOrNull()
                                    // Envoyé : la discussion du coach remplace l'écran ; échec : dit, plus silencieux.
                                    if (id != null) {
                                        onSent(id)
                                    } else {
                                        snack?.show("Envoi impossible : " + (result.exceptionOrNull()?.message ?: "brief indisponible (calendrier COROS illisible ?)"))
                                    }
                                }
                            },
                        ) { Text(if (sending) "Envoi…" else "Envoyer au coach") }
                        Text("Sans envoi, le brief part tel quel à 22 h le dimanche si les analyses automatiques sont activées. La semaine générée attend ta validation avant COROS.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Première partie de l'écran : bilan hebdo de la semaine écoulée (résumé, ou texte complet), joint au brief. */
@Composable
private fun ReviewCard(text: String, onOpen: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        BlockLabel("Bilan de la semaine écoulée (joint au brief)", color = MaterialTheme.colorScheme.primary)
        if (expanded) MarkdownText(text) else Text(Notifier.summaryLine(text), style = MaterialTheme.typography.bodyMedium)
        Row {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Réduire" else "Lire le bilan") }
            TextButton(onClick = onOpen) { Text("Répondre au coach") }
        }
    }
}
