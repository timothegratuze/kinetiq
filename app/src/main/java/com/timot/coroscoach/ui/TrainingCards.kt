package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.ui.theme.KColors
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DashboardStats
import com.timot.coroscoach.agent.DashboardText
import com.timot.coroscoach.agent.GoalSuggestion
import com.timot.coroscoach.agent.HrMax
import com.timot.coroscoach.agent.LoadMonitor
import com.timot.coroscoach.agent.BlockReview
import com.timot.coroscoach.agent.MonthlyReview
import com.timot.coroscoach.agent.FrameFlow
import com.timot.coroscoach.agent.Pace
import com.timot.coroscoach.agent.PaceDrift
import com.timot.coroscoach.agent.ZoneUpdate
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.ui.charts.BarChart
import com.timot.coroscoach.ui.charts.BarSegment
import com.timot.coroscoach.ui.charts.ChartCard
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.LegendItem
import com.timot.coroscoach.ui.charts.LineChart
import com.timot.coroscoach.ui.charts.LineSeries
import com.timot.coroscoach.ui.charts.ReferenceLine
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.ui.charts.sportColor
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.Space

private val DAY = DateTimeFormatter.ofPattern("dd/MM")
private val FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/**
 * Propositions de l'app (repères COROS, FC max, allures) regroupées sur l'accueil : une ligne « n propositions à
 * valider », dépliée au toucher. Les cartes restent composées même repliées : chacune détecte sa proposition et la
 * signale ([onPresent]) ; rien ne s'affiche tant qu'aucune n'en a.
 */
@Composable
fun ProposalsCard(container: AppContainer) {
    // Enregistrés : au retour de la carte dans la liste, la ligne réapparaît sans attendre la détection.
    var zones by rememberSaveable { mutableStateOf(false) }
    var hrMax by rememberSaveable { mutableStateOf(false) }
    var paces by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    val count = listOf(zones, hrMax, paces).count { it }
    // Tout traité : la prochaine proposition arrivera repliée.
    LaunchedEffect(count) { if (count == 0) open = false }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (count > 0) {
            val shape = RoundedCornerShape(20.dp)
            Row(
                Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable(role = Role.Button, onClickLabel = if (open) "Replier" else "Déplier") { open = !open }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(8.dp).background(KColors.Attention, CircleShape))
                Text(
                    if (count == 1) "1 proposition à valider" else "$count propositions à valider",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
            }
        }
        ZoneUpdateCard(container, visible = open) { zones = it }
        HrMaxCard(container, visible = open) { hrMax = it }
        PaceDriftCard(container, visible = open) { paces = it }
    }
}

/** Lecture ou détection terminée : « rien trouvé » ne se confond pas avec « pas encore fait » (valeur absente). */
private data class Done<T>(val value: T)

/**
 * COROS a relevé un nouveau seuil ou une nouvelle VO2max : proposer de mettre à jour les zones du profil.
 * [visible] faux : la proposition est détectée et signalée ([onPresent]) sans être affichée. [onPresent] n'est appelé
 * qu'une fois les données lues : un premier affichage à vide n'efface pas ce que l'accueil a retenu.
 */
