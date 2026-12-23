package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.MuscleFreshness
import com.timot.coroscoach.agent.StrengthPlan
import com.timot.coroscoach.agent.StrengthProgram
import com.timot.coroscoach.agent.StrengthRecords
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.Space
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

private val LONG = DateTimeFormatter.ofPattern("d MMMM", Locale.FRENCH)

/** Avant la séance : ce que l'app propose, ce qui la change aujourd'hui, et le bouton pour commencer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GymStart(
    container: AppContainer,
    records: List<StrengthRecords.Exercise>?,
    known: List<String>,
    onBack: () -> Unit,
    openEntry: () -> Unit,
    onStart: (GymSession) -> Unit,
) {
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    val snack = LocalSnack.current
    var editing by rememberSaveable(stateSaver = ProgramSaver) { mutableStateOf<StrengthProgram?>(null) }
    // Séance modifiée en dernier : l'écran revient sur elle, pas sur la première de la liste.
    var edited by rememberSaveable { mutableStateOf<String?>(null) }
    val programs by remember { container.db.programs().observeAll() }.collectAsStateWithLifecycle(null)
    val day by produceState<StrengthPlan.Day?>(null, today, programs) {
        value = runCatchingCancellable {
            val planned = container.widgetStore.load().takeIf { it.date == today.toString() }
            StrengthPlan.load(container.db, container.settings.current(), today, planned?.todayWorkouts.orEmpty(), planned?.tomorrowWorkouts.orEmpty())
        }.getOrNull() ?: StrengthPlan.Day(emptyList(), emptyList(), 0, 0)
    }
    editing?.let { program ->
        fun write(done: String, change: suspend () -> Unit) {
            scope.launch {
                runCatchingCancellable { change() }.onSuccess { snack?.show(done) }.onFailure { snack?.show("Enregistrement impossible : ${it.message}") }
                editing = null
            }
        }
        ProgramEditor(
            program, known,
            onBack = { editing = null },
            onSave = { changed ->
                write("Séance type enregistrée") {
                    val id = container.strengthPrograms.save(changed)
                    edited = container.strengthPrograms.all().firstOrNull { it.id == id }?.title
                }
            },
            onArchive = if (program.id == 0L) null else ({ write("Séance type retirée") { container.strengthPrograms.archive(program.id) } }),
        )
        return
    }
    GymStartContent(
        day = day.takeIf { records != null && programs != null },
        today = today,
        onBack = onBack,
        openEntry = openEntry,
        first = edited,
        onEdit = {
            editing = it
            edited = it.title
        },
        onStart = { proposal ->
            val now = container.clock.millis()
            // Séance libre : gardée comme séance type d'office seulement s'il n'y en a encore aucune.
            val session = if (proposal == null) GymSession.free(today, now, keep = programs.orEmpty().none { !it.archived }) else GymSession.start(proposal, records.orEmpty(), today, now)
            onStart(session.copy(mode = day?.mode ?: StrengthPlan.Mode.NORMAL, legsOff = day?.legsOff))
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GymStartContent(
    /** Null : calcul en cours. */
    day: StrengthPlan.Day?,
    today: LocalDate,
    onBack: () -> Unit,
    openEntry: () -> Unit,
    /** Séance à montrer d'abord, par son nom ; null : celle que l'app propose. */
    first: String? = null,
    /** Séance type à modifier ou à créer ([StrengthProgram.id] 0). */
    onEdit: (StrengthProgram) -> Unit = {},
    /** Séance choisie ; null : séance libre. */
    onStart: (StrengthPlan.Proposal?) -> Unit,
) {
    var chosen by rememberSaveable(today.toString(), first) { mutableStateOf(first) }
    val proposal = day?.proposals?.let { list -> list.firstOrNull { it.title == chosen } ?: list.firstOrNull() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Séance en salle") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
                actions = { TextButton(onClick = openEntry) { Text("Saisir après coup") } },
            )
        },
        bottomBar = {
            if (day != null) {
                BottomActions {
                    Button(onClick = { onStart(proposal) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(if (proposal != null) "Commencer" else "Commencer une séance libre")
                    }
                    if (proposal != null) TextButton(onClick = { onStart(null) }, modifier = Modifier.heightIn(min = Space.touch)) { Text("Séance libre") }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(Space.screen), verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            if (day == null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                return@LazyColumn
            }
            if (day.notes.isNotEmpty()) {
                item {
                    SectionCard {
                        SectionTitle("Aujourd'hui", Modifier)
                        day.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            if (proposal == null) {
                item {
                    SectionCard {
                        Text("Pas de séance à proposer", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                        Text(
                            "L'app reprend tes propres séances : il lui en faut une avec ses exercices nommés, dans les 12 dernières semaines. " +
                                "Commence une séance libre et ajoute tes exercices au fur et à mesure : la prochaine sera calculée.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        NewProgramButton(onEdit)
                    }
                }
                return@LazyColumn
            }
            if (day.proposals.size > 1) {
                item {
                    FlowRowChips(day.proposals.map { "${it.title} · ${it.lastDate?.format(SHORT) ?: "nouvelle"}" }, selected = day.proposals.indexOf(proposal)) { chosen = day.proposals[it].title }
                }
            }
            item {
                SectionCard(spacing = Space.s) {
                    Text(proposal.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    Text(
                        origin(proposal) + "\n" +
                            "Muscu cette semaine : ${day.doneThisWeek} sur ${day.target} visée${if (day.target > 1) "s" else ""}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    proposal.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = KColors.Attention) }
                    proposal.items.forEachIndexed { i, item ->
                        if (i > 0) RowDivider()
                        Column(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                            Text(item.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (item.sets.isEmpty()) "${item.count} série${if (item.count > 1) "s" else ""}, charge à choisir" else setsLine(item.sets),
                                style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                                color = KColors.Force,
                            )
                            if (item.last.isNotEmpty()) {
                                Text(
                                    lastLine(item.last, item.lastDate?.toString(), item.later),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            item.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = KColors.Attention) }
                        }
                    }
                    TextButton(onClick = { onEdit(proposal.program) }, modifier = Modifier.heightIn(min = Space.touch)) {
                        Text(if (proposal.program.id == 0L) "Modifier et garder comme séance type" else "Modifier la séance type")
                    }
                }
            }
            item { NewProgramButton(onEdit) }
            item {
                CollapsibleCard("Comment c'est calculé") {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        // Un paragraphe par sujet, son titre plus marqué : le texte se parcourt au lieu de se lire d'un bloc.
                        GYM_INFO.lines().forEach { line ->
                            val topic = line.substringBefore(" : ")
                            Text(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)) { append(topic) }
                                    append(line.removePrefix(topic))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** « Séance type, 14 séries. Dernière fois le 18 décembre. » ; déduite de l'historique, elle dit d'où elle vient. */
private fun origin(p: StrengthPlan.Proposal): String {
    val sets = "${p.sets} série${if (p.sets > 1) "s" else ""}"
    val date = p.lastDate?.format(LONG)
    return when {
        p.program.id == 0L -> "$sets, d'après tes dernières séances (${date.orEmpty()})."
        date == null -> "Séance type, $sets. Jamais faite pour l'instant."
        else -> "Séance type, $sets. Dernière fois le $date."
    }
}

@Composable
private fun NewProgramButton(onEdit: (StrengthProgram) -> Unit) {
    TextButton(onClick = { onEdit(StrengthProgram(title = "", exercises = emptyList())) }, modifier = Modifier.heightIn(min = Space.touch)) { Text("Créer une séance type") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowChips(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        labels.forEachIndexed { i, label ->
            FilterChip(selected = i == selected, onClick = { onSelect(i) }, label = { Text(label) }, modifier = Modifier.heightIn(min = Space.touch))
        }
    }
}

internal val GYM_INFO = """
    D'où vient la séance : tes séances types, sinon tes propres séances des 12 dernières semaines. L'app propose d'abord celle que tu as faite il y a le plus longtemps ; une séance pas refaite depuis 3 semaines passe après les autres. Tout est calculé sur ton téléphone, sans IA.
    Séance type : elle garde tes exercices et leurs séries, et ne change que si tu la changes, ici ou au bilan.
    Charge de départ : ta dernière séance normale. Une semaine allégée ou une séance interrompue ne compte pas ; une séance libre compte si l'exercice y est au même format et au moins aussi lourd. S'il te manquait des séries, la même charge revient avec toutes les séries. Un jour normal à plus de 10 % sous ta charge, elle est reproposée une fois ; si tu baisses encore, l'app te suit. Un exercice prévu dans plusieurs séances types a une progression par séance.
    Progression (règle de l'app) : à RPE 8,5 ou moins sur ta série la plus dure, 2,5 kg de plus ; au-dessus ou sans RPE, une répétition de plus en tout ; à RPE 10, la même séance. Quand tes répétitions gagnées valent le pas de charge suivant (même 1RM estimé), la charge monte et tu reviens à tes répétitions de départ. Des séries plus courtes se complètent d'abord : une répétition en tout, ou une par série un jour facile. Sous 25 kg, 2,5 kg dépassent les 10 % de hausse conseillés (ACSM 2009) : des répétitions d'abord, jusqu'à 15 au plus. Un RPE facile ne compte que si ta dernière série est notée. Le pas de charge se règle par exercice, selon ton matériel.
    Semaine de récup, reprise, exercice pas refait depuis ${MuscleFreshness.NOVELTY_DAYS} jours : charges −10 à −15 %, moitié moins de séries, les plus lourdes gardées. La force se garde environ 3 semaines sans entraînement, puis baisse plus vite (McMaster 2013, sportifs d'élite). Affûtage : mêmes charges, moitié moins de séries ; la force se garde avec peu de volume tant que la charge reste lourde (Spiering 2021, population générale). Course A dans 5 jours ou moins, course B dans 2 jours ou moins : pas de jambes.
    Échauffement : 6 répétitions à 40 % puis à 80 % de la charge du jour, l'échauffement le plus favorable au développé couché chez 40 pratiquants. Au squat, la série à 80 % seule a fait mieux (Ribeiro 2020) : tu peux sauter celle à 40 %. L'étendre aux autres mouvements est un choix de l'app.
    Repos : 2 min sur les séries lourdes, 1 min 30 sur les autres mouvements à plusieurs articulations, 1 min ailleurs : des durées courtes, que tu as choisies. Pour la force, 3 min ont fait mieux progresser que 1 min chez 21 pratiquants (Schoenfeld 2016), mais les études ne s'accordent pas : règle-le comme tu le sens, la durée est gardée pour les séries suivantes.
    Ce sont des points de départ : ton ressenti du jour prime.
""".trimIndent()
