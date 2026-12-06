package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.ui.charts.InfoToggle
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.agent.RaceLabels
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Row
import com.timot.coroscoach.agent.MemoryBook
import com.timot.coroscoach.agent.ScreenContext
import com.timot.coroscoach.data.db.AthleteProfileEntity
import kotlinx.coroutines.launch

/** Rubriques du profil (la course objectif est à part : elle vient de la prochaine course A). */
private val fields: List<Triple<String, String, (AthleteProfileEntity) -> String>> = listOf(
    Triple("goals", "Objectifs", { it.goals }),
    Triple("level", "Niveau / historique", { it.level }),
    Triple("weeklyVolume", "Volume actuel", { it.weeklyVolume }),
    Triple("availability", "Disponibilités", { it.availability }),
    Triple("injuries", "Blessures / douleurs", { it.injuries }),
    Triple("preferences", "Préférences", { it.preferences }),
    Triple("zones", "Zones / repères (FC, VMA, allures, FTP)", { it.zones }),
    Triple("notes", "Notes", { it.notes }),
)

private fun AthleteProfileEntity.with(key: String, value: String): AthleteProfileEntity = when (key) {
    "goals" -> copy(goals = value)
    "targetRace" -> copy(targetRace = value)
    "targetDate" -> copy(targetDate = value)
    "level" -> copy(level = value)
    "weeklyVolume" -> copy(weeklyVolume = value)
    "availability" -> copy(availability = value)
    "injuries" -> copy(injuries = value)
    "preferences" -> copy(preferences = value)
    "zones" -> copy(zones = value)
    else -> copy(notes = value)
}.copy(updatedAt = System.currentTimeMillis())