@Composable
fun ZoneUpdateCard(container: AppContainer, modifier: Modifier = Modifier, visible: Boolean = true, onPresent: (Boolean) -> Unit = {}) {
    val snack = LocalSnack.current
    val profile by remember { container.db.profile().observe() }.collectAsStateWithLifecycle(null)
    val predictions by remember(LocalDate.now().minusDays(30).toString()) { container.db.predictions().observeSince(LocalDate.now().minusDays(30).toString()) }.collectAsStateWithLifecycle(null)
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    val s = settings
    val read = predictions
    val latest = read?.let(ZoneUpdate::latest)
    val proposal = if (s == null || latest == null) null else {
        val date = runCatching { LocalDate.parse(latest.date).format(FULL) }.getOrDefault(latest.date)
        ZoneUpdate.detect(latest, profile?.zones.orEmpty(), s.zonesDismissed, date)
    }
    SideEffect { if (s != null && read != null) onPresent(proposal != null) }
    if (proposal == null || s == null || !visible) return
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Nouveaux repères COROS", style = MaterialTheme.typography.titleSmall)
            proposal.changes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            Text("Zones du profil après mise à jour (tes autres repères sont conservés) :", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
            Text(proposal.block, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Portée de l'app : l'écriture et son « Annuler » aboutissent même si la carte disparaît aussitôt.
                Button(onClick = {
                    container.appScope.launch {
                        val current = container.db.profile().get() ?: AthleteProfileEntity()
                        container.db.profile().upsert(current.copy(zones = ZoneUpdate.apply(current.zones, proposal), updatedAt = System.currentTimeMillis()))
                        snack?.show("Zones du profil mises à jour", "Annuler") {
                            container.db.profile().get()?.let { container.db.profile().upsert(it.copy(zones = current.zones, updatedAt = current.updatedAt)) }
                        }
                    }
                }) { Text("Mettre à jour le profil") }
                TextButton(onClick = {
                    val before = s.zonesDismissed
                    container.appScope.launch {
                        container.settings.update { it.copy(zonesDismissed = proposal.signature) }
                        snack?.show("Proposition ignorée", "Annuler") { container.settings.update { it.copy(zonesDismissed = before) } }
                    }
                }) { Text("Ignorer") }
            }
        }
    }
}

/** FC max relevée au-dessus de celle du profil ([HrMax]) : proposer de la mettre à jour, les zones de FC en dépendent. */
@Composable
fun HrMaxCard(container: AppContainer, modifier: Modifier = Modifier, visible: Boolean = true, onPresent: (Boolean) -> Unit = {}) {
    val snack = LocalSnack.current
    // Profil enveloppé : « pas encore lu » ne se confond pas avec un profil sans FC max, qui ferait une proposition.
    val profileRead by remember { container.db.profile().observe().map { Done(it) } }.collectAsStateWithLifecycle(null)
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    val s = settings
    val zones = profileRead?.let { it.value?.zones.orEmpty() }
    val detection by produceState<Done<HrMax.Proposal?>?>(null, zones, s?.hrMaxDismissed) {
        if (s != null && zones != null) value = Done(runCatchingCancellable {
            val today = LocalDate.now()
            val details = container.db.details().between(today.minusDays(HrMax.WINDOW_DAYS).toString(), today.toString())
            HrMax.detect(details, zones, s.hrMaxDismissed, today)
        }.getOrNull())
    }
    val detected = detection
    val p = detected?.value
    SideEffect { if (detected != null) onPresent(p != null) }
    if (p == null || s == null || !visible) return
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Nouvelle FC max", style = MaterialTheme.typography.titleSmall)
            Text(p.text, style = MaterialTheme.typography.bodyMedium)
            Text("Tes zones de FC en dépendent. Pense à la changer aussi dans l'app COROS.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    container.appScope.launch {
                        val current = container.db.profile().get() ?: AthleteProfileEntity()
                        container.db.profile().upsert(current.copy(zones = HrMax.apply(current.zones, p), updatedAt = System.currentTimeMillis()))
                        snack?.show("FC max du profil mise à jour", "Annuler") {
                            container.db.profile().get()?.let { container.db.profile().upsert(it.copy(zones = current.zones, updatedAt = current.updatedAt)) }
                        }
                    }
                }) { Text("Mettre à jour le profil") }
                TextButton(onClick = {
                    val before = s.hrMaxDismissed
                    container.appScope.launch {
                        container.settings.update { it.copy(hrMaxDismissed = p.observed.bpm) }
                        snack?.show("Proposition ignorée", "Annuler") { container.settings.update { it.copy(hrMaxDismissed = before) } }
                    }
                }) { Text("Ignorer") }
            }
        }
    }
}

