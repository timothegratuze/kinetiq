package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.app.NotificationManagerCompat
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.MuscleGroup
import com.timot.coroscoach.agent.Muscles
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.agent.plainText
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.work.Notifier
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.Space
import com.timot.coroscoach.widget.WidgetUpdater

/** Puces d'exercice : les deux de référence, puis les exercices récents. */
internal fun strengthChips(recent: List<String>): List<String> = (listOf("Squat", "Soulevé de terre") + recent).distinctBy { plainText(it.trim()) }

private val WORD_SEP = Regex("""[\s\-_/]+""")

/**
 * Suggestions d'exercices pendant la saisie, insensibles à la casse et aux accents :
 * début du nom (« mts » → « MTS Row »), puis début d'un mot (« row » → « MTS Row »), puis sous-chaîne.
 */
internal fun exerciseSuggestions(query: String, known: List<String>, limit: Int = 6): List<String> {
    val q = plainText(query.trim())
    if (q.isEmpty()) return emptyList()
    val candidates = known.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { plainText(it) }
    val matching = candidates.filter { name ->
        val plain = plainText(name)
        plain != q && q in plain
    }
    val starts = matching.filter { plainText(it).startsWith(q) }
    val words = matching.filter { name ->
        val plain = plainText(name)
        !plain.startsWith(q) && plain.split(WORD_SEP).any { it.startsWith(q) }
    }
    val others = matching.filter { name ->
        val plain = plainText(name)
        !plain.startsWith(q) && plain.split(WORD_SEP).none { it.startsWith(q) }
    }
    return (starts + words + others).take(limit)
}

/** Valeurs de RPE proposées : 6 à 10 par demi-point (échelle en répétitions en réserve, Zourdos 2016). */
internal val RPE_VALUES: List<Double> = (12..20).map { it / 2.0 }

/**
 * Exercice à l'écran : nom et séries (texte saisi, converti à l'enregistrement). [block] et [zone] : ce que la montre dit
 * d'un exercice sans nom ([StrengthEntry.Row]).
 */
internal data class ExerciseForm(val name: String, val sets: List<SetForm>, val block: Int = 0, val zone: String = "")

internal data class SetForm(val reps: String, val kg: String, val rpe: Double?)

private fun kgText(v: Double) = if (v <= 0) "" else String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

/**
 * Séries consécutives du même exercice regroupées en un bloc ; les séries sans nom forment des blocs à nommer, un par
 * exercice que la montre a numéroté.
 */
internal fun forms(rows: List<StrengthEntry.Row>): List<ExerciseForm> = rows.fold(mutableListOf<ExerciseForm>()) { acc, r ->
    val set = SetForm(if (r.reps > 0) r.reps.toString() else "", kgText(r.weightKg), r.rpe)
    val last = acc.lastOrNull()
    val same = last != null && last.name == r.exercise && when {
        r.exercise.isNotBlank() -> true
        r.block > 0 || last.block > 0 -> r.block == last.block
        // Séance libre sans numéros (avant le 17/12/2026) : un changement de charge annonce souvent un nouvel exercice.
        else -> last.sets.last().kg == set.kg
    }
    if (same) acc[acc.lastIndex] = last!!.copy(sets = last.sets + set) else acc += ExerciseForm(r.exercise, listOf(set), r.block, r.zone)
    acc
}

/** Séries de l'écran converties ; null et le message si une valeur est illisible. */
internal fun toRows(forms: List<ExerciseForm>): Pair<List<StrengthEntry.Row>?, String?> {
    val rows = mutableListOf<StrengthEntry.Row>()
    forms.forEachIndexed { i, f ->
        f.sets.forEachIndexed { j, s ->
            val reps = s.reps.trim().toIntOrNull() ?: return null to "Exercice ${i + 1}, série ${j + 1} : répétitions à remplir."
            val kg = s.kg.trim().replace(',', '.').ifEmpty { "0" }.toDoubleOrNull() ?: return null to "Exercice ${i + 1}, série ${j + 1} : charge illisible."
            rows += StrengthEntry.Row(f.name.trim(), reps, kg, s.rpe)
        }
    }
    return rows to null
}

