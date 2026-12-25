package com.timot.coroscoach.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.ContextSnapshot
import com.timot.coroscoach.agent.DashboardStats
import com.timot.coroscoach.agent.FrameFlow
import com.timot.coroscoach.agent.FrameText
import com.timot.coroscoach.agent.Fueling
import com.timot.coroscoach.agent.HeatPace
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.PlanCompliance
import com.timot.coroscoach.agent.PlanRow
import com.timot.coroscoach.agent.PlanRules
import com.timot.coroscoach.agent.PlanView
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceLabels
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.ScreenContext
import com.timot.coroscoach.agent.SessionWhy
import com.timot.coroscoach.agent.SwapPlanner
import com.timot.coroscoach.agent.StrengthTarget
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.db.FrameStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.charts.chartColors
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.WeatherPlace
import com.timot.coroscoach.work.SwapFlow
import com.timot.coroscoach.ui.theme.KColors
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.foundation.shape.CircleShape
import com.timot.coroscoach.ui.charts.sportColor
import com.timot.coroscoach.ui.theme.Space

private sealed interface PlanState {
    data object Loading : PlanState
    data class Loaded(val rows: List<PlanRow>, val raw: String) : PlanState
    data class Failed(val message: String) : PlanState
}

/** Séance de la semaine déjà passée, rapprochée des activités (faite, plus courte, décalée, non faite). */
private typealias PastStatus = Map<Pair<String?, String>, PlanCompliance.Status>

