package com.timot.coroscoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.GymExercise
import com.timot.coroscoach.agent.GymRest
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.Muscles
import com.timot.coroscoach.agent.SetDone
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthParser
import com.timot.coroscoach.agent.StrengthPlan
import com.timot.coroscoach.agent.StrengthRecords
import com.timot.coroscoach.agent.fr
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.theme.HeroNumberStyle
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.Space
import com.timot.coroscoach.work.GymFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

private fun shortDate(iso: String): String = runCatching { LocalDate.parse(iso).format(SHORT) }.getOrDefault(iso)

private fun kgLabel(kg: Double): String = kg.fr(2).trimEnd('0').trimEnd(',')

/**
 * Séries en une ligne : identiques, « 4 × 5 × 102,5 kg » ; même charge et répétitions différentes, « 13, 12, 12 rép. à
 * 60 kg » ; sinon une par charge, « 1 × 5 × 60 kg, 3 × 5 × 100 kg ».
 */
internal fun setsLine(sets: List<SetDone>): String {
    val kg = sets.firstOrNull()?.kg ?: return ""
    if (sets.all { it.kg == kg } && sets.any { it.reps != sets.first().reps }) {
        return sets.joinToString(", ") { "${it.reps}" } + " rép. " + if (kg > 0) "à ${kgLabel(kg)} kg" else "au poids du corps"
    }
    val blocks = sets.fold(mutableListOf<Pair<SetDone, Int>>()) { acc, s ->
        val last = acc.lastOrNull()
        if (last != null && last.first.reps == s.reps && last.first.kg == s.kg) acc[acc.lastIndex] = last.first to last.second + 1 else acc += s to 1
        acc
    }
    // Séries différentes : le nombre de séries partout, sinon « 13 × 60 kg » se lirait comme 13 séries.
    val counted = sets.size > 1
    return blocks.joinToString(", ") { (s, n) -> (if (counted) "$n × " else "") + StrengthRecords.setLabel(s.reps, s.kg) }
}

/** RPE d'une liste de séries : « à RPE 8 », « à RPE 7,5 à 9 », vide si aucun n'est connu. */
private fun rpeRange(sets: List<SetDone>): String {
    val known = sets.mapNotNull { it.rpe }
    val low = known.minOrNull() ?: return ""
    val high = known.max()
    return " à RPE " + StrengthEntry.rpeText(low) + if (high > low) " à ${StrengthEntry.rpeText(high)}" else ""
}

/** Pas du réglage de charge : 2,5 kg à la barre, 1 kg sous 20 kg. */
internal fun kgStep(kg: Double, up: Boolean): Double = if (kg > StrengthPlan.BAR_KG || (up && kg >= StrengthPlan.BAR_KG)) StrengthRecords.INCREMENT_KG else 1.0

/**
 * Charge d'un appui sur − ou + : [kgStep], ou le pas choisi pour l'exercice, compté depuis [base], une charge déjà faite
 * sur cet appareil. De 62,5 kg, un pas de 5 kg mène à 65 ou à 60, pas à 67,5.
 */
internal fun nudged(kg: Double, up: Boolean, step: Double?, base: Double?): Double {
    if (step == null) return (if (up) kg + kgStep(kg, up = true) else kg - kgStep(kg, up = false)).coerceIn(0.0, MAX_KG)
    val from = base ?: 0.0
    val rank = (kg - from) / step
    return (from + step * if (up) floor(rank + 1e-6) + 1 else ceil(rank - 1e-6) - 1).coerceIn(0.0, MAX_KG)
}

/** « 2:05 » ; jamais négatif. */
internal fun clockText(ms: Long): String = ((ms.coerceAtLeast(0) + 999) / 1000).let { "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}" }

/**
 * Séance en salle : la séance du jour calculée par l'app ([StrengthPlan]), puis chaque série notée d'un geste, avec le
 * minuteur de repos. Sans IA, et rien n'est écrit dans COROS.
 */