/**
 * Saisie aplatie en chaînes pour être gardée : nom, « nombre de séries|numéro|zone », puis répétitions, charge, RPE de
 * chaque série.
 */
internal fun flatten(forms: List<ExerciseForm>): List<String> = buildList {
    forms.forEach { f ->
        add(f.name)
        add("${f.sets.size}|${f.block}|${f.zone}")
        f.sets.forEach { s ->
            add(s.reps)
            add(s.kg)
            add(s.rpe?.toString().orEmpty())
        }
    }
}

/**
 * Inverse de [flatten] ; une liste incohérente s'arrête au dernier exercice complet. Une saisie gardée avant une mise à jour
 * de l'app n'a que le nombre de séries : elle est reprise, sans numéro ni zone.
 */
internal fun unflatten(flat: List<String>): List<ExerciseForm> {
    val out = mutableListOf<ExerciseForm>()
    var i = 0
    while (i + 1 < flat.size) {
        val head = flat[i + 1].split('|', limit = 3)
        val count = head[0].toIntOrNull()?.takeIf { it >= 0 && i + 2 + it * 3 <= flat.size } ?: break
        val start = i + 2
        out += ExerciseForm(
            flat[i],
            List(count) { k -> SetForm(flat[start + k * 3], flat[start + k * 3 + 1], flat[start + k * 3 + 2].toDoubleOrNull()) },
            block = head.getOrNull(1)?.toIntOrNull() ?: 0,
            zone = head.getOrNull(2).orEmpty(),
        )
        i = start + count * 3
    }
    return out
}

/** La saisie survit à un aller-retour d'écran (« Mes records », autre onglet) et à la mort du process. */
private val FormsSaver = listSaver<List<ExerciseForm>, String>(save = { flatten(it) }, restore = { unflatten(it) })

