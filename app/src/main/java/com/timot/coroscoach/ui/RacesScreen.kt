package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timot.coroscoach.ui.theme.HeroNumberStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.GoalSuggestion
import com.timot.coroscoach.agent.PredictionCheck
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.Backyard
import com.timot.coroscoach.agent.RacePacing
import com.timot.coroscoach.agent.Taper
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.ui.charts.InfoToggle
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.work.RaceFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private const val INFO_UPCOMING = """
Courses repérées dans le calendrier COROS (↻) ou ajoutées ici, ou annoncées au coach dans une discussion.
Briefing automatique à J-2, sauf priorité C ; débrief après la course, puis le résultat passe dans Passées.
Le badge de priorité se change d'un toucher ; ⋮ pour modifier, ignorer ou revoir le briefing.
"""

/**
 * Courses à venir (segment « À venir » de l'onglet Courses) : une carte par course, l'objectif suggéré s'il manque,
 * puis les courses ignorées, réactivables.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpcomingRaces(
    container: AppContainer,
    races: List<RaceEntity>,
    check: PredictionCheck.Report,
    today: LocalDate,
    message: String?,
    contentPadding: PaddingValues,
    openChat: (Long) -> Unit,
    openDebrief: (String) -> Unit,
    openDraft: (String) -> Unit,
    onEdit: (RaceEntity) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = chartColors()
    var briefing by remember { mutableStateOf(setOf<Long>()) }
    var showInfo by remember { mutableStateOf(false) }
    var showIgnored by remember { mutableStateOf(false) }
    val upcoming = races.filter { !it.dismissed && it.date >= today.toString() }
    val ignored = races.filter { it.dismissed }
    val latestPrediction by remember(today.minusDays(60).toString()) { container.db.predictions().observeSince(today.minusDays(60).toString()) }.collectAsStateWithLifecycle(emptyList())
    var fueling by remember { mutableStateOf<FuelingTarget?>(null) }
    fueling?.let { FuelingDialog(container, it) { fueling = null } }
    var pacing by remember { mutableStateOf<RaceEntity?>(null) }
    pacing?.let { PacingDialog(container, it) { pacing = null } }
    var taper by remember { mutableStateOf<RaceEntity?>(null) }
    taper?.let { TaperDialog(container, it) { taper = null } }
    fun update(race: RaceEntity) { scope.launch { container.db.races().update(race) } }
    val snack = LocalSnack.current

    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (upcoming.size) {
                            0 -> "Aucune course à venir."
                            1 -> "1 course à venir"
                            else -> "${upcoming.size} courses à venir"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    InfoToggle(showInfo, colors) { showInfo = !showInfo }
                }
                if (showInfo) InfoPanel(INFO_UPCOMING.trimIndent(), colors)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        itemsIndexed(upcoming, key = { _, r -> "up${r.id}" }) { index, race ->
            UpcomingRaceCard(
                race = race,
                hero = index == 0,
                today = today,
                colors = colors,
                onPriority = { update(race.copy(priority = it)) },
                onEdit = { onEdit(race) },
                onIgnore = {
                    update(race.copy(dismissed = true))
                    snack?.show("Course ignorée", "Annuler") { container.db.races().update(race) }
                },
                onBrief = if (race.priority == RacePriority.C) null else {
                    {
                        if (race.id !in briefing) {
                            briefing = briefing + race.id
                            scope.launch {
                                try {
                                    val id = container.db.races().get(race.id)?.briefConversationId
                                        ?: RaceFlow.startBrief(container, race).also { container.runner.launch(it) }
                                    openChat(id)
                                } finally {
                                    briefing = briefing - race.id
                                }
                            }
                        }
                    }
                },
                briefBusy = race.id in briefing,
                openChat = openChat,
                openDebrief = openDebrief,
                onFueling = FuelingTargets.of(race, latestPrediction.lastOrNull())?.takeIf { it.minutes >= 60 }?.let { target -> { fueling = target } },
                onPacing = if (Backyard.plan(race) != null || RacePacing.plan(race) != null) { { pacing = race } } else null,
                onTaper = if (Taper.eligible(race, today)) { { taper = race } } else null,
                goal = {
                    if (GoalSuggestion.needsGoal(race, today)) {
                        GoalSuggestionBlock(
                            race = race,
                            suggestion = GoalSuggestion.suggest(race, latestPrediction, today, check),
                            nameGoal = RaceLabels.goalFromName(race.name, race.distanceKm),
                            onApply = { s -> update(race.copy(goal = GoalSuggestion.applied(race, s))) },
                            onAsk = { s -> openDraft(GoalSuggestion.draft(race, s)) },
                            onSet = { g -> update(race.copy(goal = GoalSuggestion.applied(race, g))) },
                        )
                    }
                },
            )
        }
        if (ignored.isNotEmpty()) {
            item {
                TextButton(onClick = { showIgnored = !showIgnored }) {
                    Text(if (showIgnored) "Masquer les courses ignorées" else "Courses ignorées (${ignored.size})")
                }
            }
            if (showIgnored) {
                item {
                    SectionCard(spacing = 0.dp) {
                        ignored.forEachIndexed { i, race ->
                            if (i > 0) RowDivider()
                            ListRow(
                                title = RaceLabels.shortName(race.name),
                                caption = RaceLabels.whenText(race.date, today),
                                trailing = { TextButton(onClick = { update(race.copy(dismissed = false)) }) { Text("Réactiver") } },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Course à venir : badge de priorité (toucher pour changer), date lisible, nom court, distance et objectif ; actions
 * principales visibles, le reste dans ⋮. Signale une priorité écrite dans le nom qui diffère de celle enregistrée.
 * [hero] : la première course, bloc de tête avec compte à rebours en grand et bouton plein pour le briefing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpcomingRaceCard(
    race: RaceEntity,
    hero: Boolean,
    today: LocalDate,
    colors: ChartColors,
    onPriority: (String) -> Unit,
    onEdit: () -> Unit,
    onIgnore: () -> Unit,
    onBrief: (() -> Unit)?,
    briefBusy: Boolean,
    openChat: (Long) -> Unit,
    openDebrief: (String) -> Unit,
    onFueling: (() -> Unit)?,
    onPacing: (() -> Unit)?,
    onTaper: (() -> Unit)?,
    goal: @Composable () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val namePriority = RaceDetector.priority(race.name)
    val days = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(race.date)) }.getOrNull()
    val countdown = when {
        days == null -> null
        days <= 0L -> "Jour J"
        else -> "J-$days"
    }
    SectionCard(spacing = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PriorityPicker(race.priority, colors, onPriority)
            Column(Modifier.weight(1f)) {
                // Bloc de tête : le compte à rebours est à droite, la date reste sans « J-n ».
                val whenText = RaceLabels.whenText(race.date, today)
                Text(
                    if (hero) whenText.substringBefore(" · ") else whenText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                // Même taille en tête : entre le badge et le compte à rebours, un nom long en grand passait sur trois lignes.
                Text(RaceLabels.shortName(race.name), style = MaterialTheme.typography.titleMedium)
            }
            if (hero && countdown != null) {
                Text(countdown, style = HeroNumberStyle, color = MaterialTheme.colorScheme.onSurface)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Plus d'actions") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Modifier") }, onClick = { menu = false; onEdit() })
                    race.briefConversationId?.let { id -> DropdownMenuItem(text = { Text("Voir le briefing") }, onClick = { menu = false; openChat(id) }) }
                    race.debriefLabelId?.let { label -> DropdownMenuItem(text = { Text("Voir le débrief") }, onClick = { menu = false; openDebrief(label) }) }
                    DropdownMenuItem(text = { Text("Ignorer cette course") }, onClick = { menu = false; onIgnore() })
                }
            }
        }
        listOfNotNull(
            RaceHistory.distanceLabel(race),
            race.goal.takeIf { it.isNotBlank() }?.let { "objectif $it" + (RaceHistory.goalPace(race)?.let { p -> " ($p)" } ?: "") },
            if (race.source == "coros") "calendrier COROS" else null,
        ).joinToString(" · ").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (race.notes.isNotBlank()) Text(race.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (namePriority != null && namePriority != race.priority) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Le nom COROS indique la priorité $namePriority.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onPriority(namePriority) }) { Text("Passer en $namePriority") }
            }
        }
        goal()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (onBrief != null) {
                val label = if (race.briefConversationId != null) "Voir le briefing" else "Briefing maintenant"
                // Un seul bouton plein par écran : celui de la première course.
                if (hero) Button(onClick = onBrief, enabled = !briefBusy) { Text(label) }
                else OutlinedButton(onClick = onBrief, enabled = !briefBusy) { Text(label) }
            }
            onPacing?.let { AssistChip(onClick = it, label = { Text(if (Backyard.isBackyard(race)) "Boucles" else "Allures") }) }
            onTaper?.let { AssistChip(onClick = it, label = { Text("Affûtage") }) }
            onFueling?.let { AssistChip(onClick = it, label = { Text("Ravitaillement") }) }
        }
    }
}

/** Plan d'allure (ou plan par boucle d'un backyard) sans IA ; la météo prévue au départ s'ajoute quand la course est dans les 15 jours. */
@Composable
private fun PacingDialog(container: AppContainer, race: RaceEntity, onDismiss: () -> Unit) {
    val backyard = Backyard.plan(race)
    val text by produceState(backyard?.let { Backyard.describe(it) } ?: RacePacing.plan(race)?.let { RacePacing.describe(it) }.orEmpty(), race.id) {
        runCatchingCancellable { RaceFlow.pacing(container, race) }.getOrNull()?.let { value = it }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
        title = { Text(if (backyard != null) "Plan par boucle" else "Plan d'allure") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(RaceLabels.shortName(race.name), style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) }
            }
        },
    )
}

/** Affûtage sans IA : volume fait et prévu des 2 dernières semaines face aux 4 d'avant (calendrier COROS lu à l'ouverture). */
@Composable
private fun TaperDialog(container: AppContainer, race: RaceEntity, onDismiss: () -> Unit) {
    val text by produceState<String?>(null, race.id) {
        value = runCatchingCancellable { RaceFlow.taper(container, race) }.getOrNull() ?: "Calendrier COROS ou historique indisponible : réessaie plus tard."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
        title = { Text("Affûtage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(RaceLabels.shortName(race.name), style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(text ?: "Lecture du calendrier COROS…", style = MaterialTheme.typography.bodySmall) }
            }
        },
    )
}
