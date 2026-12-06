package com.timot.coroscoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DashboardText
import com.timot.coroscoach.agent.GoalSuggestion
import com.timot.coroscoach.agent.PredictionCheck
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.ui.charts.ChartCard
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.DatedPoint
import com.timot.coroscoach.ui.charts.LegendItem
import com.timot.coroscoach.ui.charts.ReferenceLine
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.ui.charts.InfoToggle
import com.timot.coroscoach.ui.charts.TextCard
import com.timot.coroscoach.ui.charts.TimelineChart
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.ui.charts.minuteTick
import com.timot.coroscoach.ui.theme.KColors
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)
private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMM yy", Locale.FRENCH)

/** Période du graphique. */
private enum class Period(val label: String, val years: Long?) { YEAR("1 an", 1), THREE("3 ans", 3), ALL("Tout", null) }

/**
 * Courses passées (segment « Passées » de l'onglet Courses) : un sélecteur (toutes, une distance, trail, un format
 * de triathlon) pilote les chiffres de tête, le graphique d'évolution et la liste. Une course s'ouvre en fiche.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PastRaces(
    container: AppContainer,
    races: List<RaceEntity>,
    exponent: Double?,
    check: PredictionCheck.Report,
    today: LocalDate,
    contentPadding: PaddingValues,
    onEdit: (RaceEntity) -> Unit,
    onAdd: () -> Unit,
    onFind: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = chartColors()
    val riegel = exponent ?: GoalSuggestion.RIEGEL
    var choiceKey by rememberSaveable { mutableStateOf(RaceHistory.ALL_KEY) }
    var opened by remember { mutableStateOf<Long?>(null) }

    // Calculs dérivés de la liste des courses : refaits seulement quand elle change (ou le choix du sélecteur).
    val all = remember(races, today) { RaceHistory.entries(races, today) }
    val choices = remember(races, today) { RaceHistory.choices(races, today) }
    val choice = choices.firstOrNull { it.key == choiceKey } ?: choices.first()
    val progress = remember(races, riegel) { RaceHistory.progress(races, riegel) }
    val series = progress.firstOrNull { it.key == RaceHistory.seriesKey(choice.key) }
    val shown = remember(all, choice.key) { all.filter { RaceHistory.matches(it, choice.key) } }
    val summary = remember(series, shown.size, today) { RaceHistory.summary(series, shown.size, today) }
    val goal = remember(races, choice.key, today, riegel) { RaceHistory.goalLine(races, choice.key, today, riegel) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (all.isEmpty()) {
            item { EmptyHistory(onAdd = onAdd, onFind = onFind) }
            return@LazyColumn
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { c -> FilterChip(selected = c.key == choice.key, onClick = { choiceKey = c.key }, label = { Text(c.label) }) }
            }
        }
        item { SummaryTiles(summary, series, choice.key, colors) }
        if (choice.key == RaceHistory.ALL_KEY) {
            item { RecordBoard(races, riegel, exponent, colors) { choiceKey = it } }
        }
        series?.let { s ->
            item(key = "chart-${s.key}") {
                ProgressCard(s, goal, today, colors)
            }
        }
        if (series == null && shown.isNotEmpty()) {
            item {
                Text(
                    if (choice.key == "trail") "Saisis le D+ de tes trails pour suivre ton allure au km-effort." else "Il faut deux courses sur route pour tracer l'équivalent 10 km.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (choice.key == RaceHistory.ALL_KEY) item { PredictionCheckCard(check, races, today) }
        shown.groupBy { it.date.take(4) }.forEach { (year, list) ->
            item(key = "y$year-${choice.key}") {
                YearGroup(year, list, series, colors) { opened = it.id }
            }
        }
    }

    opened?.let { id ->
        races.firstOrNull { it.id == id }?.let { race ->
            val snack = LocalSnack.current
            RaceSheet(
                race = race,
                exponent = riegel,
                predictionLine = PredictionCheck.raceLine(check, race),
                colors = colors,
                onDismiss = { opened = null },
                onEdit = { opened = null; onEdit(race) },
                onRemove = {
                    opened = null
                    scope.launch { container.db.races().update(race.copy(dismissed = true)) }
                    snack?.show("Course retirée", "Annuler") { container.db.races().update(race) }
                },
            )
        }
    }
}

@Composable
private fun EmptyHistory(onAdd: () -> Unit, onFind: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 24.dp)) {
        Text("Aucune course passée pour l'instant.", style = MaterialTheme.typography.titleMedium)
        Text(
            "Ajoute tes résultats officiels (route, trail, triathlon) : l'app en tire tes records, l'évolution de tes chronos " +
                "et ce qu'ils valent sur les autres distances. Le coach peut aussi les retrouver dans ton historique COROS.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = onAdd) { Text("Ajouter un résultat") }
        OutlinedButton(onClick = onFind) { Text("Retrouver mes courses dans COROS") }
    }
}

/** Courses passées : temps réel face à la prédiction COROS d'avant-course et à l'objectif (style des cartes de Suivi). */
@Composable
private fun PredictionCheckCard(check: PredictionCheck.Report, races: List<RaceEntity>, today: LocalDate) {
    val next = PredictionCheck.next(races, today)
    if (check.entries.isEmpty() && next == null) return
    val colors = chartColors()
    TextCard("Prédictions face aux résultats", PredictionCheck.verdict(check, next), colors, info = DashboardText.INFO_PREDICTIONS) {
        check.entries.takeLast(5).reversed().forEach { Text(PredictionCheck.line(it), color = colors.textPrimary, fontSize = 12.sp) }
    }
}