/**
 * Séance de muscu série par série, sans IA (comme le journal du matin) : séries de la montre préremplies quand COROS a
 * la séance du jour, à nommer et compléter (répétitions, charge, RPE) ; sinon saisie libre, gardée dans l'app.
 * L'enregistrement remplace les exercices déjà déclarés pour ce jour ([StrengthEntry.saveSession]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StrengthSessionScreen(container: AppContainer, onBack: () -> Unit, openRecords: () -> Unit, initialDate: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = LocalSnack.current
    val today = LocalDate.now().toString()
    // Jour choisi à la main, avec le jour de ce choix : gardé pour la journée seulement. Un écran restauré un autre
    // jour (onglet resté ouvert) revient à la date par défaut plutôt qu'à une date périmée.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var date by remember(initialDate) {
        mutableStateOf(
            picked?.split('|')?.takeIf { it.size == 2 && it[1] == today }?.get(0)
                ?: initialDate?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
                ?: today,
        )
    }
    var exercises by rememberSaveable(stateSaver = FormsSaver) { mutableStateOf(listOf<ExerciseForm>()) }
    // Séance telle que lue ou enregistrée : la saisie est « en cours » dès qu'elle s'en écarte.
    var base by rememberSaveable(stateSaver = FormsSaver) { mutableStateOf(listOf<ExerciseForm>()) }
    // Jour dont la séance est à l'écran : sa saisie en cours n'est pas écrasée par une relecture au retour sur l'écran.
    var loadedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableStateOf(0) }
    val recent by produceState(emptyList<String>(), refreshKey) {
        value = runCatchingCancellable { container.strengthEntry.recentExercises(limit = 8) }.getOrDefault(emptyList())
    }
    val known by produceState(emptyList<String>(), refreshKey) {
        value = runCatchingCancellable { container.strengthEntry.knownExercises() }.getOrDefault(emptyList())
    }
    val pastSessions by produceState(emptyList<com.timot.coroscoach.data.db.StrengthSessionEntity>(), refreshKey) {
        value = runCatchingCancellable { container.strengthEntry.recentSessions(limit = 12) }.getOrDefault(emptyList())
    }
    val recentChips = remember(recent) { strengthChips(recent) }
    val allKnown = remember(known, exercises) {
        (exercises.map { it.name.trim() }.filter { it.isNotBlank() } + known).distinctBy { plainText(it) }
    }

    // Séance du jour choisi relue à chaque changement de date (lecture COROS pour les séries de la montre).
    LaunchedEffect(date) {
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return@LaunchedEffect
        // Saisie en cours pour ce jour (retour depuis « Mes records » ou un autre onglet, process relancé) : gardée
        // telle quelle. Sans saisie en cours, la séance est relue : COROS a pu la recevoir entre-temps.
        if (loadedFor == date && exercises != base) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        val draft = runCatchingCancellable { container.strengthEntry.draft(day) }.getOrNull()
        exercises = draft?.rows?.let(::forms).orEmpty()
        base = exercises
        note = draft?.note ?: "Séance illisible : saisis-la à la main."
        loadedFor = date
        loading = false
    }

    val dirty = !loading && exercises != base
    val back = rememberDiscardGuard(dirty && !saving, onBack)
    // Changer de jour remplace les séries à l'écran : même confirmation que le retour quand une saisie est en cours.
    var pendingDate by remember { mutableStateOf<String?>(null) }
    fun show(iso: String) {
        date = iso
        picked = "$iso|$today"
    }
    fun pickDate(iso: String) {
        if (iso == date) return
        if (dirty) pendingDate = iso else show(iso)
    }
    pendingDate?.let { target ->
        ConfirmDialog(
            title = "Abandonner tes modifications ?",
            text = "Ce que tu as saisi pour ce jour ne sera pas enregistré.",
            confirmLabel = "Abandonner",
            onConfirm = { show(target) },
            onDismiss = { pendingDate = null },
        )
    }

    fun update(i: Int, f: ExerciseForm) {
        exercises = exercises.toMutableList().also { it[i] = f }
    }

    fun save() {
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return
        val (rows, problem) = toRows(exercises)
        if (rows == null) {
            error = problem
            return
        }
        saving = true
        scope.launch {
            val result = runCatchingCancellable { container.strengthEntry.saveSession(day, rows) }
                .getOrElse { StrengthEntry.Result.Error("Enregistrement impossible : ${it.message}") }
            saving = false
            if (result is StrengthEntry.Result.Saved) {
                error = null
                // Ce qui vient d'être enregistré devient la référence : plus rien à abandonner.
                base = exercises
                refreshKey++
                NotificationManagerCompat.from(context).cancel(Notifier.debriefId(result.labelId))
                snack?.show(result.text.lines().first())
                // Muscu du jour saisie : le widget ne propose plus de la démarrer.
                runCatchingCancellable { WidgetUpdater.redraw(context) }
            } else {
                error = result.text
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Séance de muscu") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
                actions = { TextButton(onClick = openRecords) { Text("Mes records") } },
            )
        },
        // Bouton fixe en bas, au-dessus du clavier : toujours visible pendant la saisie des séries.
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).imePadding().navigationBarsPadding()
                    .padding(horizontal = Space.screen, vertical = Space.s),
            ) {
                // Erreur annoncée par TalkBack dès qu'elle apparaît, juste au-dessus du bouton qui l'a produite.
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = Space.xs),
                    )
                }
                Button(
                    enabled = !saving && !loading,
                    modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch),
                    onClick = ::save,
                ) { Text("Enregistrer la séance") }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(Space.screen),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            item {
                DateField(iso = date, onIso = ::pickDate, label = "Date", modifier = Modifier.fillMaxWidth())
                if (pastSessions.isNotEmpty()) {
                    val chipDate = remember { java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH) }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = Space.s),
                        horizontalArrangement = Arrangement.spacedBy(Space.s),
                    ) {
                        pastSessions.forEach { session ->
                            val label = runCatching { LocalDate.parse(session.date).format(chipDate) }.getOrDefault(session.date)
                            FilterChip(
                                selected = session.date == date,
                                onClick = { pickDate(session.date) },
                                label = { Text("$label · ${session.sets} s.") },
                                modifier = Modifier.heightIn(min = Space.touch),
                            )
                        }
                    }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs)) }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.s))
            }
            itemsIndexed(exercises) { i, f ->
                ExerciseCard(
                    index = i,
                    form = f,
                    recentChips = recentChips,
                    knownExercises = allKnown,
                    onChange = { update(i, it) },
                    onRemove = { exercises = exercises.filterIndexed { k, _ -> k != i } },
                )
            }
            item {
                OutlinedButton(
                    onClick = { exercises = exercises + ExerciseForm("", listOf(SetForm("", "", null))) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = Space.touch),
                ) { Text("Ajouter un exercice") }
            }
            item {
                Text(
                    "Les séries sans nom en fin de séance COROS restent non attribuées. RPE : 10 = échec, 9 = une répétition en réserve, 8 = deux.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.s),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExerciseCard(
    index: Int,
    form: ExerciseForm,
    recentChips: List<String>,
    knownExercises: List<String>,
    onChange: (ExerciseForm) -> Unit,
    onRemove: () -> Unit,
) {
    var nameFocused by remember { mutableStateOf(false) }
    val suggestions = when {
        form.name.isBlank() -> recentChips
        nameFocused -> exerciseSuggestions(form.name, knownExercises)
        else -> emptyList()
    }
    SectionCard(spacing = Space.s) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = form.name,
                onValueChange = { onChange(form.copy(name = it)) },
                label = { Text("Exercice ${index + 1}") },
                singleLine = true,
                modifier = Modifier.weight(1f).onFocusChanged { nameFocused = it.isFocused },
                supportingText = if (form.name.isBlank() && form.zone.isEmpty()) null else {
                    {
                        val groups = Muscles.groups(form.name)
                        when {
                            // Pas encore de nom : la zone vue par la montre aide à reconnaître l'exercice.
                            form.name.isBlank() -> Text("Zone COROS : ${StrengthParser.zoneLabel(form.zone)}")
                            // Groupes reconnus à la couleur du domaine Force ; « non reconnu » reste neutre.
                            groups == listOf(MuscleGroup.OTHER) -> Text("Muscle non reconnu")
                            else -> Text(groups.joinToString(" + ") { it.label }, color = KColors.Force)
                        }
                    }
                },
            )
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "Retirer l'exercice ${index + 1}") }
        }
        if (suggestions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                suggestions.forEach { name ->
                    FilterChip(selected = false, onClick = { onChange(form.copy(name = name)) }, label = { Text(name) }, modifier = Modifier.heightIn(min = Space.touch))
                }
            }
        }
        form.sets.forEachIndexed { j, s ->
            SetRow(
                number = j + 1,
                set = s,
                onChange = { new -> onChange(form.copy(sets = form.sets.toMutableList().also { it[j] = new })) },
                onRemove = { onChange(form.copy(sets = form.sets.filterIndexed { k, _ -> k != j })) },
            )
        }
        // Nouvelle série : copie de la dernière, prête à ajuster.
        TextButton(
            onClick = { onChange(form.copy(sets = form.sets + (form.sets.lastOrNull() ?: SetForm("", "", null)))) },
            modifier = Modifier.heightIn(min = Space.touch),
        ) { Text("Ajouter une série") }
    }
}

@Composable
private fun SetRow(number: Int, set: SetForm, onChange: (SetForm) -> Unit, onRemove: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "$number",
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = "Série $number" },
        )
        OutlinedTextField(
            value = set.reps,
            onValueChange = { onChange(set.copy(reps = it)) },
            label = { Text("Rép.") },
            singleLine = true,
            // « Suivant » passe aux kilos sans fermer le clavier.
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = set.kg,
            onValueChange = { onChange(set.copy(kg = it)) },
            label = { Text("kg") },
            placeholder = { Text("PDC") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            modifier = Modifier.weight(1.2f),
        )
        Box {
            OutlinedButton(onClick = { choosing = true }, modifier = Modifier.heightIn(min = Space.touch), contentPadding = PaddingValues(horizontal = Space.m)) {
                Text(set.rpe?.let { "RPE ${StrengthEntry.rpeText(it)}" } ?: "RPE")
            }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                DropdownMenuItem(text = { Text("Sans RPE") }, onClick = { onChange(set.copy(rpe = null)); choosing = false })
                RPE_VALUES.forEach { v ->
                    DropdownMenuItem(text = { Text("RPE ${StrengthEntry.rpeText(v)}") }, onClick = { onChange(set.copy(rpe = v)); choosing = false })
                }
            }
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "Retirer la série $number") }
    }
}