@Composable
fun GymScreen(container: AppContainer, onBack: () -> Unit, openRecords: () -> Unit, openEntry: () -> Unit) {
    val context = LocalContext.current
    val session by container.gym.session.collectAsStateWithLifecycle()
    val records by produceState<List<StrengthRecords.Exercise>?>(null, session?.startedAt) {
        value = runCatchingCancellable { StrengthRecords.load(container.db, container.settings.current(), container.today()) }.getOrDefault(emptyList())
    }
    val known by produceState(emptyList<String>()) { value = runCatchingCancellable { container.strengthEntry.knownExercises() }.getOrDefault(emptyList()) }
    // Laissée là un autre jour : sans série, elle n'a rien à garder ; sinon, à enregistrer à sa date ou à supprimer.
    val stale = remember(session?.startedAt) { session?.stale(container.today(), container.clock.millis()) == true }
    val empty = stale && session?.setsDone == 0
    if (empty) LaunchedEffect(Unit) { GymFlow.clear(context, container) }
    val running = session.takeUnless { empty }
    if (running == null) {
        GymStart(container, records, known, onBack, openEntry) { GymFlow.begin(context, container, it) }
        return
    }
    val scope = rememberCoroutineScope()
    val snack = LocalSnack.current
    // Téléphone posé à côté de la barre : l'écran reste allumé tant que la séance est affichée.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // App rouverte après une fermeture : alarme et notification du repos remises en place.
    LaunchedEffect(Unit) { GymFlow.refresh(context, container) }
    val saving by container.gym.saving.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    GymRun(
        session = running,
        clock = container.clock,
        today = container.today(),
        known = known,
        records = records.orEmpty(),
        muted = remember(running.rest) { !NotificationManagerCompat.from(context).areNotificationsEnabled() },
        saving = saving,
        error = error,
        stale = stale,
        onBack = onBack,
        openRecords = openRecords,
        onAct = { change -> GymFlow.act(context, container, change) },
        onStep = { name, kg ->
            GymFlow.act(context, container) { it.step(it.current, kg) }
            // Gardé pour les prochaines séances, dans toutes les séances types.
            scope.launch {
                container.settings.update { s ->
                    val key = StrengthPlan.key(name)
                    s.copy(strengthSteps = if (kg == null) s.strengthSteps - key else s.strengthSteps + (key to kg))
                }
            }
        },
        onDiscard = {
            GymFlow.clear(context, container)
            // Séance oubliée réglée : l'écran propose celle du jour, sans ressortir.
            if (!stale) onBack()
        },
        onSave = {
            error = null
            scope.launch {
                val result = GymFlow.save(context, container)
                if (result is StrengthEntry.Result.Saved) {
                    snack?.show(result.text.lines().first())
                    // Séance oubliée enfin enregistrée : place à celle d'aujourd'hui.
                    if (!stale) onBack()
                } else {
                    error = result.text
                }
            }
        },
    )
}

/** « Dernière fois (18 déc.) : 4 × 5 × 100 kg à RPE 8 » ; une séance plus légère a suivi sans compter : « Séance de référence (9 déc.) : … ». */
internal fun lastLine(sets: List<SetDone>, date: String?, later: Boolean): String =
    (if (later) "Séance de référence" else "Dernière fois") + date?.let { " (${shortDate(it)})" }.orEmpty() + " : ${setsLine(sets)}${rpeRange(sets)}"