/** Valeur d'une série : temps, ou allure au km-effort. */
private fun value(series: RaceHistory.Progress?, seconds: Int): String =
    series?.let { RaceHistory.progressValue(it, seconds) } ?: RaceResults.format(seconds)

private fun monthYear(race: RaceEntity): String = runCatching { LocalDate.parse(race.date).format(MONTH_YEAR) }.getOrDefault(race.date)

/** Record, dernière course, évolution sur 12 mois, nombre de courses du choix (deux rangées de deux tuiles). */
@Composable
private fun SummaryTiles(summary: RaceHistory.Summary, series: RaceHistory.Progress?, key: String, colors: ChartColors) {
    val tenK = key == RaceHistory.ALL_KEY
    val suffix = if (tenK) " (équiv. 10 km)" else ""
    val yearDelta = summary.yearDelta
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TileRow {
            StatTile(
                label = "Record$suffix",
                value = summary.record?.let { value(series, it.second).removeSuffix(" /km-effort") } ?: "—",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                color = KColors.Endurance,
                caption = summary.record?.let { monthYear(it.first) },
            )
            StatTile(
                label = "Dernière$suffix",
                value = summary.last?.let { value(series, it.second).removeSuffix(" /km-effort") } ?: "—",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                caption = summary.last?.let { monthYear(it.first) },
            )
        }
        TileRow {
            StatTile(
                label = "Sur 12 mois",
                value = yearDelta?.let { RaceResults.delta(it, 0) } ?: "—",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                color = when {
                    yearDelta == null || yearDelta == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
                    yearDelta < 0 -> colors.good
                    else -> colors.bad
                },
                caption = when {
                    yearDelta == null -> "pas de course à comparer"
                    yearDelta < 0 -> "plus rapide que les 12 mois d'avant"
                    yearDelta > 0 -> "plus lent que les 12 mois d'avant"
                    else -> "comme les 12 mois d'avant"
                },
            )
            StatTile(
                label = "Courses",
                value = summary.count.toString(),
                modifier = Modifier.weight(1f).fillMaxHeight(),
                caption = if (series?.pace == true) "allure au km-effort" else null,
            )
        }
    }
}

