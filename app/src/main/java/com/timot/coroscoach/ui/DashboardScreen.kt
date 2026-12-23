package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DashboardStats
import com.timot.coroscoach.agent.DashboardText
import com.timot.coroscoach.agent.FitnessHistory
import com.timot.coroscoach.agent.GoalSuggestion
import com.timot.coroscoach.agent.IntensityMix
import com.timot.coroscoach.agent.PredictionCheck
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.RunningForm
import com.timot.coroscoach.agent.ScreenContext
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.charts.Band
import com.timot.coroscoach.ui.charts.BarChart
import com.timot.coroscoach.ui.charts.BarSegment
import com.timot.coroscoach.ui.charts.ChartCard
import com.timot.coroscoach.ui.charts.HBar
import com.timot.coroscoach.ui.charts.HorizontalBars
import com.timot.coroscoach.ui.charts.LegendItem
import com.timot.coroscoach.ui.charts.LineChart
import com.timot.coroscoach.ui.charts.LineSeries
import com.timot.coroscoach.ui.charts.ReferenceLine
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.ui.charts.sportColor
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.agent.StrengthStats
import com.timot.coroscoach.agent.Limiter
import com.timot.coroscoach.agent.Trajectory
import com.timot.coroscoach.ui.theme.HeroNumberStyle
import com.timot.coroscoach.ui.theme.KColors
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import java.util.Locale

/** Dernière synchronisation par période (mémoire du processus) : évite de réinterroger COROS à chaque visite. */
private object DashboardSyncMemo {
    val lastSync = mutableMapOf<Int, Long>()
    const val TTL_MS = 3 * 60 * 60 * 1000L
}

private val DAY = DateTimeFormatter.ofPattern("dd/MM")
private val YEAR_DAY = DateTimeFormatter.ofPattern("dd/MM/yy")