/** Barre d'action fixe, sous le pouce, au-dessus du clavier et de la barre de navigation. */
@Composable
internal fun BottomActions(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).imePadding().navigationBarsPadding()
            .padding(horizontal = Space.screen, vertical = Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

/** Séance en cours. Sans dépendance à l'app : tout passe par [onAct]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GymRun(
    session: GymSession,
    clock: Clock,
    today: LocalDate,
    known: List<String>,
    /** Perfs connues : la suite d'un exercice ajouté en cours de séance. */
    records: List<StrengthRecords.Exercise>,
    /** Notifications coupées : la fin du repos ne sonne pas. */
    muted: Boolean,
    saving: Boolean,
    error: String?,
    /** Séance laissée là un autre jour : bilan d'office, elle ne se continue plus. */
    stale: Boolean = false,
    onBack: () -> Unit,
    openRecords: () -> Unit,
    onAct: ((GymSession) -> GymSession) -> Unit,
    /** Pas de charge choisi pour l'exercice affiché ; null : règle de l'app. */
    onStep: (String, Double?) -> Unit = { _, _ -> },
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    var ending by rememberSaveable { mutableStateOf(stale) }
    // Écran rouvert pendant l'enregistrement : le bilan, pas des boutons sans effet.
    val finishing = ending || saving || stale
    var discarding by remember { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var replacing by rememberSaveable { mutableStateOf(false) }
    val exercise = session.exercise
    // Charge et répétitions de la prochaine série, repartant de la proposition à chaque série notée, exercice changé, ou
    // proposition changée (autre pas de charge) ; sinon ce que l'athlète a réglé reste.
    val key = "${session.current}/${exercise?.name}/${exercise?.done?.size}/${exercise?.next?.let { "${it.reps} x ${it.kg}" }}"
    var kg by rememberSaveable(key) { mutableDoubleStateOf(exercise?.next?.kg ?: 0.0) }
    var reps by rememberSaveable(key) { mutableIntStateOf(exercise?.next?.reps ?: DEFAULT_REPS) }
    val list = rememberLazyListState()
    // Le bilan s'ouvre en haut, pas là où l'écran de la séance était défilé.
    val summary = rememberLazyListState()
    // Nouvelle série notée : le minuteur et l'exercice suivant sont en haut.
    LaunchedEffect(session.setsDone, session.current) { list.scrollToItem(0) }

    if (discarding) {
        ConfirmDialog(
            title = "Supprimer cette séance ?",
            text = when (session.setsDone) {
                0 -> "Aucune série n'a été notée."
                1 -> "La série notée sera perdue."
                else -> "Les ${session.setsDone} séries notées seront perdues."
            },
            confirmLabel = "Supprimer",
            onConfirm = onDiscard,
            onDismiss = { discarding = false },
        )
    }
    if (adding) {
        // Suggestions : ceux de la séance n'ont pas à être ajoutés.
        val present = session.exercises.map { StrengthPlan.key(it.name) }
        AddExerciseDialog(known.filter { StrengthPlan.key(it) !in present }, onDismiss = { adding = false }) { name ->
            adding = false
            onAct { it.add(name, records) }
        }
    }

    if (replacing && exercise != null) {
        val present = session.exercises.map { StrengthPlan.key(it.name) }
        AddExerciseDialog(
            known.filter { StrengthPlan.key(it) !in present }, onDismiss = { replacing = false },
            title = "Remplacer ${exercise.name.trim()} aujourd'hui", confirm = "Remplacer",
        ) { name ->
            replacing = false
            onAct { it.replace(it.current, name, records) }
        }
    }

    // Un double appui ne note pas une seconde série, qui pourrait tomber sur l'exercice suivant.
    var loggedAt by remember { mutableLongStateOf(0L) }
    fun log() {
        val now = clock.millis()
        if (abs(now - loggedAt) < DOUBLE_TAP_MS) return
        onAct { it.log(reps, kg, now) }
        // Heure relue une fois la série notée : sur un téléphone lent, le second appui attend la fin du premier.
        loggedAt = clock.millis()
    }

    // Fixés à l'ouverture du bilan : la question d'un exercice reste affichée une fois répondue, pour se corriger.
    val unrated = remember(finishing) { session.unrated() }
    // Une seule lecture de l'heure : la durée du titre et celle du bilan ne se contredisent jamais.
    val minutes = session.minutes(rememberNow(clock, 15_000))
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(if (finishing) "Bilan" else session.title)
                        Text(
                            "${session.progress} · $minutes min" +
                                if (session.date != today.toString()) " · commencée le ${shortDate(session.date)}" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (ending && !saving && !stale) ending = false else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") }
                },
                actions = { if (!finishing) TextButton(onClick = { ending = true }) { Text("Terminer") } },
            )
        },
        bottomBar = {
            BottomActions {
                when {
                    finishing -> {
                        error?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(bottom = Space.xs),
                            )
                        }
                        Button(onClick = onSave, enabled = !saving && session.setsDone > 0, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text(if (saving) "Enregistrement…" else "Enregistrer la séance")
                        }
                    }
                    exercise == null -> Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Ajouter un exercice") }
                    session.complete -> {
                        Button(onClick = { ending = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Voir le bilan") }
                        TextButton(onClick = ::log, modifier = Modifier.heightIn(min = Space.touch)) {
                            Text("Une série de plus : ${StrengthRecords.setLabel(reps, kg)}")
                        }
                    }
                    else -> Button(onClick = ::log, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text("Série faite : ${StrengthRecords.setLabel(reps, kg)}")
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding),
            state = if (finishing) summary else list,
            contentPadding = PaddingValues(Space.screen),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            if (finishing) {
                if (stale) {
                    item {
                        Text(
                            "Séance du ${shortDate(session.date)} jamais enregistrée. Enregistre-la à sa date, ou supprime-la.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = KColors.Attention,
                        )
                    }
                }
                item { SummaryCard(session, minutes, unrated, enabled = !saving, onAct) }
                item { ProgramCard(session, enabled = !saving, onAct) }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (!stale) TextButton(onClick = { ending = false }, enabled = !saving, modifier = Modifier.heightIn(min = Space.touch)) { Text("Continuer la séance") }
                        TextButton(
                            onClick = { discarding = true },
                            enabled = !saving,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.heightIn(min = Space.touch),
                        ) { Text("Supprimer") }
                    }
                }
                return@LazyColumn
            }
            if (session.rest != null || session.lastSet != null) {
                item(key = "rest") { RestCard(session, clock, muted, onAct) }
            }
            if (exercise != null) {
                item(key = "exercise") {
                    CurrentExercise(
                        exercise, kg, reps,
                        planned = session.program?.exercise(exercise.name) != null,
                        onKg = { kg = it }, onReps = { reps = it },
                        onStep = { step -> onStep(exercise.name, step) },
                        onReplace = { replacing = true },
                        onSkip = { onAct { it.close(it.current) } },
                        onRemove = { onAct { it.remove(it.current) } },
                    )
                }
            } else {
                item {
                    Text(
                        "Ajoute ton premier exercice : ses dernières séries et la suite logique s'affichent s'il est déjà connu.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (session.exercises.isNotEmpty()) {
                item(key = "list") {
                    SectionCard(spacing = 0.dp) {
                        SectionTitle("Exercices", Modifier)
                        session.exercises.forEachIndexed { i, e ->
                            if (i > 0) RowDivider()
                            ListRow(
                                title = e.name,
                                caption = when {
                                    e.closed -> if (e.done.isEmpty()) "pas aujourd'hui" else "arrêté là"
                                    i == session.current -> "à l'écran"
                                    else -> null
                                },
                                onClick = { onAct { it.select(i) } },
                                trailing = { ExerciseProgress(e) },
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = Space.touch)) { Text("Ajouter un exercice") }
                            TextButton(onClick = openRecords, modifier = Modifier.heightIn(min = Space.touch)) { Text("Mes records") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExerciseProgress(e: GymExercise) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (e.complete) Icon(Icons.Filled.Check, contentDescription = "Terminé", tint = KColors.Force)
        Text(
            if (e.planned == 0) "${e.done.size} s." else "${e.done.size}/${e.planned}",
            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Repos et dernière série : compte à rebours lisible de loin, RPE en un geste, annulation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RestCard(session: GymSession, clock: Clock, muted: Boolean, onAct: ((GymSession) -> GymSession) -> Unit) {
    SectionCard(spacing = Space.s) {
        session.rest?.let { Countdown(it, clock, muted, onAct) }
        val last = session.lastSet ?: return@SectionCard
        val exercise = session.lastExercise?.let { session.exercises[it] }
        BlockLabel("Dernière série : ${exercise?.name.orEmpty()}, ${StrengthRecords.setLabel(last.reps, last.kg)}")
        session.freshRecord()?.let {
            Text("Record battu ! $it", style = MaterialTheme.typography.titleSmall, color = KColors.Force, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            RPE_VALUES.forEach { v ->
                FilterChip(
                    selected = last.rpe == v,
                    onClick = { onAct { it.rate(if (last.rpe == v) null else v) } },
                    label = { Text(StrengthEntry.rpeText(v)) },
                    modifier = Modifier.heightIn(min = Space.touch).semantics { contentDescription = "RPE ${StrengthEntry.rpeText(v)}" },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Exercice fini sans RPE : la prochaine charge ne montera pas sans lui.
            val decisive = exercise != null && exercise.complete && session.lastExercise in session.unrated()
            Text(
                (if (decisive) "Exercice terminé : ce RPE décide de ta prochaine charge. " else "RPE : ") + "10 = plus aucune répétition possible, 8 = deux en réserve.",
                style = MaterialTheme.typography.bodySmall,
                color = if (decisive) KColors.Attention else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onAct { it.undo() } }, modifier = Modifier.heightIn(min = Space.touch)) { Text("Annuler la série") }
        }
    }
}

@Composable
private fun Countdown(rest: GymRest, clock: Clock, muted: Boolean, onAct: ((GymSession) -> GymSession) -> Unit) {
    val now = rememberNow(clock, 250)
    val left = rest.endsAt - now
    val total = (rest.endsAt - rest.startedAt).coerceAtLeast(1)
    val over = left <= 0
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                if (over) "Repos terminé" else "Repos",
                style = MaterialTheme.typography.titleMedium,
                color = if (over) KColors.Force else MaterialTheme.colorScheme.onSurfaceVariant,
                // Annoncé une fois par TalkBack, pas à chaque seconde.
                modifier = if (over) Modifier.semantics { liveRegion = LiveRegionMode.Assertive } else Modifier,
            )
            Text(if (over) "+${clockText(-left)}" else clockText(left), style = HeroNumberStyle.copy(fontSize = 64.sp, lineHeight = 72.sp))
        }
        TextButton(onClick = { onAct { it.skipRest() } }, modifier = Modifier.heightIn(min = Space.touch)) { Text(if (over) "Fermer" else "Passer") }
    }
    LinearProgressIndicator(
        progress = { (left.toFloat() / total).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
        color = KColors.Force,
        trackColor = KColors.Force.copy(alpha = 0.16f),
        drawStopIndicator = {},
    )
    if (!over) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            OutlinedButton(onClick = { onAct { it.adjustRest(-REST_STEP) } }, modifier = Modifier.heightIn(min = Space.touch)) { Text("−30 s") }
            OutlinedButton(onClick = { onAct { it.adjustRest(REST_STEP) } }, modifier = Modifier.heightIn(min = Space.touch)) { Text("+30 s") }
        }
    }
    if (muted) {
        Text(
            "Notifications coupées pour KINÉTIQ : la fin du repos ne sonnera pas.",
            style = MaterialTheme.typography.bodySmall,
            color = KColors.Attention,
        )
    }
}

/** Exercice à l'écran : série en cours, dernière fois, échauffement, puis charge et répétitions à régler. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentExercise(
    e: GymExercise,
    kg: Double,
    reps: Int,
    /** Exercice de la séance type : sauté pour aujourd'hui, pas retiré. */
    planned: Boolean,
    onKg: (Double) -> Unit,
    onReps: (Int) -> Unit,
    onStep: (Double?) -> Unit,
    onReplace: () -> Unit,
    onSkip: () -> Unit,
    onRemove: () -> Unit,
) {
    var stepping by rememberSaveable { mutableStateOf(false) }
    if (stepping) {
        StepDialog(e, onDismiss = { stepping = false }) { step ->
            stepping = false
            onStep(step)
        }
    }
    var typing by rememberSaveable { mutableStateOf<TypedField?>(null) }
    typing?.let { field ->
        TypeSetDialog(kg, reps, field, onDismiss = { typing = null }) { k, r ->
            typing = null
            onKg(k)
            onReps(r)
        }
    }
    SectionCard(spacing = Space.s) {
        Text(e.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        val rank = e.done.size + 1
        Text(
            when {
                e.planned == 0 -> "Série $rank"
                rank <= e.planned -> "Série $rank sur ${e.planned}"
                else -> "Série $rank, en plus des ${e.planned} prévues"
            },
            style = MaterialTheme.typography.titleMedium,
            color = KColors.Force,
        )
        if (e.last.isNotEmpty()) {
            Text(
                lastLine(e.last, e.lastDate, e.later),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        e.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = KColors.Attention) }
        if (e.done.isEmpty() && e.warmup.isNotEmpty()) {
            Text(warmupLine(e.warmup), style = MaterialTheme.typography.bodyMedium)
        }
        Stepper(
            label = "kg",
            value = if (kg > 0) kgLabel(kg) else "Poids du corps",
            small = kg <= 0,
            less = if (kg > 0) "Moins ${kgLabel(kg - nudged(kg, false, e.step, e.stepBase))} kg" else "Moins de charge",
            more = "Plus ${kgLabel(nudged(kg, true, e.step, e.stepBase) - kg)} kg",
            canLess = kg > 0,
            onLess = { onKg(nudged(kg, false, e.step, e.stepBase)) },
            onMore = { onKg(nudged(kg, true, e.step, e.stepBase)) },
            onType = { typing = TypedField.KG },
        )
        Stepper(
            label = if (reps > 1) "répétitions" else "répétition",
            value = "$reps",
            less = "Une répétition de moins",
            more = "Une répétition de plus",
            canLess = reps > 1,
            onLess = { onReps((reps - 1).coerceAtLeast(1)) },
            onMore = { onReps((reps + 1).coerceAtMost(100)) },
            onType = { typing = TypedField.REPS },
        )
        if (Muscles.barbell(e.name)) platesLine(kg)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            TextButton(onClick = onReplace, modifier = Modifier.heightIn(min = Space.touch)) { Text("Remplacer") }
            if (!e.closed) {
                when {
                    e.done.isNotEmpty() -> if (!e.complete) TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = Space.touch)) { Text("Arrêter là") }
                    planned -> TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = Space.touch)) { Text("Sauter aujourd'hui") }
                    else -> TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = Space.touch)) { Text("Retirer cet exercice") }
                }
            }
            TextButton(onClick = { stepping = true }, modifier = Modifier.heightIn(min = Space.touch)) {
                Text("Par pas de ${kgLabel(e.step ?: kgStep(kg, up = true))} kg")
            }
        }
    }
}