private const val INFO_PROFILE = """
Le coach met ce profil à jour au fil des discussions ; touche une ligne pour corriger la rubrique.
La course objectif vient de la prochaine course A (onglet Courses), sinon de celle que le coach a notée dans le profil ; le coach suit la même. Change la priorité d'une course dans Courses pour changer d'objectif.
"""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    container: AppContainer,
    openRaces: () -> Unit,
    openSettings: () -> Unit = {},
    onAskCoach: (String, String) -> Unit = { _, _ -> },
    openDraft: (String) -> Unit = {},
) {
    val profile by remember { container.db.profile().observe() }.collectAsStateWithLifecycle(null)
    val memories by remember { container.db.memories().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val weeklies by remember { container.db.weeklySummaries().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val races by remember { container.db.races().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    val colors = chartColors()
    var showInfo by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }
    val snack = LocalSnack.current
    val current = profile ?: AthleteProfileEntity()
    val target = RaceLabels.target(profile, races, today)

    editing?.let { (key, label) ->
        ProfileFieldEditor(
            label = label,
            initial = fields.firstOrNull { it.first == key }?.third?.invoke(current).orEmpty(),
            onDismiss = { editing = null },
            onSave = { value ->
                scope.launch {
                    container.db.profile().upsert((container.db.profile().get() ?: AthleteProfileEntity()).with(key, value.trim()))
                    editing = null
                    snack?.show("$label enregistré")
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Moi") },
                actions = {
                    AskCoachPill { onAskCoach("Moi", ScreenContext.profile()) }
                    IconButton(onClick = openSettings) { Icon(Icons.Filled.Settings, contentDescription = "Réglages") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                // Bloc de tête : la course objectif, la même que pour le coach (prochaine course A, sinon celle du profil, pas passée).
                SectionCard(onClick = openRaces, onClickLabel = "Ouvrir les courses") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        target?.race?.let { PriorityBadge(it.priority, colors, size = 34) }
                        Column(Modifier.weight(1f)) {
                            BlockLabel("Course objectif")
                            if (target != null) {
                                Text(target.name, style = MaterialTheme.typography.titleMedium)
                                listOfNotNull(
                                    target.date.takeIf { it.isNotBlank() }?.let { RaceLabels.whenText(it, today) },
                                    target.goal.takeIf { it.isNotBlank() }?.let { "objectif $it" },
                                    if (target.race == null) "notée dans le profil par le coach" else null,
                                ).joinToString(" · ").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            } else {
                                Text("Aucune course A à venir : choisis-en une dans Courses.", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            weeklies.firstOrNull()?.let { last ->
                item(key = "last-week") { LastWeeklyCard(last.weekStart, last.summary) }
            }
            item {
                Column {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle("Profil athlète", Modifier.weight(1f))
                        InfoToggle(showInfo, colors) { showInfo = !showInfo }
                    }
                    if (showInfo) InfoPanel(INFO_PROFILE.trimIndent(), colors)
                }
            }
            item {
                // Une ligne par rubrique : libellé et valeur résumée ; le toucher ouvre la saisie.
                SectionCard(spacing = 0.dp) {
                    fields.forEachIndexed { index, field ->
                        if (index > 0) RowDivider()
                        ProfileFieldRow(field.second, field.third(current)) { editing = field.first to field.second }
                    }
                }
            }

            item { SectionTitle("Mémoire du coach (${memories.size} / ${MemoryBook.MAX})", Modifier.padding(top = 16.dp)) }
            item {
                Text(
                    "Seulement ce qui compte sur le long terme (préférences, contraintes, réactions récurrentes, blessures). Numéros dans l'ordre d'ajout.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (memories.isEmpty()) item { Text("Rien pour l'instant.", style = MaterialTheme.typography.bodySmall) }
            if (memories.size >= 3) {
                item {
                    OutlinedButton(onClick = { openDraft(MEMORY_TIDY) }) { Text("Faire le tri avec le coach") }
                }
            }
            // Liste la plus récente en haut ; numéro = rang d'ajout, resserré après une suppression.
            if (memories.isNotEmpty()) {
                item {
                    SectionCard(spacing = 0.dp) {
                        memories.forEachIndexed { index, memory ->
                            if (index > 0) RowDivider()
                            ListRow(
                                title = memory.text,
                                caption = "#${memories.size - index}",
                                trailing = {
                                    IconButton(onClick = {
                                        scope.launch { container.db.memories().delete(memory.id) }
                                        snack?.show("Souvenir oublié", "Annuler") { container.db.memories().insert(memory) }
                                    }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Oublier")
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (weeklies.size > 1) {
                item {
                    CollapsibleCard("Bilans précédents", caption = "${weeklies.size - 1} semaine(s)", modifier = Modifier.padding(top = 8.dp)) {
                        weeklies.drop(1).forEachIndexed { index, week ->
                            if (index > 0) RowDivider()
                            Text("Semaine du ${week.weekStart}", style = MaterialTheme.typography.titleSmall)
                            MarkdownText(week.summary)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Rubrique du profil : libellé, puis première ligne de la valeur en dessous (jamais coupée à droite), ou « Compléter »
 * en accent quand elle est vide ; ouvre la saisie.
 */
@Composable
private fun ProfileFieldRow(label: String, value: String, onEdit: () -> Unit) {
    val summary = value.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    ListRow(
        title = label,
        caption = summary,
        onClick = onEdit,
        trailing = if (summary != null) null else {
            {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Compléter", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    )
}

/** Dernier bilan hebdo : sa première ligne, le texte complet au toucher. */
@Composable
private fun LastWeeklyCard(weekStart: String, summary: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionCard(onClick = { expanded = !expanded }, onClickLabel = if (expanded) "Réduire le bilan" else "Lire le bilan", spacing = 4.dp) {
        val start = runCatching { java.time.LocalDate.parse(weekStart).format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.FRENCH)) }.getOrDefault(weekStart)
        BlockLabel("Dernier bilan hebdo · semaine du $start", color = MaterialTheme.colorScheme.primary)
        if (expanded) MarkdownText(summary) else Text(com.timot.coroscoach.work.NotificationText.firstLine(summary), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(if (expanded) "Réduire" else "Lire le bilan", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** Saisie d'une rubrique du profil, en plein écran (texte long, clavier ouvert). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileFieldEditor(label: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    // Fermeture avec un texte modifié : confirmation avant de le perdre.
    val close = rememberDiscardGuard(text != initial, onDismiss)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            modifier = Modifier.safeDrawingPadding(),
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = close) { Icon(Icons.Filled.Close, contentDescription = "Annuler") } },
                    title = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = { TextButton(onClick = { onSave(text) }, enabled = text != initial) { Text("Enregistrer") } },
                )
            },
        ) { padding ->
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxSize().padding(padding).imePadding().padding(16.dp),
            )
        }
    }
}

/** Message prérempli pour faire le tri dans la mémoire du coach. */
private const val MEMORY_TIDY =
    "Fais le tri dans ta mémoire : garde seulement ce qui compte sur le long terme (préférences, contraintes, réactions " +
        "récurrentes à l'entraînement, blessures). Supprime les états du jour, les séances passées, les doublons et ce qui " +
        "est déjà dans mon profil ; fusionne les notes proches. Dis-moi ce que tu as supprimé et ce que tu gardes."