/**
 * Trois séances clés de suite plus rapides (ou plus lentes) que prévu : proposer de recaler le seuil de référence de
 * la charpente, sans IA. Accepté, il passe dans les allures, le correcteur et le brief d'Argon.
 */
@Composable
fun PaceDriftCard(container: AppContainer, modifier: Modifier = Modifier, visible: Boolean = true, onPresent: (Boolean) -> Unit = {}) {
    val snack = LocalSnack.current
    // Charpente enveloppée : « aucune charpente active » ne se confond pas avec « pas encore lue ».
    val frameRead by remember { container.db.frames().observeActive().map { Done(it) } }.collectAsStateWithLifecycle(null)
    val frame = frameRead?.value
    val detection by produceState<Done<Pair<PaceDrift.Proposal, Int>?>?>(null, frameRead) {
        if (frameRead != null) value = Done(runCatchingCancellable {
            val today = LocalDate.now()
            // Météo des séances passées (une prévision avec 8 semaines d'heures passées, gardée 1 h), lue au besoin.
            val s = container.settings.current()
            val hot: suspend (LocalDate) -> Boolean = { day ->
                val forecast = container.weatherService.forecast(com.timot.coroscoach.weather.WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 1, PaceDrift.DAYS.toInt())
                val hour = com.timot.coroscoach.agent.KeyWeather.usualStart(day, s.keySlotWeekdayHour, s.keySlotWeekendHour)
                com.timot.coroscoach.agent.KeyWeather.hours(forecast, day)[hour]?.let { com.timot.coroscoach.agent.HeatPace.of(it.temp, it.humidity) }?.shown == true
            }
            val proposal = PaceDrift.proposal(container.db, frame, today, hot) ?: return@runCatchingCancellable null
            val current = FrameFlow.paces(container.db, today)?.thresholdSec ?: return@runCatchingCancellable null
            proposal to current + proposal.offsetSec - (frame?.paceOffsetSec ?: 0)
        }.getOrNull())
    }
    val f = frame
    val detected = detection
    val found = detected?.value
    SideEffect { if (detected != null) onPresent(f != null && found != null) }
    if (f == null || found == null || !visible) return
    val (proposal, next) = found
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Allures à recaler", style = MaterialTheme.typography.titleSmall)
            Text("Tes ${proposal.checks.size} dernières séances clés ont été ${proposal.direction.label} :", style = MaterialTheme.typography.bodyMedium)
            proposal.checks.forEach { c ->
                Text(
                    "• ${c.date.format(DAY)} ${c.title} : ${Pace.format(c.actualSec)}/km pour ${Pace.format(c.lowSec)}-${Pace.format(c.highSec)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text("Seuil de référence : ${Pace.format(next - proposal.offsetSec + (f.paceOffsetSec ?: 0))} → ${Pace.format(next)}/km (zones, correcteur et brief de la semaine suivent).", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // « Annuler » ne remet que les champs touchés, sur la charpente telle qu'elle est à ce moment-là.
                Button(onClick = {
                    container.appScope.launch {
                        container.db.frames().updateFrame(f.copy(paceOffsetSec = proposal.offsetSec, paceOffsetDate = LocalDate.now().toString()))
                        snack?.show("Allures recalées", "Annuler") {
                            container.db.frames().active()?.takeIf { it.id == f.id }?.let {
                                container.db.frames().updateFrame(it.copy(paceOffsetSec = f.paceOffsetSec, paceOffsetDate = f.paceOffsetDate))
                            }
                        }
                    }
                }) { Text("Recaler") }
                TextButton(onClick = {
                    container.appScope.launch {
                        container.db.frames().updateFrame(f.copy(paceDriftDismissed = proposal.signature))
                        snack?.show("Proposition ignorée", "Annuler") {
                            container.db.frames().active()?.takeIf { it.id == f.id }?.let {
                                container.db.frames().updateFrame(it.copy(paceDriftDismissed = f.paceDriftDismissed))
                            }
                        }
                    }
                }) { Text("Ignorer") }
            }
        }
    }
}