/** Charge déjà faite sur l'appareil, d'où se comptent les pas ; null pour un exercice nouveau. */
private val GymExercise.stepBase: Double? get() = last.maxOfOrNull { it.kg }?.takeIf { it > 0 }

/** Écarts courants entre deux charges : disques, haltères, piles de machine. */
private val STEPS = listOf(1.0, 1.25, 2.0, 2.5, 5.0, 10.0)

/** Pas de charge de l'exercice, selon le matériel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepDialog(e: GymExercise, onDismiss: () -> Unit, onPick: (Double?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pas de charge : ${e.name.trim()}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text("L'écart entre deux charges de ton matériel, par exemple 5 kg sur une machine. Les boutons − et + le suivent, et la progression aussi, gardé pour les prochaines fois.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    FilterChip(selected = e.step == null, onClick = { onPick(null) }, label = { Text("Règle de l'app") }, modifier = Modifier.heightIn(min = Space.touch))
                    STEPS.forEach { s ->
                        FilterChip(selected = e.step == s, onClick = { onPick(s) }, label = { Text("${kgLabel(s)} kg") }, modifier = Modifier.heightIn(min = Space.touch))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
    )
}

/** « Échauffement : 6 rép. à 40 kg, puis 6 à 82,5 kg ». */
internal fun warmupLine(sets: List<SetDone>): String =
    "Échauffement : " + sets.mapIndexed { i, s -> "${s.reps}${if (i == 0) " rép." else ""} à ${kgLabel(s.kg)} kg" }.joinToString(", puis ")