/** Records par distance (route), par format (triathlon), allure au km-effort (trail) ; toucher une case ouvre son choix. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordBoard(races: List<RaceEntity>, riegel: Double, exponent: Double?, colors: ChartColors, onPick: (String) -> Unit) {
    val road = remember(races) { RaceResults.records(races) }
    val tri = remember(races) { RaceHistory.triRecords(races) }
    val trail = remember(races) { RaceHistory.trailRecords(races).entries.minByOrNull { (_, r) -> RaceHistory.time(r)!! / RaceHistory.effortKm(r)!! } }
    if (road.isEmpty() && tri.isEmpty() && trail == null) return
    val best = remember(races, riegel) { RaceHistory.best(races, riegel) }
    var showInfo by remember { mutableStateOf(false) }
    SectionCard(spacing = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Records", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            InfoToggle(showInfo, colors) { showInfo = !showInfo }
        }
        if (showInfo) InfoPanel(DashboardText.INFO_HISTORY, colors)
        best?.let { Text("Meilleure performance sur route : ${RaceHistory.bestLine(it)}.", style = MaterialTheme.typography.bodyMedium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            road.forEach { (s, r) -> RecordCell(s.label, RaceResults.format(RaceHistory.time(r)!!), monthYear(r), colors) { onPick(s.name) } }
            trail?.let { (_, r) -> RecordCell("Trail", RaceHistory.pace(r)?.removeSuffix(" /km-effort").orEmpty(), "/km-effort", colors) { onPick("trail") } }
            tri.forEach { (f, r) -> RecordCell("Triathlon ${f.name}", RaceResults.format(RaceHistory.time(r)!!), monthYear(r), colors) { onPick("tri_${f.key}") } }
        }
        Text(
            if (exponent != null) "Équivalences avec ton exposant de Riegel (${"%.2f".format(Locale.FRENCH, exponent)})." else "Équivalences : formule de Riegel, exposant 1,06.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecordCell(label: String, value: String, detail: String, colors: ChartColors, onClick: () -> Unit) {
    Column(
        Modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "Voir $label", onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, color = colors.textSecondary, fontSize = 12.sp)
        Text(value, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, style = TextStyle(fontFeatureSettings = "tnum"))
        Text(detail, color = colors.muted, fontSize = 11.sp)
    }
}

/**
 * Évolution des chronos (façon MyDataRun) : plus rapide en haut, record entouré, objectif de la prochaine course en
 * pointillés, période (1 an, 3 ans, tout). Les courses C et les accompagnements sont déjà écartés par [RaceHistory.progress].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressCard(series: RaceHistory.Progress, goal: Pair<Int, String>?, today: LocalDate, colors: ChartColors) {
    var period by rememberSaveable { mutableStateOf(Period.ALL) }
    val tenK = series.key == RaceHistory.TEN_K_KEY
    val from = period.years?.let { today.minusYears(it).toString() }
    val kept = series.points.filter { (race, _) -> from == null || race.date >= from }
    val filtered = series.copy(points = kept)
    fun label(race: RaceEntity, seconds: Int) = buildString {
        append("${RaceHistory.day(race)} · ${RaceLabels.shortName(race.name)} · ${RaceHistory.progressValue(series, seconds)}")
        if (tenK && RaceResults.Standard.of(RaceHistory.km(race)) != RaceResults.Standard.TEN) {
            append(" (${RaceResults.format(RaceHistory.time(race)!!)} sur ${RaceHistory.distanceLabel(race)})")
        }
    }
    val points = kept.map { (race, seconds) ->
        DatedPoint(LocalDate.parse(race.date).toEpochDay(), seconds.toFloat(), priorityColor(race.priority, colors), label(race, seconds))
    }
    val record = kept.minByOrNull { it.second }?.let { best -> points[kept.indexOf(best)] }
    val rows = kept.sortedByDescending { it.first.date }.map { (race, seconds) ->
        listOf(race.date, RaceLabels.shortName(race.name), RaceHistory.progressValue(series, seconds), race.priority)
    }
    ChartCard(
        title = if (tenK) "Évolution · équivalent 10 km" else "Évolution · ${series.label}",
        subtitle = if (kept.isEmpty()) "Aucune course sur la période." else RaceHistory.progressVerdict(filtered),
        colors = colors,
        legend = PRIORITY_NAMES.filterKeys { it != RacePriority.C }.map { (p, name) -> LegendItem("$p · $name", priorityColor(p, colors), isLine = false) },
        table = listOf("Date", "Course", if (series.pace) "Allure" else "Temps", "Priorité") to rows,
        info = DashboardText.INFO_PROGRESS,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TimelineChart(
                points = points,
                colors = colors,
                dateLabel = { LocalDate.ofEpochDay(it).format(MONTH_YEAR) },
                tickFormat = ::minuteTick,
                minSpan = if (series.pace) 30f else 60f,
                reference = goal?.let { (seconds, text) -> ReferenceLine(seconds.toFloat(), text.take(32)) },
                highlight = record?.takeIf { points.size > 1 },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Period.entries.forEach { p -> FilterChip(selected = period == p, onClick = { period = p }, label = { Text(p.label) }) }
            }
            Text(
                if (series.pace) "Plus haut = plus rapide (allure au km-effort)." else "Plus haut = plus rapide.",
                color = colors.muted,
                fontSize = 11.sp,
            )
        }
    }
}

/** Année : en-tête avec le meilleur du choix, puis une ligne par course. */
@Composable
private fun YearGroup(year: String, races: List<RaceEntity>, series: RaceHistory.Progress?, colors: ChartColors, onOpen: (RaceEntity) -> Unit) {
    val ids = races.map { it.id }.toSet()
    val best = series?.points?.filter { it.first.id in ids }?.minByOrNull { it.second }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            buildString {
                append("$year · ${races.size} course" + if (races.size > 1) "s" else "")
                best?.let { append(" · meilleur ${value(series, it.second)}") }
                if (series?.key == RaceHistory.TEN_K_KEY && best != null) append(" (équiv.)")
            },
            style = MaterialTheme.typography.titleSmall,
            color = colors.textSecondary,
        )
        SectionCard(spacing = 0.dp) {
            races.forEachIndexed { i, race ->
                if (i > 0) RowDivider()
                RaceRow(race, colors) { onOpen(race) }
            }
        }
    }
}