/** Course à venir sans temps visé : objectif suggéré par l'app (sans IA) ou proposé par le coach. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun GoalSuggestionBlock(
    race: com.timot.coroscoach.data.db.RaceEntity,
    suggestion: GoalSuggestion.Suggestion?,
    onApply: (GoalSuggestion.Suggestion) -> Unit,
    onAsk: (GoalSuggestion.Suggestion?) -> Unit,
    /** Objectif saisi à la main (suggestion modifiée ou temps libre), sans IA. */
    onSet: (String) -> Unit = {},
    /** Temps visé écrit dans le nom COROS (« 43:00-43:30 ») : proposé en premier, c'est le choix de l'athlète. */
    nameGoal: String? = null,
) {
    var editing by remember(race.id) { mutableStateOf(false) }
    var typed by remember(race.id, suggestion?.goal, nameGoal) { mutableStateOf(nameGoal ?: suggestion?.goal.orEmpty()) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.tertiaryContainer, KShapes.field)
            .padding(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        if (nameGoal != null && !editing) {
            Text("Objectif écrit dans le nom : $nameGoal", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(
                "Repris du calendrier COROS, pas encore enregistré comme objectif" +
                    (suggestion?.let { " (suggestion de l'app : ${it.goal})." } ?: "."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSet(nameGoal) }, colors = pendingButtonColors()) { Text("Appliquer") }
                OutlinedButton(
                    onClick = { editing = true },
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onTertiaryContainer),
                ) { Text("Modifier") }
            }
            return@Column
        }
        if (suggestion != null) {
            Text("Objectif suggéré : ${suggestion.goal}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(suggestion.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
        } else {
            Text("Pas d'objectif chiffré", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(
                if (GoalSuggestion.isRoadRun(race)) {
                    "Une suggestion apparaîtra avec les prédictions COROS (check-in du matin ou synchro de Suivi). Le coach peut déjà en proposer une."
                } else {
                    "Pas de calcul automatique hors course sur route (trail, vélo) : le coach peut en proposer un."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (editing) {
            androidx.compose.material3.OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text("Objectif (ex. 40:00, 1:31:30 ou « finir »)") },
                singleLine = true,
                isError = typed.isNotBlank() && !GoalSuggestion.isValidGoal(typed),
                modifier = Modifier.fillMaxWidth(),
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = GoalSuggestion.isValidGoal(typed), onClick = { onSet(typed); editing = false }) { Text("Enregistrer") }
                androidx.compose.material3.TextButton(onClick = { editing = false }) { Text("Annuler", color = MaterialTheme.colorScheme.onTertiaryContainer) }
            }
            return@Column
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestion?.let { Button(onClick = { onApply(it) }, colors = pendingButtonColors()) { Text("Appliquer") } }
            OutlinedButton(
                onClick = { editing = true },
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onTertiaryContainer),
            ) { Text(if (suggestion != null) "Modifier" else "Saisir") }
            // Texte et bord sur la couleur du bloc : lisibles en thème clair comme sombre.
            OutlinedButton(
                onClick = { onAsk(suggestion) },
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onTertiaryContainer),
            ) { Text("Proposer avec le coach") }
        }
    }
}