/** Ravitaillement d'une séance de 75 min et plus, calculé pour sa carte. */
private data class FuelingInfo(val target: FuelingTarget, val brief: Fueling.Brief, val conditions: FuelingTargets.Conditions?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanScreen(
    container: AppContainer,
    openChat: (Long) -> Unit,
    openRaces: () -> Unit = {},
    onAskCoach: (String, String) -> Unit = { _, _ -> },
    /** Séance à modifier : discussion avec les données du Plan (focus) et un message prérempli (draft). */
    onAskSession: (focus: String, draft: String) -> Unit = { _, _ -> },
    openWeek: () -> Unit = {},
    openCreatePlan: () -> Unit = {},
    /** Écran « Mes records » (perfs de muscu), ouvert depuis une séance de muscu. */
    openRecords: () -> Unit = {},
    /** Séance en salle, ouverte depuis la muscu du jour. */
    openGym: () -> Unit = {},
    /** Réglages (reconnexion COROS quand la session a expiré). */
    openSettings: () -> Unit = {},
) {
    var refreshKey by rememberSaveable { mutableIntStateOf(0) }
    // Rafraîchissement en cours : le calendrier déjà affiché reste visible pendant la relecture.
    var refreshing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var scrolledToToday by rememberSaveable { mutableStateOf(false) }
    // Rafraîchir relit COROS ; un simple retour sur l'onglet reprend le calendrier gardé 3 h.
    var fueling by remember { mutableStateOf<FuelingTarget?>(null) }
    fueling?.let { FuelingDialog(container, it) { fueling = null } }
    val state by produceState<PlanState>(PlanState.Loading, refreshKey) {
        if (value !is PlanState.Loaded) value = PlanState.Loading
        refreshing = true
        value = runCatchingCancellable {
            val text = container.snapshot.planSchedule()
            val rows = extractRows(text).ifEmpty { ScheduleParser.parse(text) }
            PlanState.Loaded(rows, text)
        }.getOrElse { PlanState.Failed(it.message ?: it.toString()) }
        refreshing = false
    }
    val refresh: () -> Unit = {
        container.snapshot.dropPlan()
        refreshKey++
    }
    // Tranches de 4 semaines en plus, lues seulement quand l'athlète touche « 4 semaines de plus ».
    var parts by rememberSaveable { mutableIntStateOf(1) }
    val later by produceState(LaterRows(), parts, refreshKey) {
        if (parts <= 1) {
            value = LaterRows()
            return@produceState
        }
        value = value.copy(loading = true, error = null)
        val loaded = mutableListOf<PlanRow>()
        for (part in 1 until parts) {
            val text = runCatchingCancellable { container.snapshot.planSchedule(part = part) }.getOrElse {
                value = LaterRows(loaded.toList(), parts = part, error = it.message ?: it.toString())
                return@produceState
            }
            loaded += extractRows(text).ifEmpty { ScheduleParser.parse(text) }
        }
        value = LaterRows(loaded, parts = parts)
    }
    // Jours déjà passés de la semaine : séances prévues lues dans COROS (1 appel, gardé 3 h comme le calendrier à venir),
    // rapprochées des activités faites.
    val monday = DashboardStats.weekStart(LocalDate.now())
    val pastDays = ChronoUnit.DAYS.between(monday, LocalDate.now()).toInt()
    val pastPlanned by produceState<List<PlanRow>>(emptyList(), refreshKey) {
        if (pastDays <= 0) return@produceState
        value = runCatchingCancellable {
            ScheduleParser.parse(container.snapshot.pastSchedule(pastDays).orEmpty())
                .filter { r -> r.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { !it.isBefore(monday) && it.isBefore(LocalDate.now()) } == true }
        }.getOrDefault(emptyList())
    }
    // Activités lues en direct : une séance récupérée (« Récupérer ma séance », tâche du soir) passe aussitôt à « Faite ».
    val activities by remember(monday) { container.db.metrics().observeActivitiesSince(monday.minusDays(1).toString()) }
        .collectAsStateWithLifecycle(emptyList())
    // Durée des natations prévues, d'après celles déjà faites : celle de COROS est bien trop courte.
    val swimPace by remember(monday) {
        container.db.metrics().observeActivitiesSince(monday.minusDays(PlanView.SWIM_DAYS).toString()).map(PlanView::swimPace)
    }.collectAsStateWithLifecycle(null)
    val todayIso = LocalDate.now().toString()
    val todayPlanned = (state as? PlanState.Loaded)?.rows.orEmpty().filter { it.isoDate == todayIso }
    val compliance = remember(pastPlanned, todayPlanned, activities) {
        PlanCompliance.compute(pastPlanned + todayPlanned, activities, LocalDate.now())?.items.orEmpty()
            .filter { !it.date.isBefore(monday) && it.status != PlanCompliance.Status.TODAY }
    }
    val past = compliance.filter { it.date.isBefore(LocalDate.now()) }
    val pastStatus: PastStatus = compliance.associate { (it.planned.isoDate to it.planned.title) to it.status }
    val races by remember { container.db.races().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val raceOn = races.filter { !it.dismissed }.associateBy { it.date }
    // Charpente active (calculée par l'app) et brouillon préparé après une course.
    val frame by remember { container.db.frames().observeActive() }.collectAsStateWithLifecycle(null)
    val frameWeeks by remember(frame?.id) { frame?.let { container.db.frames().observeWeeks(it.id) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val draft by remember { container.db.frames().observeDraft() }.collectAsStateWithLifecycle(null)
    val draftWeeks by remember(draft?.id) { draft?.let { container.db.frames().observeWeeks(it.id) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    // Muscu des 4 dernières semaines : séances faites face à la cible de chaque semaine ; rien d'affiché sans muscu.
    val strengthFrom = monday.minusWeeks(4).toString()
    val strength by remember(strengthFrom) { container.db.strength().observeSince(strengthFrom) }.collectAsStateWithLifecycle(emptyList())
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    // « Pourquoi cette séance » : raisons des séances écrites et allure au seuil de référence, lues une fois.
    val reasons by produceState(SessionWhy.Reasons(), refreshKey) {
        value = runCatchingCancellable { SessionWhy.reasons(container.db.actions().executedWrites()) }.getOrDefault(SessionWhy.Reasons())
    }
    // Échange de deux jours : séances dont l'app connaît le contenu (écrites par le coach ou Argon).
    val written by produceState(emptyList<com.timot.coroscoach.data.db.PendingActionEntity>(), refreshKey) {
        value = runCatchingCancellable { container.db.actions().executedWrites() }.getOrDefault(emptyList())
    }
    var swapMessage by remember { mutableStateOf<String?>(null) }
    swapMessage?.let { text ->
        AlertDialog(
            onDismissRequest = { swapMessage = null },
            confirmButton = { TextButton(onClick = { swapMessage = null }) { Text("OK") } },
            title = { Text("Échange refusé") },
            text = { Text(text) },
        )
    }
    val threshold by produceState<Int?>(null, refreshKey) {
        value = runCatchingCancellable { FrameFlow.paces(container.db, LocalDate.now())?.thresholdSec }.getOrNull()
    }
    val rows = (state as? PlanState.Loaded)?.rows?.let { it + later.rows }
    // Une seule prévision (16 jours, gardée 1 h) pour toutes les séances à ravitailler, et seulement s'il y en a dans la fenêtre.
    val weather by produceState<Pair<Forecast, Settings>?>(null, rows) {
        val today = LocalDate.now()
        val needed = rows.orEmpty().any { r ->
            val soon = r.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { ChronoUnit.DAYS.between(today, it) in 0..15 } == true
            soon && (FuelingTargets.of(r) != null || PlanView.isKey(r))
        }
        if (!needed) return@produceState
        value = runCatchingCancellable {
            val s = container.settings.current()
            container.weatherService.forecast(WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 16) to s
        }.getOrNull()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Plan")
                        SyncAgeText(container.snapshot.planReadAt().takeIf { state is PlanState.Loaded })
                    }
                },
                actions = {
                    AskCoachPill { onAskCoach("Plan", ScreenContext.plan(rows.orEmpty(), swimPace, reasons::of)) }
                    IconButton(onClick = refresh) { Icon(Icons.Filled.Refresh, contentDescription = "Rafraîchir") }
                },
            )
        },
    ) { padding ->
        RefreshBox(refreshing && state is PlanState.Loaded, refresh, Modifier.fillMaxSize().padding(padding)) {
        when (val s = state) {
            PlanState.Loading -> Column(Modifier.fillMaxSize().padding(24.dp)) {
                CircularProgressIndicator()
            }
            is PlanState.Failed -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
                ErrorRetry(s.message, onRetry = refresh, onSettings = openSettings)
            }
            is PlanState.Loaded -> {
                val today = LocalDate.now()
                val pastRows = past.map { it.planned }
                val weeks = remember(s.rows, later.rows, pastRows, swimPace) { PlanView.weeks(pastRows + s.rows + later.rows, swimPace) }
                val maxLoad = weeks.maxOfOrNull { it.load } ?: 0
                val known = remember(s.rows, later.rows, written) { SwapPlanner.known(s.rows + later.rows, written) }
                val undated = s.rows.filter { it.isoDate == null }
                // Semaine en cours : séances prévues (passées lues dans COROS + à venir) et faites d'après la conformité.
                val thisWeek = weeks.firstOrNull { it.start == monday }?.takeIf { it.sessions > 0 }
                val weekDone = thisWeek?.let { w -> compliance.count { it.status != PlanCompliance.Status.MISSED }.coerceAtMost(w.sessions) } ?: 0
                val weekMissed = compliance.count { it.status == PlanCompliance.Status.MISSED }

                @Composable
                fun session(row: PlanRow) {
                    val info = remember(row, weather) {
                        FuelingTargets.of(row)?.let { target ->
                            val conditions = weather?.let { (forecast, st) ->
                                target.date?.let { FuelingTargets.conditions(forecast, it, target.minutes, st.keySlotWeekdayHour, st.keySlotWeekendHour) }
                            }
                            FuelingInfo(target, FuelingTargets.brief(target, conditions), conditions)
                        }
                    }
                    val heat = remember(row, weather) {
                        val day = row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        if (day == null || !PlanView.isKey(row)) null else weather?.let { (forecast, st) ->
                            FuelingTargets.conditions(forecast, day, (KeyWeather.estimatedSeconds(row) ?: 3600) / 60, st.keySlotWeekdayHour, st.keySlotWeekendHour)
                        }?.let { HeatPace.of(it.temperature.toDouble(), it.humidity) }?.takeIf { it.shown }?.let { HeatPace.advice(it, HeatPace.paces(row.title)) }
                    }
                    val why = remember(row, frameWeeks, reasons, threshold) { SessionWhy.text(row, frameWeeks, threshold, reasons.of(row)) }
                    val mine = known[row]
                    val rowDate = row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    // Échangeable avec une autre séance connue de la même semaine, à venir.
                    val targets = if (mine == null || rowDate == null || rowDate.isBefore(today)) emptyList() else known.values.filter { other ->
                        val d = other.row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        other.row != row && d != null && !d.isBefore(today) && d != rowDate && PlanRules.monday(d) == PlanRules.monday(rowDate)
                    }
                    SessionCard(
                        row = row,
                        swimPace = swimPace,
                        why = why,
                        swapTargets = targets,
                        onSwap = { target ->
                            scope.launch {
                                when (val r = SwapFlow.propose(container, container.corosTools, mine!!, target)) {
                                    is SwapFlow.Result.Proposed -> openChat(r.conversationId)
                                    is SwapFlow.Result.Refused -> swapMessage = r.reasons.joinToString("\n")
                                }
                            }
                        },
                        color = sportColor(PlanView.category(row)),
                        fueling = info,
                        // Course du jour : la séance qui la nomme, ou une séance de course à pied ce jour-là.
                        race = row.isoDate?.let { raceOn[it] }?.takeIf { RaceDetector.isRace(row.title) || PlanView.category(row) == DashboardStats.SportCategory.RUN },
                        status = pastStatus[row.isoDate to row.title],
                        heat = heat,
                        openRaces = openRaces,
                        onRecords = openRecords.takeIf { PlanView.category(row) == DashboardStats.SportCategory.STRENGTH },
                        onGym = openGym.takeIf { rowDate == today && PlanRules.strengthRow(row) && strength.none { it.date == todayIso } },
                        // Séance d'aujourd'hui ou à venir : la demande part au coach avec le Plan sous les yeux, rien n'est envoyé seul.
                        onAskModify = if (rowDate == null || rowDate.isBefore(today)) null else {
                            {
                                onAskSession(
                                    ScreenContext.plan(rows.orEmpty(), swimPace, reasons::of) + "\nSéance que l'athlète veut modifier : ${row.isoDate} · ${row.title}.",
                                    "Je voudrais modifier la séance « ${row.title} » (${PlanView.dayLabel(rowDate, today).lowercase()}) : ",
                                )
                            }
                        },
                    ) { target -> fueling = target }
                }

                // Ouverture sur aujourd'hui (ou le prochain jour prévu), pas sur le lundi : une seule fois par visite.
                val todayIndex = remember(weeks, thisWeek != null, draft != null, frame != null, s.rows.isEmpty()) {
                    var i = listOf(thisWeek != null, draft != null, frame != null, s.rows.isEmpty()).count { it }
                    var found: Int? = null
                    weeks.forEach { week ->
                        i++
                        week.days.forEach { day ->
                            if (found == null && !day.date.isBefore(today)) found = i
                            i += 1 + day.rows.size
                        }
                    }
                    found
                }
                LaunchedEffect(todayIndex) {
                    // Charpente à adopter en tête : la liste reste en haut, sinon elle passerait inaperçue.
                    if (!scrolledToToday && todayIndex != null && draft == null) {
                        listState.scrollToItem(todayIndex)
                        scrolledToToday = true
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    thisWeek?.let { w ->
                        item(key = "weekProgress") {
                            WeekProgress(
                                done = weekDone,
                                total = w.sessions,
                                caption = listOfNotNull(
                                    w.seconds.takeIf { it > 0 }?.let { "${PlanView.duration(it)} prévues" },
                                    w.load.takeIf { it > 0 }?.let { "charge prévue $it" },
                                    weekMissed.takeIf { it > 0 }?.let { if (it > 1) "$it non faites" else "1 non faite" },
                                ).joinToString(" · ").takeIf { it.isNotBlank() },
                            )
                        }
                    }
                    draft?.let { d ->
                        item(key = "draft") {
                            FrameCard(
                                d, draftWeeks, today,
                                heading = "Charpente proposée après ta course",
                                onAdopt = { scope.launch { FrameFlow.adopt(container.db, d.id) } },
                                onIgnore = { scope.launch { container.db.frames().setStatus(d.id, FrameStatus.ARCHIVED) } },
                            )
                        }
                    }
                    frame?.let { f -> item(key = "frame") { FrameCard(f, frameWeeks, today, heading = "Charpente", onWeek = openWeek) } }
                    if (s.rows.isEmpty()) {
                        item(key = "empty") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Aucune séance prévue dans COROS sur les 4 prochaines semaines.", style = MaterialTheme.typography.bodyMedium)
                                Button(onClick = openCreatePlan) { Text("Créer un plan") }
                            }
                        }
                    }
                    weeks.forEachIndexed { i, week ->
                        val target = frameWeeks.firstOrNull { it.weekStart == week.start.toString() }
                        val muscu = strengthLine(week, target, strength, settings, today)
                        item(key = "w${week.start}") { WeekHeader(week, weeks.getOrNull(i - 1), maxLoad, today, target, muscu) }
                        week.days.forEach { day ->
                            item(key = "d${day.date}") {
                                Text(
                                    PlanView.dayLabel(day.date, today),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (day.date == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            itemsIndexed(day.rows, key = { i, _ -> "s${day.date}-$i" }) { _, row -> session(row) }
                        }
                    }
                    items(undated) { row -> session(row) }
                    item(key = "more") { LaterButton(later, onMore = { parts = later.parts + 1 }) }
                }
            }
        }
        }
    }
}

/** Tranches lues au-delà des 4 premières semaines ([parts] : tranches affichées, la première comprise). */
private data class LaterRows(val rows: List<PlanRow> = emptyList(), val parts: Int = 1, val loading: Boolean = false, val error: String? = null)

/** Bas du calendrier : jusqu'où COROS a été lu, et la tranche suivante sur demande (jusqu'à J+90, limite de COROS). */
@Composable
private fun LaterButton(later: LaterRows, onMore: () -> Unit) {
    val end = ContextSnapshot.planWindow(later.parts - 1)?.let { LocalDate.now().plusDays(it.endOffset.toLong()) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        end?.let {
            Text(
                "Calendrier COROS lu jusqu'au ${it.format(LAST_DAY)}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        later.error?.let { Text(FriendlyError.of(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        when {
            later.loading -> Text("Lecture de COROS…", style = MaterialTheme.typography.bodySmall)
            ContextSnapshot.planWindow(later.parts) != null -> OutlinedButton(onClick = onMore) { Text("4 semaines de plus") }
            else -> Text("COROS ne planifie pas au-delà de 90 jours.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val LAST_DAY = java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.FRENCH)
/** Semaine : séances, durée, charge prévue en barre (relative à la semaine la plus chargée affichée) et écart à la précédente. */
/**
 * Charpente calculée par l'app : bloc replié (titre, semaine en cours, points signalés ; toutes les semaines sur demande).
 * Le brief de la semaine prochaine reste accessible sans déplier. Brouillon : ouvert d'emblée, avec les boutons pour
 * l'adopter ou l'ignorer.
 */
@Composable
private fun FrameCard(
    frame: PlanFrameEntity,
    weeks: List<FrameWeekEntity>,
    today: LocalDate,
    heading: String,
    onAdopt: (() -> Unit)? = null,
    onIgnore: (() -> Unit)? = null,
    onWeek: (() -> Unit)? = null,
) {
    if (weeks.isEmpty()) return
    var tableOpen by rememberSaveable(frame.id) { mutableStateOf(false) }
    val now = FrameText.current(weeks, today)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CollapsibleCard(
            title = heading,
            caption = now?.let { "Semaine ${weeks.indexOf(it) + 1}/${weeks.size}" } ?: "Commence le lundi ${weeks.first().weekStart}",
            initiallyOpen = onAdopt != null,
        ) {
            Text(FrameText.title(frame, weeks.size), style = MaterialTheme.typography.titleSmall)
            Text(
                now?.let { "Semaine ${weeks.indexOf(it) + 1}/${weeks.size} : ${FrameText.line(it, withReason = false)}" } ?: "Commence le lundi ${weeks.first().weekStart}",
                style = MaterialTheme.typography.bodyMedium,
            )
            now?.let { Text(it.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            now?.adjustmentReason?.let { Text("Ajusté par le coach : ${it.trimEnd('.')}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            frame.notes.lines().filter { it.isNotBlank() }.forEach { Text("À signaler : $it", style = MaterialTheme.typography.bodySmall) }
            if (tableOpen) {
                Text(FrameText.table(weeks, withReason = false), style = MaterialTheme.typography.bodySmall)
            }
            Text(
                if (tableOpen) "Masquer les semaines" else "Toutes les semaines",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = if (tableOpen) "Masquer les semaines" else "Afficher toutes les semaines") { tableOpen = !tableOpen }
                    .wrapContentHeight(Alignment.CenterVertically),
            )
            if (onAdopt != null && onIgnore != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onAdopt) { Text("Adopter") }
                    OutlinedButton(onClick = onIgnore) { Text("Ignorer") }
                }
            }
        }
        // Accès au brief sans déplier la charpente.
        onWeek?.let {
            SectionCard {
                ListRow(title = "Semaine prochaine", caption = "Préparer le brief", onClick = it)
            }
        }
    }
}

/** Bloc de tête : où en est la semaine (séances faites sur prévues, avancement, volume et charge prévus). */
@Composable
private fun WeekProgress(done: Int, total: Int, caption: String?) {
    SectionCard {
        BlockLabel("Cette semaine")
        Text(
            "$done ${if (done > 1) "séances" else "séance"} sur $total ${if (done > 1) "faites" else "faite"}",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        LinearProgressIndicator(progress = { if (total > 0) done.toFloat() / total else 0f }, modifier = Modifier.fillMaxWidth())
        caption?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
/** Semaine : séances, durée, charge prévue en barre (relative à la semaine la plus chargée affichée) et écart à la précédente. */
@Composable
private fun WeekHeader(week: PlanView.Week, previous: PlanView.Week?, maxLoad: Int, today: LocalDate, target: FrameWeekEntity? = null, strength: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(PlanView.weekLabel(week, today), style = MaterialTheme.typography.titleSmall)
        target?.let { Text("Charpente : ${FrameText.line(it, withReason = false)}" + (it.raceNote?.let { n -> " · $n" } ?: ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        strength?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = KColors.Force) }
        if (week.load > 0 && maxLoad > 0) {
            val colors = chartColors()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).height(6.dp).background(colors.grid, RoundedCornerShape(3.dp))) {
                    Box(Modifier.fillMaxWidth(week.load.toFloat() / maxLoad).height(6.dp).background(KColors.Load, RoundedCornerShape(3.dp)))
                }
                Text(
                    "charge ${week.load}" + (PlanView.loadChange(week, previous)?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Muscu de la semaine face à la cible ([StrengthTarget]) : faites, encore prévues dans COROS, à placer. Null pour un
 * athlète sans muscu récente ni prévue, pour une semaine passée, avant la lecture des réglages, et pour une semaine à
 * venir sans muscu (son plan n'est souvent pas encore écrit : rien ne manque).
 */
internal fun strengthLine(week: PlanView.Week, target: FrameWeekEntity?, done: List<StrengthSessionEntity>, settings: Settings?, today: LocalDate): String? {
    settings ?: return null
    val end = week.start.plusDays(6)
    val doneToday = done.any { it.date == today.toString() }
    val planned = week.days.filter { !it.date.isBefore(today) && !(it.date == today && doneToday) }.sumOf { d -> d.rows.count(PlanRules::strengthRow) }
    val ahead = week.start.isAfter(today)
    if (end.isBefore(today) || (planned == 0 && (done.isEmpty() || ahead))) return null
    val made = done.count { it.date >= week.start.toString() && it.date <= end.toString() }
    return StrengthTarget.weekLine(StrengthTarget.forWeek(StrengthTarget.preference(settings.strengthPriority, settings.strengthSessions), target), made, planned)
}

/** Libellé d'une séance de la semaine passée ou déjà faite aujourd'hui (texte et symbole : la couleur n'est jamais seule). */
private fun statusLabel(status: PlanCompliance.Status): String = when (status) {
    PlanCompliance.Status.DONE -> "✓ Faite"
    PlanCompliance.Status.SHORTER -> "✓ Faite, plus courte"
    PlanCompliance.Status.LONGER -> "✓ Faite, plus longue"
    PlanCompliance.Status.MOVED -> "✓ Faite un autre jour"
    PlanCompliance.Status.MISSED -> "✗ Non faite"
    PlanCompliance.Status.TODAY -> "Aujourd'hui"
}

/**
 * Séance : liseré et sport dans la couleur du sport (celle de l'écran Suivi), faits lisibles, ravitaillement intégré.
 * Jour de course : badge de priorité et objectif. Jour passé : faite ou non. Séance du jour encadrée. Toucher : détail
 * COROS et allures à ralentir s'il fait chaud ; les puces sous le titre ouvrent la raison, la modification ou le ravitaillement.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SessionCard(
    row: PlanRow,
    swimPace: Int?,
    why: String?,
    swapTargets: List<SwapPlanner.Session>,
    onSwap: (SwapPlanner.Session) -> Unit,
    color: Color,
    fueling: FuelingInfo?,
    race: RaceEntity?,
    status: PlanCompliance.Status?,
    heat: String?,
    openRaces: () -> Unit,
    onAskModify: (() -> Unit)?,
    /** Séance de muscu : puce « Perfs » vers « Mes records » ; null pour les autres sports. */
    onRecords: (() -> Unit)? = null,
    /** Muscu d'aujourd'hui pas encore faite : puce « Démarrer » vers la séance en salle. */
    onGym: (() -> Unit)? = null,
    onAdjust: (FuelingTarget) -> Unit,
) {
    var open by rememberSaveable(row.isoDate, row.title) { mutableStateOf(false) }
    // Détail du ravitaillement : l'état vit ici pour que la puce « Ravito » puisse l'ouvrir.
    var fuelOpen by rememberSaveable(row.isoDate, row.title, "fuel") { mutableStateOf(false) }
    val colors = chartColors()
    val rowDay = row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val isToday = rowDay == LocalDate.now()
    // Aujourd'hui ou à venir (une séance sans date lisible reste proposée).
    val upcoming = rowDay == null || !rowDay.isBefore(LocalDate.now())
    Card(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Replier" else "Déplier") { open = !open },
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = if (isToday) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Column(Modifier.weight(1f).padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Pastille de priorité (course) ou point du sport : la couleur tient sur une petite surface.
                            if (race != null) PriorityBadge(race.priority, colors, size = 20)
                            else Box(Modifier.size(8.dp).background(color, CircleShape))
                            Text(
                                if (race != null) "Course · priorité ${race.priority}" + (race.goal.takeIf { it.isNotBlank() }?.let { " · objectif $it" } ?: "")
                                // « Course à pied » : « Course » seul désigne aussi une compétition, deux lignes plus haut.
                                else PlanView.category(row).let { if (it == DashboardStats.SportCategory.RUN) "Course à pied" else it.label } + if (PlanView.isKey(row)) " · séance clé" else "",
                                style = MaterialTheme.typography.labelMedium,
                                color = race?.let { priorityColor(it.priority, colors) } ?: color,
                            )
                        }
                        if (row.isoDate == null) row.date?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                        Text(
                            race?.let { RaceLabels.shortName(it.name) } ?: row.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (status == PlanCompliance.Status.MISSED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                        // Chaleur prévue : simple indice, les allures à ralentir sont dans la carte ouverte.
                        listOfNotNull(PlanView.facts(row, swimPace).takeIf { it.isNotBlank() }, "Chaleur prévue".takeIf { heat != null })
                            .joinToString(" · ").takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        status?.let {
                            Text(
                                statusLabel(it),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (it == PlanCompliance.Status.MISSED) MaterialTheme.colorScheme.onSurfaceVariant else colors.good,
                            )
                        }
                    }
                    Icon(
                        if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val askModify = onAskModify != null && race == null && status == null
                val chipWhy = upcoming && why != null && !open
                val chipModify = upcoming && askModify && !open
                // Muscu : perfs (meilleure série par nombre de répétitions, 1RM estimé, cible) avant ou après la séance.
                val chipPerfs = onRecords != null
                // Pas de puce pour le ravitaillement : son bandeau, juste dessous, s'ouvre déjà au toucher.
                if (chipWhy || chipModify || chipPerfs || onGym != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        onGym?.let { AssistChip(onClick = it, label = { Text("Démarrer") }, modifier = Modifier.heightIn(min = Space.touch)) }
                        if (chipWhy) AssistChip(onClick = { open = true }, label = { Text("Pourquoi") }, modifier = Modifier.heightIn(min = Space.touch))
                        if (chipModify) AssistChip(onClick = { onAskModify?.invoke() }, label = { Text("Modifier") }, modifier = Modifier.heightIn(min = Space.touch))
                        if (chipPerfs) AssistChip(onClick = { onRecords?.invoke() }, label = { Text("Perfs") }, modifier = Modifier.heightIn(min = Space.touch))
                    }
                }
                if (open) {
                    if (race != null && race.name != row.title) Text(row.title, style = MaterialTheme.typography.bodySmall)
                    heat?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    row.details.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { items ->
                        Text("Détail COROS : " + items.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PlanView.swimNote(row, swimPace)?.let {
                        Text("Durée affichée : $it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    why?.let {
                        Text("Pourquoi cette séance", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    if (race != null) TextButton(onClick = openRaces) { Text("Voir la course") }
                    if (swapTargets.isNotEmpty()) {
                        var choosing by remember { mutableStateOf(false) }
                        TextButton(onClick = { choosing = true }) { Text("Échanger avec…") }
                        if (choosing) {
                            AlertDialog(
                                onDismissRequest = { choosing = false },
                                confirmButton = { TextButton(onClick = { choosing = false }) { Text("Annuler") } },
                                title = { Text("Échanger « ${row.title} » avec") },
                                text = {
                                    Column {
                                        Text("Deux nouvelles séances, vérifiées par le correcteur, à valider ; les anciennes sont à supprimer dans COROS.", style = MaterialTheme.typography.bodySmall)
                                        swapTargets.forEach { target ->
                                            TextButton(onClick = { choosing = false; onSwap(target) }) {
                                                Text("${target.row.isoDate?.let { PlanView.dayLabel(LocalDate.parse(it), LocalDate.now()) }} · ${target.row.title}")
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                    // Toute autre modification (alléger, décaler, remplacer) passe par le coach ; pas pour une séance déjà faite ou manquée.
                    if (onAskModify != null && race == null && status == null) {
                        TextButton(onClick = onAskModify) { Text("Demander au coach de la modifier") }
                    }
                }
                fueling?.let { FuelingStrip(it, fuelOpen, { fuelOpen = !fuelOpen }) { onAdjust(it.target) } }
            }
        }
    }
}

/** Ravitaillement dans la carte : une ligne (glucides, à emporter, boisson), le détail au toucher, l'ajustement en dialogue. */
@Composable
private fun FuelingStrip(info: FuelingInfo, open: Boolean, onToggle: () -> Unit, onAdjust: () -> Unit) {
    Column(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = if (open) "Replier le ravitaillement" else "Détail du ravitaillement") { onToggle() }
            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = if (open) 2.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ravitaillement", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(
                info.conditions?.let { "${it.temperature} °C prévus à ${it.startHour} h" } ?: "${FuelingTargets.DEFAULT_TEMPERATURE.toInt()} °C par défaut",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp).size(18.dp),
            )
        }
        Text(info.brief.summary, style = MaterialTheme.typography.bodySmall)
        if (open) {
            info.brief.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            TextButton(onClick = onAdjust) { Text("Ajuster durée, chaleur, intensité") }
        }
    }
}

/** Réponse JSON éventuelle : la plus grande liste d'objets trouvée (COROS répond aujourd'hui en texte). */
private fun extractRows(text: String): List<PlanRow> {
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
    val list = largestObjectList(root) ?: return emptyList()
    return list.map { obj ->
        val scalars = obj.filterValues { it is JsonPrimitive }.mapValues { (it.value as JsonPrimitive).content }
        val titleKey = scalars.keys.firstOrNull { k -> listOf("name", "title").any { k.contains(it, ignoreCase = true) } }
        val dateKey = scalars.keys.firstOrNull { k -> listOf("date", "day", "happen").any { k.contains(it, ignoreCase = true) } }
        val details = scalars.filterKeys { it != titleKey && it != dateKey }
            .filterValues { it.isNotBlank() && it != "null" }
            .entries.take(6)
            .joinToString(" · ") { "${it.key}: ${it.value}" }
        PlanRow(
            title = titleKey?.let { scalars[it] } ?: "Séance",
            date = dateKey?.let { scalars[it] },
            details = details,
        )
    }
}

private fun largestObjectList(element: JsonElement): List<JsonObject>? {
    var best: List<JsonObject>? = null
    fun visit(e: JsonElement) {
        when (e) {
            is JsonArray -> {
                val objects = e.filterIsInstance<JsonObject>()
                if (objects.isNotEmpty() && objects.size > (best?.size ?: 0)) best = objects
                e.forEach(::visit)
            }
            is JsonObject -> e.values.forEach(::visit)
            else -> Unit
        }
    }
    visit(element)
    return best
}
