package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.PredictionCheck
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.ScreenContext
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.work.RaceFlow
import kotlinx.coroutines.launch

/** Segments de l'onglet Courses. */
enum class CoursesSegment(val label: String) { UPCOMING("À venir"), PAST("Passées") }

/**
 * Onglet Courses : les courses à venir (briefing, allures, affûtage, objectif) et les passées (résultats, records,
 * évolution des chronos), avec une seule barre, un seul bouton d'ajout et un seul éditeur plein écran.
 * [segment] null : « À venir » s'il y a une course à venir, sinon « Passées ».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoursesScreen(
    container: AppContainer,
    segment: CoursesSegment?,
    onSegment: (CoursesSegment) -> Unit,
    openChat: (Long) -> Unit,
    openDebrief: (String) -> Unit,
    openDraft: (String) -> Unit,
    onAskCoach: (String, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    val races by remember { container.db.races().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val predictions by remember { container.db.predictions().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val check = remember(races, predictions) { PredictionCheck.compute(races, predictions) }
    var editing by remember { mutableStateOf<Pair<RaceEntity, Boolean>?>(null) }
    var menu by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf(false) }
    val snack = LocalSnack.current

    val upcomingCount = races.count { !it.dismissed && it.date >= today.toString() }
    val pastCount = RaceHistory.entries(races, today).size
    val current = segment ?: if (upcomingCount > 0) CoursesSegment.UPCOMING else CoursesSegment.PAST
    val newUpcoming = { editing = RaceEntity(name = "", date = today.toString(), source = "manual") to true }
    val newResult = { editing = RaceEntity(name = "", date = today.toString(), source = "manual", briefSent = true) to false }
    val findInCoros = { openDraft(RaceHistory.findDraft(today)) }
    val syncCoros: () -> Unit = {
        if (!syncing) {
            syncing = true
            scope.launch {
                message = "Lecture du calendrier COROS…"
                message = runCatchingCancellable { RaceFlow.syncFromCoros(container) }.fold(
                    onSuccess = { if (it == 0) "Aucune nouvelle course dans le calendrier (90 j)." else "$it course(s) ajoutée(s)." },
                    onFailure = { FriendlyError.of(it.message) },
                )
                syncing = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Courses") },
                actions = {
                    AskCoachPill {
                        onAskCoach(
                            "Courses · ${current.label}",
                            if (current == CoursesSegment.UPCOMING) ScreenContext.races(races, today, check) else ScreenContext.history(races, today, check.riegel),
                        )
                    }
                    if (current == CoursesSegment.UPCOMING) {
                        IconButton(onClick = syncCoros) { Icon(Icons.Filled.Refresh, contentDescription = "Lire le calendrier COROS") }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Plus d'actions") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            // Le bouton + ajoute selon l'onglet affiché : le menu propose l'autre cas.
                            if (current == CoursesSegment.UPCOMING) {
                                DropdownMenuItem(text = { Text("Ajouter un résultat") }, onClick = { menu = false; newResult() })
                            } else {
                                DropdownMenuItem(text = { Text("Ajouter une course à venir") }, onClick = { menu = false; newUpcoming() })
                            }
                            DropdownMenuItem(text = { Text("Retrouver mes courses passées dans COROS") }, onClick = { menu = false; findInCoros() })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = if (current == CoursesSegment.UPCOMING) newUpcoming else newResult) {
                Icon(Icons.Filled.Add, contentDescription = if (current == CoursesSegment.UPCOMING) "Ajouter une course" else "Ajouter un résultat")
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            // Segments en puces, comme les autres sélecteurs de l'app.
            ChoiceChips(
                options = CoursesSegment.entries.map { it to "${it.label} (${if (it == CoursesSegment.UPCOMING) upcomingCount else pastCount})" },
                selected = current,
                onSelect = onSegment,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            // Marge basse : le bouton + ne cache pas la dernière course.
            val content = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 96.dp)
            when (current) {
                // Tirer vers le bas relit le calendrier COROS, comme le bouton Rafraîchir.
                CoursesSegment.UPCOMING -> RefreshBox(syncing, syncCoros, Modifier.fillMaxSize()) {
                    UpcomingRaces(
                        container, races, check, today, message, content, openChat, openDebrief, openDraft,
                        onEdit = { editing = it to true },
                    )
                }
                CoursesSegment.PAST -> PastRaces(
                    container, races, check.riegel, check, today, content,
                    onEdit = { editing = it to false },
                    onAdd = newResult,
                    onFind = findInCoros,
                )
            }
        }
    }

    editing?.let { (initial, upcoming) ->
        RaceEditor(
            initial = initial,
            today = today,
            upcoming = upcoming,
            onCancel = { editing = null },
            onSave = { race ->
                scope.launch {
                    if (race.id == 0L) container.db.races().insert(race) else container.db.races().update(race)
                    editing = null
                    snack?.show(if (race.id == 0L) "Course ajoutée" else "Course enregistrée")
                }
            },
        )
    }
}
