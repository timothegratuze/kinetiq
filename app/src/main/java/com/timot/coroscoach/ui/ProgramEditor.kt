package com.timot.coroscoach.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.agent.ProgramExercise
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthPlan
import com.timot.coroscoach.agent.StrengthProgram
import com.timot.coroscoach.ui.theme.Space
import kotlinx.serialization.json.Json

/** Séance type gardée quand Android recrée l'écran ; vide : aucune. */
internal val ProgramSaver = Saver<StrengthProgram?, String>(
    save = { p -> p?.let { Json.encodeToString(StrengthProgram.serializer(), it) } ?: "" },
    restore = { text -> text.takeIf { it.isNotEmpty() }?.let { Json.decodeFromString(StrengthProgram.serializer(), it) } },
)

/** Séries d'un exercice ajouté : un point de départ du réglage, pas un conseil. */
private const val DEFAULT_SETS = 3

/**
 * Séance type à créer ou à modifier : nom, exercices dans l'ordre, séries. Ni charge ni répétitions : elles viennent des
 * séances faites, et progressent d'une fois à l'autre.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProgramEditor(
    program: StrengthProgram,
    /** Exercices déjà connus, proposés à l'ajout. */
    known: List<String>,
    onBack: () -> Unit,
    onSave: (StrengthProgram) -> Unit,
    /** Séance type enregistrée : ne plus la proposer ; null pour une nouvelle. */
    onArchive: (() -> Unit)?,
) {
    var edited by rememberSaveable(program, stateSaver = ProgramSaver) { mutableStateOf<StrengthProgram?>(program) }
    val draft = edited ?: program
    var adding by rememberSaveable { mutableStateOf(false) }
    var archiving by remember { mutableStateOf(false) }
    fun change(list: List<ProgramExercise>) {
        edited = draft.copy(exercises = list)
    }
    val leave = rememberDiscardGuard(dirty = draft != program, onLeave = onBack)
    BackHandler(enabled = draft == program, onBack = onBack)
    if (adding) {
        val present = draft.exercises.map { StrengthPlan.key(it.name) }
        AddExerciseDialog(known.filter { StrengthPlan.key(it) !in present }, onDismiss = { adding = false }) { name ->
            adding = false
            if (StrengthPlan.key(name) !in present) change(draft.exercises + ProgramExercise(name.trim(), DEFAULT_SETS))
        }
    }
    if (archiving) {
        ConfirmDialog(
            title = "Retirer « ${program.title} » ?",
            text = "Elle ne sera plus proposée. Tes séances passées et tes records restent.",
            confirmLabel = "Retirer",
            onConfirm = { onArchive?.invoke() },
            onDismiss = { archiving = false },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (program.id == 0L) "Nouvelle séance type" else "Séance type") },
                navigationIcon = { IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).imePadding().navigationBarsPadding()
                    .padding(horizontal = Space.screen, vertical = Space.s),
            ) {
                Button(onClick = { onSave(draft) }, enabled = draft.exercises.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Enregistrer") }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(Space.screen), verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            item {
                OutlinedTextField(
                    draft.title, { edited = draft.copy(title = it) },
                    label = { Text("Nom") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            itemsIndexed(draft.exercises, key = { _, e -> StrengthPlan.key(e.name) }) { i, e ->
                ExerciseCard(
                    e, first = i == 0, last = i == draft.exercises.lastIndex,
                    onSets = { n -> change(draft.exercises.mapIndexed { j, x -> if (j == i) x.copy(sets = n) else x }) },
                    onMove = { by -> change(draft.exercises.toMutableList().apply { add(i + by, removeAt(i)) }) },
                    onRemove = { change(draft.exercises.filterIndexed { j, _ -> j != i }) },
                )
            }
            item {
                TextButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = Space.touch)) { Text("Ajouter un exercice") }
                Text(
                    "Charges et répétitions viennent de tes séances : l'app part de la dernière séance normale. " +
                        "Une semaine de récup ou une séance interrompue ne change pas ta séance type.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onArchive != null) {
                    TextButton(
                        onClick = { archiving = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.padding(top = Space.s).heightIn(min = Space.touch),
                    ) { Text("Retirer cette séance type") }
                }
            }
        }
    }
}

@Composable
private fun ExerciseCard(e: ProgramExercise, first: Boolean, last: Boolean, onSets: (Int) -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    SectionCard(spacing = Space.xs) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(e.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = { onMove(-1) }, enabled = !first) { Icon(Icons.Filled.ArrowUpward, contentDescription = "Monter ${e.name}") }
            IconButton(onClick = { onMove(1) }, enabled = !last) { Icon(Icons.Filled.ArrowDownward, contentDescription = "Descendre ${e.name}") }
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "Retirer ${e.name}") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Séries", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            IconButton(onClick = { onSets(e.sets - 1) }, enabled = e.sets > 1) { Icon(Icons.Filled.Remove, contentDescription = "Une série de moins, ${e.name}") }
            Text(
                "${e.sets}",
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 32.dp).semantics { contentDescription = "${e.sets} série${if (e.sets > 1) "s" else ""}, ${e.name}" },
            )
            IconButton(onClick = { onSets(e.sets + 1) }, enabled = e.sets < StrengthEntry.MAX_SETS) { Icon(Icons.Filled.Add, contentDescription = "Une série de plus, ${e.name}") }
        }
    }
}