/** Objectif déjà défini : affiché, et modifiable à la main (sans IA). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun GoalEditRow(race: com.timot.coroscoach.data.db.RaceEntity, onSave: (String) -> Unit) {
    var editing by remember(race.id) { mutableStateOf(false) }
    var typed by remember(race.id, race.goal) { mutableStateOf(race.goal) }
    if (!editing) {
        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Objectif : ${race.goal}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { typed = race.goal; editing = true }) { Text("Modifier") }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            label = { Text("Objectif (ex. 40:00, 1:31:30 ou « finir »)") },
            singleLine = true,
            isError = typed.isNotBlank() && !GoalSuggestion.isValidGoal(typed),
            modifier = Modifier.fillMaxWidth(),
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = GoalSuggestion.isValidGoal(typed), onClick = { onSave(GoalSuggestion.cleaned(typed)); editing = false }) { Text("Enregistrer") }
            androidx.compose.material3.TextButton(onClick = { editing = false }) { Text("Annuler") }
        }
    }
}

/** Charge de séance hebdo (durée × RPE, Foster) et signaux de surcharge. */
@Composable
fun LoadCard(
    metrics: List<DailyMetricEntity>,
    activities: List<ActivityLogEntity>,
    debriefs: List<ActivityDebriefEntity>,
    weeks: Int,
    today: LocalDate,
    colors: ChartColors,
    strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity> = emptyList(),
) {
    val report = LoadMonitor.compute(metrics, activities, debriefs, today, strength = strength)
    val weekly = weeklyLoad(activities, debriefs, weeks, today, strength)
    val subtitle = buildString {
        if (report.signals.isEmpty()) append("Aucun signal de surcharge") else append(report.signals.joinToString("\n") { (if (it.level == LoadMonitor.Level.ALERT) "Alerte : " else "• ") + it.short.replaceFirstChar { c -> c.uppercase() } })
        append("\n7 derniers jours : ${report.weekLoad}")
        report.chronicWeekLoad?.let { append(" · moyenne 4 sem. : $it") }
        report.monotony?.let { append("\nMonotonie ${String.format(java.util.Locale.FRENCH, "%.1f", it)}") }
    }
    ChartCard(
        title = "Charge de séance (Foster)",
        subtitle = subtitle,
        colors = colors,
        info = DashboardText.INFO_FOSTER,
        table = listOf("Semaine", "Charge") to weekly.reversed().map { (start, load) -> listOf(start.format(DAY), "$load") },
    ) {
        BarChart(
            xLabels = weekly.map { it.first.format(DAY) },
            bars = weekly.map { (_, load) -> listOf(BarSegment("Charge", KColors.Load, load.toFloat())) },
            colors = colors,
            reference = report.chronicWeekLoad?.let { ReferenceLine(it.toFloat(), "moy. 4 sem.") },
            valueFormat = { "${it.roundToInt()}" },
        )
    }
}

private fun weeklyLoad(
    activities: List<ActivityLogEntity>,
    debriefs: List<ActivityDebriefEntity>,
    weeks: Int,
    end: LocalDate,
    strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
): List<Pair<LocalDate, Int>> {
    val rpe = debriefs.mapNotNull { d -> d.rpe?.let { d.labelId to it } }.toMap()
    val first = DashboardStats.weekStart(end).minusWeeks((weeks - 1).toLong())
    return LoadMonitor.daily(activities, rpe, first, end, strength)
        .groupBy { DashboardStats.weekStart(it.date) }
        .map { (start, days) -> start to days.sumOf { it.load }.roundToInt() }
        .sortedBy { it.first }
}

private class ReviewData(
    val period: MonthlyReview.Period,
    val weeks: Int,
    val activities: List<ActivityLogEntity>,
    val metrics: List<DailyMetricEntity>,
    val debriefs: List<ActivityDebriefEntity>,
    val strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
)

/**
 * Graphiques du bilan mensuel (8 semaines jusqu'à la fin de la période) ou du bilan de fin de bloc (tout le bloc),
 * affichés en tête de la discussion.
 */