/** Ligne de course : badge de priorité, nom, date et distance ; temps et allure à droite. */
@Composable
private fun RaceRow(race: RaceEntity, colors: ChartColors, onClick: () -> Unit) {
    val time = RaceHistory.time(race)
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Ouvrir la fiche de ${RaceLabels.shortName(race.name)}", onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PriorityBadge(race.priority, colors)
        Column(Modifier.weight(1f)) {
            Text(RaceLabels.shortName(race.name), color = colors.textPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                // Ligne courte : sans la parenthèse du km-effort (dans la fiche).
                listOfNotNull(runCatching { LocalDate.parse(race.date).format(SHORT_DAY) }.getOrNull(), RaceHistory.distanceLabel(race)?.substringBefore(" (")).joinToString(" · "),
                color = colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                time?.let(RaceResults::format) ?: "—",
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Text(
                // Allure au km sans unité ; au km-effort (trail), unité gardée : ce n'est pas la même mesure.
                listOfNotNull(RaceHistory.pace(race)?.removeSuffix(" /km"), if (race.officialSeconds == null && time != null) "montre" else null)
                    .joinToString(" · "),
                color = colors.muted,
                fontSize = 11.sp,
            )
        }
    }
}

/** Fiche d'une course : résultat, équivalences, temps intermédiaires, notes ; Modifier, Retirer. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RaceSheet(
    race: RaceEntity,
    exponent: Double,
    predictionLine: String?,
    colors: ChartColors,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PriorityBadge(race.priority, colors, size = 36)
                Column(Modifier.weight(1f)) {
                    Text(RaceLabels.shortName(race.name), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${RaceHistory.day(race)} · priorité ${race.priority} (${PRIORITY_NAMES[race.priority].orEmpty()})",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
            Text(
                listOfNotNull(RaceHistory.distanceLabel(race), RaceHistory.timeLabel(race) ?: "temps à saisir", RaceHistory.pace(race)).joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge,
            )
            RaceHistory.splits(race)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            RaceHistory.equivalenceText(race, exponent)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary) }
            predictionLine?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary) }
            if (race.name != RaceLabels.shortName(race.name)) Text("Nom COROS : ${race.name}", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            if (RaceHistory.kind(race) == RaceHistory.Kind.TRAIL && race.elevationGainM == null) {
                Text("D+ à saisir pour l'allure au km-effort et les équivalences.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            if (race.officialSeconds == null && race.resultSeconds != null) {
                Text("Temps de la montre : saisis le temps officiel avec Modifier.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            if (race.notes.isNotBlank()) Text(race.notes, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = onEdit) { Text("Modifier") }
                OutlinedButton(onClick = onRemove) { Text("Retirer") }
            }
            Text("Une course retirée reste réactivable dans Courses (Ignorées).", style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}