/** « Barre de 20 kg : 20 + 20 + 1,25 kg de chaque côté » ; null hors d'une barre chargeable. */
internal fun platesLine(kg: Double): String? {
    val plates = StrengthPlan.plates(kg) ?: return null
    if (plates.isEmpty()) return "Barre de ${kgLabel(StrengthPlan.BAR_KG)} kg à vide"
    return "Barre de ${kgLabel(StrengthPlan.BAR_KG)} kg : ${plates.joinToString(" + ") { kgLabel(it) }} kg de chaque côté"
}

/** Réglage à deux gros boutons, utilisable avec des mains fatiguées ; un appui sur la valeur ouvre la saisie au clavier. */
@Composable
private fun Stepper(
    label: String,
    value: String,
    less: String,
    more: String,
    onLess: () -> Unit,
    onMore: () -> Unit,
    onType: () -> Unit,
    small: Boolean = false,
    /** Faux : déjà au plus bas. */
    canLess: Boolean = true,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Boutons neutres : l'accent reste au seul bouton « Série faite ».
        val colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface)
        FilledIconButton(onClick = onLess, enabled = canLess, modifier = Modifier.size(56.dp), colors = colors) { Icon(Icons.Filled.Remove, contentDescription = less) }
        Column(
            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Saisir au clavier", onClick = onType).heightIn(min = Space.touch),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, style = if (small) MaterialTheme.typography.titleLarge else HeroNumberStyle, textAlign = TextAlign.Center)
            if (!small) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FilledIconButton(onClick = onMore, modifier = Modifier.size(56.dp), colors = colors) { Icon(Icons.Filled.Add, contentDescription = more) }
    }
}