@Composable
fun MonthlyCharts(container: AppContainer, conversation: ConversationEntity) {
    val colors = chartColors()
    val created = Instant.ofEpochMilli(conversation.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
    val data by produceState<ReviewData?>(null, conversation.id) {
        val races = container.db.races().all()
        val block = races.firstOrNull { it.blockReviewConversationId == conversation.id }?.let { BlockReview.period(it, races) }
        val period = block ?: MonthlyReview.periodFor(created)
        val weeks = block?.let { (ChronoUnit.DAYS.between(DashboardStats.weekStart(it.from), it.to) / 7 + 1).toInt() } ?: 8
        val from = DashboardStats.weekStart(period.to).minusWeeks(weeks.toLong()).toString()
        value = ReviewData(
            period,
            weeks,
            container.db.metrics().activitiesBetween(from, period.to.toString()),
            container.db.metrics().between(from, period.to.toString()),
            container.db.debriefs().all(),
            container.db.strength().since(from),
        )
    }
    val review = data ?: return
    val period = review.period
    val weeks = review.weeks
    val activities = review.activities
    val metrics = review.metrics
    val debriefs = review.debriefs
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Bilan de ${period.label}", style = MaterialTheme.typography.titleSmall)
        val weekly = DashboardStats.weeklyVolume(activities, weeks, period.to)
        val categories = DashboardStats.SportCategory.entries
        ChartCard(
            title = "Volume hebdomadaire (h)",
            subtitle = "$weeks semaines jusqu'au ${period.to.format(DAY)}, tous sports.",
            colors = colors,
            info = DashboardText.INFO_VOLUME,
            legend = categories.mapIndexed { i, c -> LegendItem(c.label, sportColor(c), isLine = false) },
            table = (listOf("Semaine") + categories.map { it.label }) to weekly.reversed().map { (start, hours) ->
                listOf(start.format(DAY)) + categories.map { DashboardStats.hm((hours[it] ?: 0.0) * 60) }
            },
        ) {
            BarChart(
                xLabels = weekly.map { it.first.format(DAY) },
                bars = weekly.map { (_, hours) -> categories.mapIndexed { i, c -> BarSegment(c.label, sportColor(c), (hours[c] ?: 0.0).toFloat()) } },
                colors = colors,
                valueFormat = { DashboardStats.hm(it * 60.0) },
            )
        }
        LoadCard(metrics, activities, debriefs, weeks, period.to, colors, review.strength)
        val starts = weekly.map { it.first }
        fun weeklyAverage(value: (DailyMetricEntity) -> Int?) = starts.map { start ->
            metrics.filter { it.date >= start.toString() && it.date < start.plusDays(7).toString() }.mapNotNull(value).takeIf { it.isNotEmpty() }?.average()?.toFloat()
        }
        val hrv = weeklyAverage { it.hrv }
        val rhr = weeklyAverage { it.restingHr }
        ChartCard(
            title = "Forme : VFC et FC repos (moyennes hebdo)",
            subtitle = null,
            colors = colors,
            info = DashboardText.INFO_FORM_TREND,
            legend = listOf(LegendItem("VFC (ms)", KColors.Recovery, isLine = true), LegendItem("FC repos (bpm)", KColors.Fair, isLine = true)),
            table = listOf("Semaine", "VFC", "FC repos") to starts.indices.reversed().map { i ->
                listOf(starts[i].format(DAY), hrv[i]?.let { "${it.roundToInt()} ms" } ?: "—", rhr[i]?.let { "${it.roundToInt()} bpm" } ?: "—")
            },
        ) {
            LineChart(
                xLabels = starts.map { it.format(DAY) },
                series = listOf(
                    LineSeries("VFC", KColors.Recovery, hrv) { "${it.roundToInt()} ms" },
                    LineSeries("FC repos", KColors.Fair, rhr) { "${it.roundToInt()} bpm" },
                ),
                colors = colors,
            )
        }
    }
}

/**
 * Bouton d'une décision en attente (objectif suggéré) : ambre « à valider », pour que la Craie reste l'unique
 * action principale de l'écran.
 */
@Composable
private fun pendingButtonColors() = androidx.compose.material3.ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.tertiary,
    contentColor = MaterialTheme.colorScheme.onTertiary,
)