/** Tableau de bord sans LLM : historique COROS accumulé localement (VFC, sommeil, FC repos, charge, volume). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    container: AppContainer,
    openDraft: (String) -> Unit = {},
    onAskCoach: (String, String) -> Unit = { _, _ -> },
    /** Séance de muscu série par série, et meilleures performances par exercice. */
    openStrength: () -> Unit = {},
    openStrengthDate: (String) -> Unit = { openStrength() },
    openGym: () -> Unit = {},
    openRecords: () -> Unit = {},
    /** Réglages (reconnexion COROS quand la session a expiré). */
    openSettings: () -> Unit = {},
) {
    val colors = chartColors()
    val scope = rememberCoroutineScope()
    var weeks by rememberSaveable { mutableIntStateOf(4) }
    val today = rememberToday()
    val metrics by remember(today.minusWeeks(9).toString()) { container.db.metrics().observeSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    val activities by remember(today.minusWeeks(9).toString()) { container.db.metrics().observeActivitiesSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    val strength by remember(today.minusWeeks(9).toString()) { container.db.strength().observeSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    val allStrength by remember { container.db.strength().observeAll() }.collectAsStateWithLifecycle(emptyList())
    // Natation sur 26 semaines : la progression des étapes se rejoue depuis la première séance.
    val swims by remember(today.minusWeeks(26).toString()) { container.db.swim().observeSince(today.minusWeeks(26).toString()) }.collectAsStateWithLifecycle(emptyList())
    val predictions by remember(today.minusWeeks(9).toString()) { container.db.predictions().observeSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    val races by remember { container.db.races().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val allPredictions by remember { container.db.predictions().observeAll() }.collectAsStateWithLifecycle(emptyList())
    // Charge sur un an, pour la seule carte « Forme sur un an ».
    val yearMetrics by remember(today.minusDays(FitnessHistory.DAYS + 7).toString()) {
        container.db.metrics().observeSince(today.minusDays(FitnessHistory.DAYS + 7).toString())
    }.collectAsStateWithLifecycle(emptyList())
    val forms by remember(today.minusWeeks(RunningForm.HISTORY_WEEKS).toString()) {
        container.db.runningForm().observeSince(today.minusWeeks(RunningForm.HISTORY_WEEKS).toString())
    }.collectAsStateWithLifecycle(emptyList())
    val check = remember(races, allPredictions) { PredictionCheck.compute(races, allPredictions) }
    val debriefs by remember(today.minusWeeks(9).toString()) { container.db.debriefs().observeSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    val details by remember(today.minusWeeks(9).toString()) { container.db.details().observeSince(today.minusWeeks(9).toString()) }.collectAsStateWithLifecycle(emptyList())
    // Vrai dès que la base a répondu : évite d'afficher l'état vide pendant la première lecture.
    val metricsLoaded by remember(today.minusWeeks(9).toString()) {
        container.db.metrics().observeSince(today.minusWeeks(9).toString()).map { true }
    }.collectAsStateWithLifecycle(false)
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun sync(force: Boolean) {
        val last = DashboardSyncMemo.lastSync[weeks] ?: 0L
        if (!force && System.currentTimeMillis() - last < DashboardSyncMemo.TTL_MS) return
        if (progress != null) return
        scope.launch {
            error = null
            progress = 0 to 1
            runCatchingCancellable {
                container.dashboardSync.sync(weeks, today, force) { done, total -> progress = done to total }
            }.onSuccess { DashboardSyncMemo.lastSync[weeks] = System.currentTimeMillis() }
                .onFailure { error = it.message ?: it.javaClass.simpleName }
            progress = null
        }
    }

    LaunchedEffect(weeks) { sync(force = false) }

    val days = (0 until 7 * weeks).map { today.minusDays((7L * weeks - 1) - it) }
    val labels = days.map { it.format(DAY) }
    val byDate = metrics.associateBy { it.date }
    val row = days.map { byDate[it.toString()] }

    // Un onglet par page, au doigt ou par la barre : seuls l'onglet affiché (et son voisin pendant le geste) sont dessinés.
    // Glisser sur un graphique y déplace la sélection ; ailleurs, il change d'onglet.
    val pager = rememberPagerState { DashboardTab.entries.size }
    val tab = DashboardTab.entries[pager.currentPage]
    var sport by rememberSaveable { mutableStateOf<DashboardStats.SportCategory?>(null) }

    val windowStart = DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
    val present = listOf(
        DashboardStats.SportCategory.RUN,
        DashboardStats.SportCategory.BIKE,
        DashboardStats.SportCategory.SWIM,
        DashboardStats.SportCategory.STRENGTH,
    ).filter { c -> activities.any { it.date >= windowStart && DashboardStats.category(it.sport) == c } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Suivi")
                        val recoveryAt by container.readings.recovery.collectAsStateWithLifecycle()
                        SyncAgeText(listOfNotNull(container.syncMemo.lastAt(), recoveryAt?.at).maxOrNull().takeIf { progress == null })
                    }
                },
                actions = {
                    AskCoachPill {
                        val focus = when (tab) {
                            DashboardTab.FORME -> ScreenContext.form(weeks, predictions, races, today, Limiter.assess(races, activities, details, predictions, today)?.takeIf { it.informative }?.let(Limiter::describe), FitnessHistory.describe(allPredictions, yearMetrics, today))
                            DashboardTab.CHARGE -> ScreenContext.load(
                                weeks, metrics, activities, debriefs, today,
                                IntensityMix.describe(IntensityMix.period(activities, details, predictions, windowStart, today.toString())),
                                strength,
                            )
                            DashboardTab.RECUP -> ScreenContext.recovery(weeks, metrics, today)
                            DashboardTab.VOLUME -> ScreenContext.volume(weeks, activities, strength, today, swims)
                            DashboardTab.FOULEE -> ScreenContext.runningForm(forms, today)
                        }
                        onAskCoach("Suivi · ${tab.label}", focus)
                    }
                    IconButton(onClick = { sync(force = true) }) { Icon(Icons.Filled.Refresh, contentDescription = "Resynchroniser") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            // Barre fixe : onglets, période, synchro.
            // Onglets fixes, sans la marge de 16 dp des onglets Material : les cinq libellés restent entiers avec une
            // grande taille de police.
            TabRow(selectedTabIndex = pager.currentPage) {
                DashboardTab.entries.forEach { t ->
                    Tab(selected = tab == t, onClick = { scope.launch { pager.animateScrollToPage(t.ordinal) } }, modifier = Modifier.height(48.dp)) {
                        FitLabel(t.label, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Période : choix explicite, partagé par tous les onglets.
                ChoiceChips(listOf(4 to "4 sem.", 8 to "8 sem."), weeks, { weeks = it }, Modifier.padding(top = 8.dp))
                progress?.let { (done, total) ->
                    LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                    Text("Lecture de l'historique COROS ($done/$total)…", style = MaterialTheme.typography.bodySmall)
                }
                // Fermable : sous les onglets, il ne doit pas confisquer l'écran (réapparaît à la prochaine erreur différente).
                var errorDismissed by remember(error) { mutableStateOf(false) }
                error?.takeIf { !errorDismissed }?.let {
                    ErrorRetry(it, onRetry = { sync(force = true) }, Modifier.padding(vertical = 4.dp), onSettings = openSettings, onDismiss = { errorDismissed = true })
                }
            }

            // Pendant une resynchro, on garde le rendu précédent atténué (pas de squelette, pas de saut).
            // Tirer vers le bas relit COROS, comme le bouton Rafraîchir.
            // Vraiment rien à montrer : ni métriques, ni activités, ni foulée (une montre sans VFC a quand même du volume).
            if (metricsLoaded && metrics.isEmpty() && activities.isEmpty() && forms.isEmpty() && progress == null) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    SectionCard(spacing = 8.dp) {
                        Text("Pas encore de données COROS", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "Le suivi se construit à partir de l'historique de ta montre : VFC, sommeil, charge, volume. Lance une lecture pour le remplir.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = { sync(force = true) }, Modifier.heightIn(min = 48.dp)) { Text("Lire l'historique") }
                    }
                }
            } else RefreshBox(progress != null, { sync(force = true) }, Modifier.fillMaxWidth().weight(1f)) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { page ->
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
                    .alpha(if (progress != null) 0.8f else 1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TabTiles(tabTiles(DashboardTab.entries[page], metrics, predictions, activities, races, weeks, today), colors)
                when (DashboardTab.entries[page]) {
                DashboardTab.FORME -> {
                // Zones et dérive d'allure : propositions à valider, affichées sur l'accueil seulement.
                EfficiencyCard(activities, details, colors)
                TrajectoryCard(
                    predictions, races, days, labels, today, colors, check,
                    onApplyGoal = { race, s -> scope.launch { container.db.races().update(race.copy(goal = GoalSuggestion.applied(race, s))) } },
                    onAskGoal = { race, s -> openDraft(GoalSuggestion.draft(race, s)) },
                    onSetGoal = { race, g -> scope.launch { container.db.races().update(race.copy(goal = GoalSuggestion.applied(race, g))) } },
                    onReplaceGoal = { race, g -> scope.launch { container.db.races().update(race.copy(goal = g)) } },
                )
                LimiterCard(activities, details, predictions, races, today, colors)
                FitnessYearCard(allPredictions, yearMetrics, today, colors)
                }
                DashboardTab.CHARGE -> {
                run {
                    ChartCard(
                        title = "Charge d'entraînement (COROS)",
                        subtitle = DashboardText.loadVerdict(metrics.filter { it.date <= today.toString() }),
                        colors = colors,
                        info = DashboardText.INFO_LOAD,
                        legend = listOf(
                            LegendItem("Court terme (fatigue)", KColors.Load, isLine = true),
                            LegendItem("Long terme (condition)", KColors.Fair, isLine = true),
                        ),
                        table = listOf("Date", "Court", "Long", "Ratio") to days.indices.reversed().mapNotNull { i ->
                            row[i]?.takeIf { it.shortLoad != null }?.let {
                                listOf(labels[i], "${it.shortLoad}", "${it.longLoad ?: "—"}", it.loadRatio?.let { r -> "%.2f".format(Locale.FRENCH, r) } ?: "—")
                            }
                        },
                    ) {
                        LineChart(
                            xLabels = labels,
                            series = listOf(
                                LineSeries("court terme", KColors.Load, row.map { it?.shortLoad?.toFloat() }) { "${it.roundToInt()}" },
                                LineSeries("long terme", KColors.Fair, row.map { it?.longLoad?.toFloat() }) { "${it.roundToInt()}" },
                            ),
                            colors = colors,
                        )
                    }
                    ChartCard(
                        title = "Ratio de charge (COROS)",
                        subtitle = DashboardText.ratioVerdict(metrics.lastOrNull { it.loadRatio != null && it.date <= today.toString() }?.loadRatio) +
                            "\nZone teintée : 0,8 à 1,5.",
                        colors = colors,
                        info = DashboardText.INFO_RATIO,
                        table = listOf("Date", "Ratio") to days.indices.reversed().mapNotNull { i ->
                            row[i]?.loadRatio?.let { r -> listOf(labels[i], "%.2f".format(Locale.FRENCH, r)) }
                        },
                    ) {
                        LineChart(
                            xLabels = labels,
                            series = listOf(LineSeries("Ratio", KColors.Load, row.map { it?.loadRatio?.toFloat() }) { "%.2f".format(Locale.FRENCH, it) }),
                            colors = colors,
                            band = Band(days.map { DashboardText.RATIO_LOW.toFloat() }, days.map { DashboardText.RATIO_HIGH.toFloat() }, colors.good),
                            tickFormat = { "%.1f".format(Locale.FRENCH, it) },
                            minSpan = 1f,
                        )
                    }
                    LoadCard(metrics, activities, debriefs, weeks, today, colors, strength)
                    SessionLoadCard(activities, details, weeks, today, colors)
                    IntensityCard(activities, details, predictions, weeks, today, colors)
                }
                }
                DashboardTab.RECUP -> {
                FreshnessCard(container, colors, openStrength)
                val hrv = row.map { it?.hrv?.toFloat() }
                val baseline = metrics.lastOrNull { it.hrvBaseline != null }?.hrvBaseline
                ChartCard(
                    title = "VFC nocturne (ms)",
                    subtitle = DashboardText.hrvVerdict(metrics, today) + "\nZone teintée : ta plage normale.",
                    colors = colors,
                    info = DashboardText.INFO_HRV,
                    table = listOf("Date", "VFC", "Plage") to days.indices.reversed().mapNotNull { i ->
                        row[i]?.hrv?.let { v -> listOf(labels[i], "$v ms", listOfNotNull(row[i]?.hrvLow, row[i]?.hrvHigh).joinToString("-")) }
                    },
                ) {
                    LineChart(
                        xLabels = labels,
                        series = listOf(LineSeries("VFC", KColors.Recovery, hrv) { "${it.roundToInt()} ms" }),
                        colors = colors,
                        band = Band(row.map { it?.hrvLow?.toFloat() }, row.map { it?.hrvHigh?.toFloat() }, KColors.Recovery),
                        reference = baseline?.let { ReferenceLine(it.toFloat(), "baseline $it") },
                    )
                }
                ChartCard(
                    title = "Sommeil (h)",
                    subtitle = DashboardText.sleepVerdict(metrics, today),
                    colors = colors,
                    info = DashboardText.INFO_SLEEP,
                    table = listOf("Date", "Durée", "Score") to days.indices.reversed().mapNotNull { i ->
                        row[i]?.sleepMinutes?.let { m -> listOf(labels[i], DashboardStats.hm(m.toDouble()), row[i]?.sleepScore?.toString() ?: "—") }
                    },
                ) {
                    BarChart(
                        xLabels = labels,
                        bars = row.map { m -> listOf(BarSegment("Sommeil", KColors.Sleep, (m?.sleepMinutes ?: 0) / 60f)) },
                        colors = colors,
                        reference = ReferenceLine(7f, "7 h"),
                        valueFormat = { DashboardStats.hm(it * 60.0) },
                    )
                }
                ChartCard(
                    title = "FC de repos (bpm)",
                    subtitle = DashboardText.restingHrVerdict(metrics, today),
                    colors = colors,
                    info = DashboardText.INFO_RESTING_HR,
                    table = listOf("Date", "FC repos") to days.indices.reversed().mapNotNull { i ->
                        row[i]?.restingHr?.let { listOf(labels[i], "$it bpm") }
                    },
                ) {
                    LineChart(
                        xLabels = labels,
                        series = listOf(LineSeries("FC repos", KColors.Recovery, row.map { it?.restingHr?.toFloat() }) { "${it.roundToInt()} bpm" }),
                        colors = colors,
                        minSpan = 8f,
                    )
                }
                HabitsCard(container, colors)
                }
                DashboardTab.VOLUME -> {
                val weekly = DashboardStats.weeklyVolume(activities, weeks, today)
                // Sports présents sur la période : la couleur reste celle du sport (son rang dans l'énumération).
                val categories = DashboardStats.SportCategory.entries.filter { c -> weekly.any { (it.second[c] ?: 0.0) > 0 } }
                ChartCard(
                    title = "Volume hebdomadaire total (h)",
                    subtitle = DashboardText.volumeVerdict(weekly.map { (start, hours) -> start to hours.values.sum() }),
                    colors = colors,
                    info = DashboardText.INFO_VOLUME,
                    legend = categories.map { c -> LegendItem(c.label, sportColor(c), isLine = false) },
                    table = (listOf("Semaine") + categories.map { it.label }) to weekly.reversed().map { (start, hours) ->
                        listOf(start.format(DAY)) + categories.map { DashboardStats.hm((hours[it] ?: 0.0) * 60) }
                    },
                ) {
                    BarChart(
                        xLabels = weekly.map { it.first.format(DAY) },
                        bars = weekly.map { (_, hours) ->
                            categories.map { c -> BarSegment(c.label, sportColor(c), (hours[c] ?: 0.0).toFloat()) }
                        },
                        colors = colors,
                        valueFormat = { DashboardStats.hm(it * 60.0) },
                        lastNote = "semaine en cours",
                    )
                }
                if (present.isNotEmpty()) {
                    val selected = sport?.takeIf { it in present } ?: present.first()
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        present.forEach { c -> FilterChip(selected = selected == c, onClick = { sport = c }, label = { Text(c.label) }) }
                    }
                    SportVolumeCard(selected, activities, strength, weeks, today, colors)
                    if (selected == DashboardStats.SportCategory.STRENGTH) {
                        Button(onClick = openGym, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Démarrer une séance en salle") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = openStrength, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Saisir ma séance", textAlign = TextAlign.Center) }
                            OutlinedButton(onClick = openRecords, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Mes records") }
                        }
                        StrengthMuscleCard(strength, weeks, today, colors)
                        StrengthProgressCard(strength, weeks, today, colors)
                        StrengthHistoryCard(allStrength, openStrengthDate)
                    }
                    if (selected == DashboardStats.SportCategory.SWIM) {
                        val inWindow = swims.filter { it.date >= windowStart }
                        SwolfCard(inWindow, colors)
                        ContinuousCard(inWindow, swims, today, colors)
                    }
                }
                }
                DashboardTab.FOULEE -> RunningFormTab(forms, today, colors) { openDraft(RunningForm.DRAFT) }
                }
            }
            }
            }
        }
    }
}

/** Onglets de l'écran Suivi (l'objectif est dans Forme, la muscu dans Volume, la technique de course dans Foulée). */
private enum class DashboardTab(val label: String) { FORME("Forme"), CHARGE("Charge"), RECUP("Récup"), VOLUME("Volume"), FOULEE("Foulée") }

/** Chiffre en tête d'un onglet : libellé, valeur, précision ; [good] colore la précision (null : neutre). */
private data class Tile(val label: String, val value: String, val note: String?, val good: Boolean? = null)

/** Chiffre clé de l'onglet en bloc de tête (la première tuile), les autres en tuiles, deux par rangée. */
@Composable
private fun TabTiles(tiles: List<Tile>, colors: com.timot.coroscoach.ui.charts.ChartColors) {
    if (tiles.isEmpty()) return
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    fun tone(good: Boolean?) = when (good) {
        true -> colors.good
        false -> colors.bad
        null -> neutral
    }
    val head = tiles.first()
    SectionCard {
        BlockLabel(head.label)
        Text(head.value, style = HeroNumberStyle, color = MaterialTheme.colorScheme.onSurface)
        head.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tone(head.good)) }
    }
    tiles.drop(1).chunked(2).forEach { row ->
        TileRow {
            row.forEach { t -> StatTile(t.label, t.value, Modifier.weight(1f).fillMaxHeight(), color = tone(t.good), caption = t.note) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

private fun avg(values: List<Int>): Int? = values.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

/** Chiffres de tête de l'onglet (Foulée a déjà les siens). */
private fun tabTiles(
    tab: DashboardTab,
    metrics: List<com.timot.coroscoach.data.db.DailyMetricEntity>,
    predictions: List<com.timot.coroscoach.data.db.RacePredictionEntity>,
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    races: List<com.timot.coroscoach.data.db.RaceEntity>,
    weeks: Int,
    today: java.time.LocalDate,
): List<Tile> {
    val past = metrics.filter { it.date <= today.toString() }
    val week = past.filter { it.date > today.minusDays(7).toString() }
    return when (tab) {
        DashboardTab.FORME -> {
            // Distance de la course visée (A, sinon B), comme la carte « Trajectoire » dessous ; sans course, le 10 km.
            val standard = Trajectory.target(races, today)?.let { com.timot.coroscoach.agent.RaceResults.Standard.of(it.distanceKm) } ?: Trajectory.DEFAULT_STANDARD
            val last = predictions.lastOrNull { Trajectory.seconds(it, standard) != null }
            val before = predictions.lastOrNull { Trajectory.seconds(it, standard) != null && it.date <= today.minusDays(28).toString() }
            val vo2 = predictions.lastOrNull { it.vo2max != null }
            val vo2Before = predictions.lastOrNull { it.vo2max != null && it.date <= today.minusDays(28).toString() }
            listOfNotNull(
                last?.let { p ->
                    val seconds = Trajectory.seconds(p, standard)!!
                    val delta = before?.let { Trajectory.seconds(it, standard) }?.let { seconds - it }
                    Tile("Prédiction ${standard.label}", com.timot.coroscoach.agent.RaceResults.format(seconds), delta?.let { "${com.timot.coroscoach.agent.RaceResults.delta(it, 0)} en 4 sem." }, delta?.let { if (it == 0) null else it < 0 })
                },
                vo2?.let { p ->
                    val delta = vo2Before?.vo2max?.let { p.vo2max!! - it }
                    Tile("VO2max", "${p.vo2max}", delta?.let { (if (it > 0) "+" else if (it < 0) "−" else "±") + "${kotlin.math.abs(it)} en 4 sem." }, delta?.let { if (it == 0) null else it > 0 })
                },
            )
        }
        DashboardTab.CHARGE -> {
            val last = past.lastOrNull { it.loadRatio != null || it.shortLoad != null }
            listOfNotNull(
                last?.loadRatio?.let { r ->
                    // Même mot et même jugement que l'accueil : sous la zone, la charge est « légère » (affûtage, repos),
                    // pas une alerte ; seul le dépassement passe en rouge.
                    val tone = when (com.timot.coroscoach.agent.LoadThresholds.zone(r)) {
                        com.timot.coroscoach.agent.LoadThresholds.Zone.OPTIMAL -> true
                        com.timot.coroscoach.agent.LoadThresholds.Zone.HIGH -> false
                        com.timot.coroscoach.agent.LoadThresholds.Zone.LOW -> null
                    }
                    Tile("Ratio de charge", "%.2f".format(Locale.FRENCH, r), "${com.timot.coroscoach.agent.TodayStatus.ratioWord(r)} · zone conseillée 0,8 à 1,5", tone)
                },
                last?.shortLoad?.let { Tile("Court terme (fatigue)", "$it", last.longLoad?.let { l -> "long terme (condition) $l" }) },
            )
        }
        DashboardTab.RECUP -> listOfNotNull(
            avg(week.mapNotNull { it.hrv })?.let { v ->
                val range = week.lastOrNull { it.hrvLow != null && it.hrvHigh != null }
                Tile("VFC, 7 nuits", "$v ms", range?.let { "plage ${it.hrvLow}–${it.hrvHigh}" }, range?.let { v in it.hrvLow!!..it.hrvHigh!! })
            },
            avg(week.mapNotNull { it.sleepMinutes })?.let { Tile("Sommeil, 7 nuits", DashboardStats.hm(it.toDouble()), "moyenne par nuit", it >= 7 * 60) },
            avg(week.mapNotNull { it.restingHr })?.let { Tile("FC repos, 7 j", "$it bpm", "moyenne") },
        )
        DashboardTab.VOLUME -> {
            val weekly = DashboardStats.weeklyVolume(activities, maxOf(weeks, 5), today)
            val current = weekly.lastOrNull()?.second?.values?.sum()
            val previous = weekly.dropLast(1).takeLast(4).map { it.second.values.sum() }
            listOfNotNull(
                current?.let { Tile("Semaine en cours", DashboardStats.hm(it * 60), previous.takeIf { p -> p.isNotEmpty() }?.let { p -> "moyenne des 4 précédentes : ${DashboardStats.hm(p.average() * 60)}" }) },
            )
        }
        DashboardTab.FOULEE -> emptyList()
    }
}

/** Répartition facile / modéré / dur des courses par semaine (tours gardés, allure au seuil COROS). */
@Composable
private fun IntensityCard(
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    details: List<com.timot.coroscoach.data.db.ActivityDetailEntity>,
    predictions: List<com.timot.coroscoach.data.db.RacePredictionEntity>,
    weeks: Int,
    today: java.time.LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    // Tours relus en JSON pour chaque sortie : calculé une fois par jeu de données, pas à chaque recomposition.
    val weekly = remember(activities, details, predictions, weeks, today) { IntensityMix.weekly(activities, details, predictions, weeks, today) }
    val total = weekly.fold(IntensityMix.Mix()) { acc, (_, mix) -> acc + mix }
    val missing = IntensityMix.missing(activities, details, weekly.first().first.toString(), today.toString())
    val known = IntensityMix.threshold(predictions, today.toString()) != null
    val zones = listOf("Facile", "Modéré", "Dur")
    fun cell(sec: Double, mix: IntensityMix.Mix) = if (mix.totalSec > 0) "${DashboardStats.hm(sec / 60)} (${(sec / mix.totalSec * 100).roundToInt()} %)" else "—"
    ChartCard(
        title = "Intensité des courses",
        subtitle = (if (known) "Sur $weeks semaines : " + IntensityMix.verdict(total) else "Allure au seuil COROS inconnue : resynchronise pour la lire.") +
            if (missing > 0) "\n$missing sortie(s) sans leurs tours : complétées à chaque synchro." else "",
        colors = colors,
        info = DashboardText.INFO_INTENSITY,
        legend = zones.mapIndexed { i, z -> com.timot.coroscoach.ui.charts.LegendItem(z, com.timot.coroscoach.ui.charts.IntensityColors[i], isLine = false) },
        table = (listOf("Semaine") + zones) to weekly.reversed().map { (start, mix) ->
            listOf(start.format(DAY), cell(mix.easySec, mix), cell(mix.moderateSec, mix), cell(mix.hardSec, mix))
        },
    ) {
        com.timot.coroscoach.ui.charts.BarChart(
            xLabels = weekly.map { it.first.format(DAY) },
            bars = weekly.map { (_, mix) ->
                listOf(mix.easySec, mix.moderateSec, mix.hardSec).mapIndexed { i, sec ->
                    com.timot.coroscoach.ui.charts.BarSegment(zones[i], com.timot.coroscoach.ui.charts.IntensityColors[i], (sec / 3600).toFloat())
                }
            },
            colors = colors,
            valueFormat = { DashboardStats.hm(it * 60.0) },
        )
    }
}

/** Charge COROS de chaque séance, cumulée par semaine et par sport (salle et padel compris, sans RPE estimé). */
@Composable
private fun SessionLoadCard(
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    details: List<com.timot.coroscoach.data.db.ActivityDetailEntity>,
    weeks: Int,
    today: java.time.LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val categories = DashboardStats.SportCategory.entries
    val sportOf = activities.associate { it.labelId to DashboardStats.category(it.sport) }
    val current = DashboardStats.weekStart(today)
    val starts = (weeks - 1 downTo 0).map { current.minusWeeks(it.toLong()) }
    val byWeek = starts.map { start ->
        val end = start.plusDays(6).toString()
        start to details.filter { it.corosLoad != null && it.date >= start.toString() && it.date <= end }
            .groupBy { sportOf[it.labelId] ?: DashboardStats.SportCategory.OTHER }
            .mapValues { (_, list) -> list.sumOf { it.corosLoad!! } }
    }
    val totals = byWeek.map { it.second.values.sum() }
    val missing = activities.count { a -> a.date >= starts.first().toString() && details.none { it.labelId == a.labelId } }
    ChartCard(
        title = "Charge par séance (COROS)",
        subtitle = (if (totals.size >= 2 && totals[totals.size - 2] > 0) "Cette semaine : ${totals.last()}, semaine précédente : ${totals[totals.size - 2]}." else "Charge mesurée par la montre pour chaque séance.") +
            if (missing > 0) "\n$missing séance(s) pas encore détaillée(s) : complétées à chaque synchro." else "",
        colors = colors,
        info = DashboardText.INFO_SESSION_LOAD,
        legend = categories.mapIndexed { i, c -> com.timot.coroscoach.ui.charts.LegendItem(c.label, sportColor(c), isLine = false) },
        table = (listOf("Semaine") + categories.map { it.label } + "Total") to byWeek.reversed().map { (start, loads) ->
            listOf(start.format(DAY)) + categories.map { "${loads[it] ?: 0}" } + "${loads.values.sum()}"
        },
    ) {
        com.timot.coroscoach.ui.charts.BarChart(
            xLabels = byWeek.map { it.first.format(DAY) },
            bars = byWeek.map { (_, loads) -> categories.mapIndexed { i, c -> com.timot.coroscoach.ui.charts.BarSegment(c.label, sportColor(c), (loads[c] ?: 0).toFloat()) } },
            colors = colors,
            valueFormat = { "${it.roundToInt()}" },
        )
    }
}

/** SWOLF des longueurs de crawl par séance, dans le bassin le plus fréquent : plus bas = plus efficace. */
@Composable
private fun SwolfCard(sessions: List<com.timot.coroscoach.data.db.SwimSessionEntity>, colors: com.timot.coroscoach.ui.charts.ChartColors) {
    val points = com.timot.coroscoach.agent.SwimStats.swolfSessions(sessions)
    if (points.isEmpty()) return
    val pool = com.timot.coroscoach.agent.SwimStats.mainPool(sessions)
    ChartCard(
        title = "SWOLF de référence" + (pool?.let { " · bassin ${it.roundToInt()} m" } ?: ""),
        subtitle = DashboardText.swolfVerdict(points.map { it.swolfCrawl!! }),
        colors = colors,
        info = DashboardText.INFO_SWOLF,
        table = listOf("Date", "SWOLF", "Longueurs crawl") to points.reversed().map {
            listOf(it.date, "%.0f".format(java.util.Locale.FRENCH, it.swolfCrawl!!), "${it.crawlLengths}")
        },
    ) {
        com.timot.coroscoach.ui.charts.LineChart(
            xLabels = points.map { java.time.LocalDate.parse(it.date).format(DAY) },
            series = listOf(com.timot.coroscoach.ui.charts.LineSeries("SWOLF", sportColor(DashboardStats.SportCategory.SWIM), points.map { it.swolfCrawl!!.toFloat() }) { "%.0f".format(java.util.Locale.FRENCH, it) }),
            colors = colors,
        )
    }
}

/** Plus longue distance nagée sans pause par séance, face à la série de l'étape en cours. */
@Composable
private fun ContinuousCard(
    sessions: List<com.timot.coroscoach.data.db.SwimSessionEntity>,
    history: List<com.timot.coroscoach.data.db.SwimSessionEntity>,
    today: java.time.LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val points = sessions.sortedBy { it.date }
    if (points.isEmpty()) return
    val done = history.map { com.timot.coroscoach.agent.SwimLadder.done(it) }
    val step = com.timot.coroscoach.agent.SwimLadder.step(done, DashboardStats.weekStart(today))
    ChartCard(
        title = "Distance sans pause · étape ${step.n}/${com.timot.coroscoach.agent.SwimLadder.STEPS.size}",
        subtitle = DashboardText.continuousVerdict(points.map { it.longestContinuousM }, com.timot.coroscoach.agent.SwimLadder.mainM(step, points.last().poolLengthM)),
        colors = colors,
        info = DashboardText.INFO_CONTINUOUS,
        table = listOf("Date", "Sans pause") to points.reversed().map { listOf(it.date, "${it.longestContinuousM.roundToInt()} m") },
    ) {
        BarChart(
            xLabels = points.map { java.time.LocalDate.parse(it.date).format(DAY) },
            bars = points.map { listOf(BarSegment("Sans pause", sportColor(DashboardStats.SportCategory.SWIM), it.longestContinuousM.toFloat())) },
            colors = colors,
            valueFormat = { "${it.roundToInt()} m" },
        )
    }
}

/** Efficacité des footings stables (vitesse corrigée du dénivelé / FC) : tendance de la forme aérobie. */
@Composable
private fun EfficiencyCard(
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    details: List<com.timot.coroscoach.data.db.ActivityDetailEntity>,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val titles = activities.associate { it.labelId to it.title }
    val points = details.filter { it.efficiency != null }.sortedBy { it.date }
    if (points.size < 2) return
    val recent = points.takeLast(3).map { it.efficiency!! }.average()
    val before = points.dropLast(3).takeLast(6).map { it.efficiency!! }.takeIf { it.isNotEmpty() }?.average()
    val verdict = before?.let {
        val change = (recent / it - 1) * 100
        when {
            change >= 2 -> "En progrès : +${"%.0f".format(java.util.Locale.FRENCH, change)} % sur tes derniers footings."
            change <= -2 -> "En baisse : ${"%.0f".format(java.util.Locale.FRENCH, change)} % sur tes derniers footings (fatigue, chaleur ?)."
            else -> "Stable sur tes derniers footings."
        }
    } ?: "Encore peu de footings mesurés."
    ChartCard(
        title = "Efficacité des footings",
        subtitle = verdict,
        colors = colors,
        info = DashboardText.INFO_EFFICIENCY,
        table = listOf("Date", "Séance", "Efficacité") to points.reversed().map {
            listOf(it.date, titles[it.labelId] ?: "", "%.2f".format(java.util.Locale.FRENCH, it.efficiency!!))
        },
    ) {
        com.timot.coroscoach.ui.charts.LineChart(
            xLabels = points.map { java.time.LocalDate.parse(it.date).format(DAY) },
            series = listOf(com.timot.coroscoach.ui.charts.LineSeries("Efficacité", KColors.Endurance, points.map { it.efficiency!!.toFloat() }) { "%.2f".format(java.util.Locale.FRENCH, it) }),
            colors = colors,
        )
    }
}



/** VO2max, allure seuil ou condition sur un an, une valeur par semaine ([FitnessHistory]), quelle que soit la période choisie. */
@Composable
private fun FitnessYearCard(
    predictions: List<com.timot.coroscoach.data.db.RacePredictionEntity>,
    metrics: List<com.timot.coroscoach.data.db.DailyMetricEntity>,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val series = remember(predictions, metrics, today) {
        FitnessHistory.Measure.entries.associateWith { FitnessHistory.weekly(FitnessHistory.values(it, predictions, metrics), today) }
            .filterValues { weeks -> weeks.count { it.value != null } >= FitnessHistory.MIN_WEEKS }
    }
    if (series.isEmpty()) return
    var chosen by rememberSaveable { mutableStateOf(FitnessHistory.Measure.VO2MAX) }
    val measure = chosen.takeIf { it in series } ?: series.keys.first()
    val weeks = series.getValue(measure)
    ChartCard(
        title = "Forme sur un an",
        subtitle = FitnessHistory.verdict(measure, weeks),
        colors = colors,
        info = DashboardText.INFO_YEAR,
        table = listOf("Semaine du", measure.label) to weeks.reversed().mapNotNull { w -> w.value?.let { listOf(w.start.format(YEAR_DAY), measure.format(it)) } },
    ) {
        if (series.size > 1) ChoiceChips(series.keys.map { it to it.label }, measure, { chosen = it })
        LineChart(
            xLabels = weeks.map { it.start.format(YEAR_DAY) },
            series = listOf(LineSeries(measure.label, if (measure == FitnessHistory.Measure.LOAD) KColors.Fair else KColors.Endurance, weeks.map { it.value }) { measure.format(it) }),
            colors = colors,
            tickFormat = if (measure == FitnessHistory.Measure.THRESHOLD) ({ v -> measure.format(v) }) else null,
            minSpan = if (measure == FitnessHistory.Measure.VO2MAX) 4f else 20f,
            lastNote = "dernière semaine",
        )
    }
}

/** Volume hebdomadaire d'un sport, en km, en heures ou en tonnage (choix propre à la carte). */
@Composable
private fun SportVolumeCard(
    category: DashboardStats.SportCategory,
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
    weeks: Int,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val swim = category == DashboardStats.SportCategory.SWIM
    val measures = when (category) {
        DashboardStats.SportCategory.STRENGTH -> listOf(DashboardStats.Measure.TONNAGE, DashboardStats.Measure.HOURS)
        DashboardStats.SportCategory.SWIM -> listOf(DashboardStats.Measure.HOURS, DashboardStats.Measure.KM)
        else -> listOf(DashboardStats.Measure.KM, DashboardStats.Measure.HOURS)
    }
    var measure by rememberSaveable(category) { mutableStateOf(measures.first()) }
    val color = sportColor(category)
    val tonnage = measure == DashboardStats.Measure.TONNAGE
    val strengthWeeks = if (tonnage) StrengthParser.weekly(strength, weeks, today) else emptyList()
    val weekly = if (tonnage) strengthWeeks.map { it.start to it.tonnageKg } else DashboardStats.weeklyFor(activities, category, measure, weeks, today)
    val (current, average) = DashboardStats.currentVsAverage(weekly)
    fun fmt(v: Double): String = when (measure) {
        DashboardStats.Measure.HOURS -> DashboardStats.hm(v * 60)
        DashboardStats.Measure.KM -> DashboardStats.distanceLabel(v, swim)
        DashboardStats.Measure.TONNAGE -> StrengthParser.tonnageLabel(v)
    }
    val unit = when (measure) {
        DashboardStats.Measure.HOURS -> "h"
        DashboardStats.Measure.KM -> "km"
        DashboardStats.Measure.TONNAGE -> "kg soulevés"
    }
    val strengthNote = if (category != DashboardStats.SportCategory.STRENGTH) "" else {
        val windowStart = strengthWeeks.firstOrNull()?.start?.toString() ?: DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
        val detailed = strength.map { it.labelId }.toSet()
        val missing = activities.count { it.date >= windowStart && StrengthParser.isStrength(it) && it.labelId !in detailed }
        val week = strengthWeeks.lastOrNull()
        listOfNotNull(
            week?.takeIf { it.sets > 0 }?.let { "${it.sets} séries cette semaine, dont ${it.bodyweightSets} au poids du corps (hors tonnage)." },
            "$missing séance(s) sans détail COROS : resynchronise pour les compléter.".takeIf { tonnage && missing > 0 },
        ).joinToString("\n", prefix = "\n")
    }

    ChartCard(
        title = "${category.label} ($unit)",
        info = DashboardText.INFO_SPORT,
        subtitle = "Cette semaine : ${fmt(current)}" + (average?.let { "\nMoyenne des 4 précédentes : ${fmt(it)}" } ?: "") +
            strengthNote,
        colors = colors,
        table = if (tonnage) {
            listOf("Semaine", "Tonnage", "Séries (poids du corps)") to strengthWeeks.reversed().map {
                listOf(it.start.format(DAY), fmt(it.tonnageKg), "${it.sets} (${it.bodyweightSets})")
            }
        } else {
            listOf("Semaine", category.label) to weekly.reversed().map { (start, v) -> listOf(start.format(DAY), fmt(v)) }
        },
    ) {
        if (measures.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                measures.forEach { m ->
                    FilterChip(
                        selected = measure == m,
                        onClick = { measure = m },
                        label = {
                            Text(
                                when {
                                    m == DashboardStats.Measure.HOURS -> "Heures"
                                    m == DashboardStats.Measure.TONNAGE -> "Tonnage"
                                    swim -> "Distance"
                                    else -> "Kilomètres"
                                },
                            )
                        },
                    )
                }
            }
        }
        BarChart(
            xLabels = weekly.map { it.first.format(DAY) },
            bars = weekly.map { (_, v) -> listOf(BarSegment(category.label, color, v.toFloat())) },
            colors = colors,
            valueFormat = { fmt(it.toDouble()) },
        )
    }
}


/** Tonnage et séries par muscle principal sur la période (exercices nommés des séances programmées). */
@Composable
private fun StrengthMuscleCard(
    strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
    weeks: Int,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val since = DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
    val split = StrengthParser.byMuscle(strength.filter { it.date >= since })
    var bySets by rememberSaveable { mutableStateOf(false) }
    val color = KColors.Force
    val rows = split.muscles.let { list -> if (bySets) list.sortedByDescending { it.sets } else list }
    fun weekly(sets: Int) = sets / weeks.toDouble()
    fun perWeek(sets: Int) = "%.1f".format(Locale.FRENCH, weekly(sets)).removeSuffix(",0").removeSuffix(".0")
    fun mark(sets: Int) = when (StrengthStats.level(weekly(sets))) {
        StrengthStats.Level.LOW -> "↓"
        StrengthStats.Level.OK -> "✓"
        StrengthStats.Level.HIGH -> "↑"
    }
    val alerts = StrengthStats.imbalances(split.muscles)

    ChartCard(
        title = "Muscu par muscle ($weeks sem.)",
        info = DashboardText.INFO_MUSCLE,
        subtitle = (alerts.map { "À surveiller : $it" } + listOfNotNull(
            "Cible : 10 à 20 séries par muscle et par semaine.".takeIf { bySets },
            "${split.freeSessions} séance(s) libre(s) à détailler : dis au coach ce que tu as fait.".takeIf { split.freeSessions > 0 },
            "${StrengthParser.tonnageLabel(split.unattributedKg)} encore non attribués.".takeIf { split.unattributedKg >= 1 },
            "Non classés : ${split.unclassified.joinToString()}.".takeIf { split.unclassified.isNotEmpty() },
        )).joinToString("\n"),
        colors = colors,
        table = listOf("Muscle", "Tonnage", "Séries", "Séries/sem.", "Cible 10-20") to split.muscles.map {
            listOf(it.group.label, StrengthParser.tonnageLabel(it.tonnageKg), it.sets.toString(), perWeek(it.sets), StrengthStats.level(weekly(it.sets)).label)
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !bySets, onClick = { bySets = false }, label = { Text("Tonnage") })
            FilterChip(selected = bySets, onClick = { bySets = true }, label = { Text("Séries / sem.") })
        }
        if (split.muscles.isEmpty()) {
            Text(
                "Aucun exercice nommé sur la période : sans programme, COROS ne nomme pas les exercices. Déclare-les au coach.",
                color = colors.textSecondary,
                fontSize = 13.sp,
            )
        } else {
            HorizontalBars(
                items = rows.map {
                    HBar(
                        label = it.group.label,
                        value = if (bySets) weekly(it.sets).toFloat() else it.tonnageKg.toFloat(),
                        valueText = when {
                            bySets -> "${perWeek(it.sets)}/sem ${mark(it.sets)}"
                            it.tonnageKg <= 0.0 -> "${it.sets} séries PDC"
                            else -> StrengthParser.tonnageLabel(it.tonnageKg)
                        },
                    )
                },
                color = color,
                colors = colors,
            )
        }
    }
}


/** Progression : 1RM estimé (Epley) de chaque exercice nommé, dernière séance et évolution sur la période. */
@Composable
private fun StrengthProgressCard(
    strength: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
    weeks: Int,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val since = DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
    val progress = StrengthStats.progression(strength.filter { it.date >= since })
    if (progress.isEmpty()) return
    val color = KColors.Force
    fun kg(v: Double) = "%.1f".format(Locale.FRENCH, v).removeSuffix(",0").removeSuffix(".0")
    fun delta(p: StrengthStats.Progress) = when {
        p.points.size < 2 -> "1 séance"
        p.delta > 0.4 -> "+${kg(p.delta)} kg"
        p.delta < -0.4 -> "−${kg(-p.delta)} kg"
        else -> "stable"
    }
    ChartCard(
        title = "Progression muscu ($weeks sem.)",
        info = DashboardText.INFO_STRENGTH_PROGRESS,
        subtitle = "1RM estimé de la meilleure série, et son évolution sur la période.",
        colors = colors,
        table = listOf("Exercice", "1RM estimé", "Évolution", "Meilleure série") to progress.map {
            listOf(it.name, "${kg(it.latest)} kg", delta(it), it.bestSet)
        },
    ) {
        HorizontalBars(
            items = progress.take(8).map { HBar(label = it.name, value = it.latest.toFloat(), valueText = "${kg(it.latest)} kg · ${delta(it)}") },
            color = color,
            colors = colors,
        )
    }
}

private val STRENGTH_SESSION_DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)

/** Séances de muscu enregistrées : un tap ouvre la séance à sa date pour la modifier. */
@Composable
private fun StrengthHistoryCard(
    sessions: List<com.timot.coroscoach.data.db.StrengthSessionEntity>,
    onOpen: (String) -> Unit,
) {
    if (sessions.isEmpty()) return
    var showAll by rememberSaveable { mutableStateOf(false) }
    val shown = if (showAll) sessions else sessions.take(6)
    SectionCard(spacing = com.timot.coroscoach.ui.theme.Space.xs) {
        Text("Séances passées", style = MaterialTheme.typography.titleMedium)
        Text("Touche une séance pour la modifier.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        shown.forEachIndexed { index, s ->
            if (index > 0) RowDivider()
            val dateText = runCatching { LocalDate.parse(s.date).format(STRENGTH_SESSION_DATE) }.getOrDefault(s.date)
            val names = StrengthParser.exercises(s).map { it.name }
            val preview = if (names.isEmpty()) "Séance libre (à nommer)" else names.take(3).joinToString(", ") + if (names.size > 3) " +${names.size - 3}" else ""
            val value = "${s.sets} s." + if (s.tonnageKg > 0) " · ${StrengthParser.tonnageLabel(s.tonnageKg)}" else ""
            ListRow(
                title = dateText,
                caption = preview,
                value = value,
                onClick = { onOpen(s.date) },
            )
        }
        if (sessions.size > 6) {
            androidx.compose.material3.TextButton(
                onClick = { showAll = !showAll },
                modifier = Modifier.heightIn(min = com.timot.coroscoach.ui.theme.Space.touch),
            ) {
                Text(if (showAll) "Voir moins" else "Voir toutes (${sessions.size})")
            }
        }
    }
}

/** Point à travailler pour la course visée : trois qualités face à leur repère, sur les 8 dernières semaines. */
@Composable
private fun LimiterCard(
    activities: List<com.timot.coroscoach.data.db.ActivityLogEntity>,
    details: List<com.timot.coroscoach.data.db.ActivityDetailEntity>,
    predictions: List<com.timot.coroscoach.data.db.RacePredictionEntity>,
    races: List<com.timot.coroscoach.data.db.RaceEntity>,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val a = remember(activities, details, predictions, races, today) { Limiter.assess(races, activities, details, predictions, today) } ?: return
    ChartCard(
        title = "Point à travailler",
        subtitle = Limiter.headline(a),
        colors = colors,
        info = DashboardText.INFO_LIMITER,
        table = listOf("Qualité", "Mesure", "Verdict") to a.factors.map { listOf(it.axis.label, it.text, it.level.label) },
    ) {
        a.factors.forEach { f ->
            Column {
                Text("${f.axis.label} : ${f.level.label}", color = colors.textPrimary, fontSize = 14.sp)
                Text(f.text, color = colors.textSecondary, fontSize = 13.sp)
            }
        }
    }
}

/** Trajectoire vers la course objectif : prédiction COROS du jour pour sa distance, et l'objectif en repère. */
@Composable
private fun TrajectoryCard(
    predictions: List<com.timot.coroscoach.data.db.RacePredictionEntity>,
    races: List<com.timot.coroscoach.data.db.RaceEntity>,
    days: List<LocalDate>,
    labels: List<String>,
    today: LocalDate,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
    check: PredictionCheck.Report?,
    onApplyGoal: (com.timot.coroscoach.data.db.RaceEntity, GoalSuggestion.Suggestion) -> Unit,
    onAskGoal: (com.timot.coroscoach.data.db.RaceEntity, GoalSuggestion.Suggestion?) -> Unit,
    onSetGoal: (com.timot.coroscoach.data.db.RaceEntity, String) -> Unit = { _, _ -> },
    onReplaceGoal: (com.timot.coroscoach.data.db.RaceEntity, String) -> Unit = { _, _ -> },
) {
    val result = Trajectory.compute(predictions, races, today)
    @Composable
    fun goalBlock(race: com.timot.coroscoach.data.db.RaceEntity) {
        if (GoalSuggestion.needsGoal(race, today)) {
            GoalSuggestionBlock(race, GoalSuggestion.suggest(race, predictions, today, check), { onApplyGoal(race, it) }, { onAskGoal(race, it) }, { onSetGoal(race, it) })
        } else if (race.goal.isNotBlank()) {
            GoalEditRow(race) { onReplaceGoal(race, it) }
        }
    }
    if (result == null) {
        val race = Trajectory.target(races, today)
        // Sans course A ou B à venir : la prédiction 10 km reste suivie (la forme évolue même sans objectif).
        val trend = if (race == null) Trajectory.trend(predictions, Trajectory.DEFAULT_STANDARD) else null
        if (trend != null) {
            PredictionChart(
                title = "Prédiction COROS : ${trend.standard.label}",
                subtitle = Trajectory.lines(trend) +
                    "\nAucune course A ou B à venir : suivi sur ${trend.standard.label}. Ajoute-en une dans l'onglet Courses pour viser un objectif.",
                points = trend.points, goal = null, days = days, labels = labels, colors = colors,
            )
            return
        }
        Text(
            if (race != null) {
                "Trajectoire vers ${RaceLabels.shortName(race.name)} : elle se construit chaque matin à partir des prédictions COROS."
            } else {
                "Ajoute une course A ou B (5 km, 10 km, semi ou marathon, dans les 6 mois) dans l'onglet Courses pour suivre ta trajectoire."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        race?.let { goalBlock(it) }
        return
    }
    PredictionChart(
        title = "Trajectoire : ${RaceLabels.shortName(result.race.name)} (${result.standard.label})",
        subtitle = Trajectory.lines(result),
        points = result.points, goal = result.goal, days = days, labels = labels, colors = colors,
    )
    goalBlock(result.race)
}

/** Courbe des prédictions COROS gardées chaque matin, avec l'objectif en repère s'il y en a un. */
@Composable
private fun PredictionChart(
    title: String,
    subtitle: String,
    points: List<Trajectory.Point>,
    goal: Int?,
    days: List<LocalDate>,
    labels: List<String>,
    colors: com.timot.coroscoach.ui.charts.ChartColors,
) {
    val byDate = points.associate { it.date to it.seconds }
    val values = days.map { d -> byDate[d]?.let { it / 60f } }
    ChartCard(
        title = title,
        subtitle = subtitle + (points.firstOrNull()?.takeIf { points.size < 14 }?.let {
            "\nHistorique depuis le ${it.date.format(DAY)} : COROS ne donne que la prédiction du jour, KINÉTIQ en garde une chaque matin. La courbe se remplit au fil des jours."
        } ?: ""),
        colors = colors,
        info = DashboardText.INFO_TRAJECTORY,
        table = listOf("Date", "Prédiction") to points.reversed().map { listOf(it.date.format(DAY), RaceResults.format(it.seconds)) },
    ) {
        LineChart(
            xLabels = labels,
            series = listOf(LineSeries("Prédiction", KColors.Endurance, values) { RaceResults.format((it * 60).roundToInt()) }),
            colors = colors,
            reference = goal?.let { ReferenceLine(it / 60f, "objectif ${RaceResults.format(it)}") },
            tickFormat = { RaceResults.format((it * 60).roundToInt()) },
            minSpan = 1f,
        )
    }
}