/** Charge saisie : virgule ou point, vide pour le poids du corps ; null si elle est impossible. */
internal fun typedKg(text: String): Double? =
    if (text.isBlank()) 0.0 else text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..MAX_KG }

internal fun typedReps(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..100 }

/** Valeur touchée, donc champ où la saisie commence. */
private enum class TypedField { KG, REPS }

/** Texte déjà sélectionné : la première touche le remplace, sans rien effacer d'abord. */
private fun selected(text: String) = TextFieldValue(text, TextRange(0, text.length))

@Composable
private fun TypeSetDialog(kg: Double, reps: Int, first: TypedField, onDismiss: () -> Unit, onDone: (Double, Int) -> Unit) {
    var kgText by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(selected(if (kg > 0) kgLabel(kg) else "")) }
    var repsText by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(selected("$reps")) }
    val typedKg = typedKg(kgText.text)
    val typedReps = typedReps(repsText.text)
    val done = { if (typedKg != null && typedReps != null) onDone(typedKg, typedReps) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Série") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(
                    kgText, { kgText = it },
                    label = { Text("Charge (kg)") },
                    supportingText = { Text(if (typedKg == null) "De 0 à 500 kg." else "Vide : poids du corps.") },
                    isError = typedKg == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                    modifier = if (first == TypedField.KG) Modifier.focusRequester(focus) else Modifier,
                )
                OutlinedTextField(
                    repsText, { repsText = it },
                    label = { Text("Répétitions") },
                    supportingText = { if (typedReps == null) Text("De 1 à 100.") },
                    isError = typedReps == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { done() }),
                    modifier = if (first == TypedField.REPS) Modifier.focusRequester(focus) else Modifier,
                )
            }
        },
        confirmButton = { TextButton(enabled = typedKg != null && typedReps != null, onClick = done) { Text("Valider") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddExerciseDialog(
    known: List<String>,
    onDismiss: () -> Unit,
    title: String = "Ajouter un exercice",
    confirm: String = "Ajouter",
    onAdd: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val shown = remember(name, known) { if (name.isBlank()) known.take(6) else exerciseSuggestions(name, known) }
    val add = { if (name.isNotBlank()) onAdd(name.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(
                    name, { name = it },
                    label = { Text("Exercice") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    shown.forEach { FilterChip(selected = false, onClick = { onAdd(it) }, label = { Text(it) }, modifier = Modifier.heightIn(min = Space.touch)) }
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = add) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Séance suivie et ce qu'elle en change : rien sans un interrupteur activé par l'athlète. */
@Composable
private fun ProgramCard(session: GymSession, enabled: Boolean, onAct: ((GymSession) -> GymSession) -> Unit) {
    val stored = session.program?.let { it.id != 0L } == true
    val changes = session.changes()
    if (session.setsDone == 0 || (stored && changes.isEmpty())) return
    SectionCard(spacing = Space.xs) {
        SectionTitle("Séance type")
        if (!stored) {
            SwitchRow(
                "Garder comme séance type", session.keep, { on -> onAct { it.copy(keep = on) } },
                caption = "Proposée les prochaines fois, avec ses exercices et leurs séries.", enabled = enabled,
            )
        }
        if (stored || session.keep) {
            changes.forEachIndexed { i, c ->
                if (i > 0 || !stored) RowDivider()
                SwitchRow(c.label, c.key in session.accepted, { on -> onAct { it.accept(c.key, on) } }, caption = c.caption, enabled = enabled)
            }
            if (changes.isNotEmpty()) {
                Text(
                    "Sans rien activer, « ${session.program?.title.orEmpty()} » reste comme avant.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** [unrated] : exercices dont le RPE manquait à l'ouverture du bilan, demandé ici en un geste. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryCard(session: GymSession, minutes: Int, unrated: List<Int>, enabled: Boolean, onAct: ((GymSession) -> GymSession) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
        TileRow {
            StatTile("Durée", "$minutes min", Modifier.weight(1f).fillMaxHeight())
            StatTile("Séries", "${session.setsDone}", Modifier.weight(1f).fillMaxHeight(), color = KColors.Force, caption = "sur ${session.setsPlanned}")
            StatTile("Tonnage", StrengthParser.tonnageLabel(session.tonnageKg), Modifier.weight(1f).fillMaxHeight(), color = KColors.Force)
        }
        val records = session.records()
        if (records.isNotEmpty()) {
            SectionCard {
                SectionTitle("Records battus", color = KColors.Force)
                records.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        SectionCard(spacing = Space.s) {
            session.exercises.forEachIndexed { i, e ->
                if (i > 0) RowDivider()
                Column {
                    Text(e.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (e.done.isEmpty()) "Pas fait" else setsLine(e.done) + rpeRange(e.done),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (e.done.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    val hardest = StrengthRecords.work(e.done).lastOrNull()?.let { e.done[it] }
                    if (i in unrated && hardest != null) {
                        // Grisé une fois répondu, jamais retiré : les choix ne bougent pas sous le doigt.
                        Text(
                            "RPE de ta série la plus dure : il décide de ta prochaine charge.", style = MaterialTheme.typography.bodySmall,
                            color = if (hardest.rpe == null) KColors.Attention else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                            RPE_VALUES.forEach { v ->
                                FilterChip(
                                    selected = hardest.rpe == v,
                                    onClick = { onAct { it.rateWork(i, if (hardest.rpe == v) null else v) } },
                                    enabled = enabled,
                                    label = { Text(StrengthEntry.rpeText(v)) },
                                    modifier = Modifier.heightIn(min = Space.touch).semantics { contentDescription = "RPE ${StrengthEntry.rpeText(v)}, ${e.name.trim()}" },
                                )
                            }
                        }
                    }
                }
            }
        }
        Text(
            "Seules les séries faites sont enregistrées, dans l'app. Si ta montre a aussi suivi la séance, elles lui seront rattachées à son arrivée.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Heure de l'app, relue toutes les [everyMs] tant que l'écran est affiché. */
@Composable
private fun rememberNow(clock: Clock, everyMs: Long): Long {
    var now by remember { mutableLongStateOf(clock.millis()) }
    LaunchedEffect(clock, everyMs) {
        while (true) {
            now = clock.millis()
            delay(everyMs)
        }
    }
    return now
}

/** Répétitions affichées au départ pour un exercice jamais fait : un point de départ du réglage, pas un conseil. */
private const val DEFAULT_REPS = 8

/** Deux appuis plus rapprochés : le même geste, pas deux séries. */
private const val DOUBLE_TAP_MS = 1_000L
private const val REST_STEP = 30
private const val MAX_KG = 500.0
