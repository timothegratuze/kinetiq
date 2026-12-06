package com.timot.coroscoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.timot.coroscoach.agent.Backyard
import com.timot.coroscoach.agent.GoalSuggestion
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.chartColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal val SPORT_LABELS = linkedMapOf(
    RaceHistory.SPORT_RUN to "Route",
    RaceHistory.SPORT_TRAIL to "Trail",
    RaceHistory.SPORT_TRIATHLON to "Triathlon",
    RaceHistory.SPORT_BACKYARD to "Backyard",
)

internal val PRIORITY_NAMES = linkedMapOf(
    RacePriority.A to "objectif",
    RacePriority.B to "préparation",
    RacePriority.C to "sortie",
)

/** A orange, B cyan, C vert : couleurs de la palette du Suivi, distinctes en vision des couleurs atypique. */
internal fun priorityColor(priority: String, colors: ChartColors): Color = when (priority) {
    RacePriority.A -> colors.series[1]
    RacePriority.C -> colors.series[2]
    else -> colors.series[0]
}

/** Badge de priorité (lettre sur pastille colorée : la couleur n'est jamais seule à porter l'information). */
@Composable
internal fun PriorityBadge(priority: String, colors: ChartColors = chartColors(), size: Int = 28) {
    Box(
        Modifier.size(size.dp).background(priorityColor(priority, colors), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // Lettre sombre : le blanc ne contrastait pas assez sur les pastilles claires.
        Text(priority, color = MaterialTheme.colorScheme.surface, fontWeight = FontWeight.Bold, fontSize = (size / 2).sp)
    }
}

/** Badge de priorité qui se change d'un toucher (A, B ou C). */
@Composable
internal fun PriorityPicker(priority: String, colors: ChartColors, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // Zone de 48 dp, annoncée comme un bouton avec la priorité courante.
        Box(
            Modifier.size(48.dp)
                .semantics(mergeDescendants = true) { contentDescription = "Priorité $priority, modifier" }
                .clickable(role = Role.Button, onClickLabel = "Changer la priorité") { open = true },
            contentAlignment = Alignment.Center,
        ) { PriorityBadge(priority, colors, size = 34) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            PRIORITY_NAMES.forEach { (p, name) ->
                DropdownMenuItem(
                    leadingIcon = { PriorityBadge(p, colors, size = 22) },
                    text = { Text("$p · $name") },
                    onClick = { open = false; onPick(p) },
                )
            }
        }
    }
}


/** Distances de route proposées d'un toucher (le champ reste libre pour une autre distance). */
private val ROAD_DISTANCES = listOf("5 km" to 5.0, "10 km" to 10.0, "15 km" to 15.0, "20 km" to 20.0, "Semi" to 21.0975, "Marathon" to 42.195)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoadDistanceChips(distance: String, onPick: (String) -> Unit) {
    val km = distance.replace(',', '.').toDoubleOrNull()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ROAD_DISTANCES.forEach { (label, value) ->
            FilterChip(
                selected = km != null && abs(km - value) < 0.05,
                onClick = { onPick(value.toString().removeSuffix(".0")) },
                label = { Text(label) },
            )
        }
    }
}

/**
 * Saisie ou correction d'une course, en plein écran (le clavier ne cache aucun champ), Enregistrer en haut.
 * [upcoming] : course à venir (date à partir d'aujourd'hui, objectif) ; sinon résultat passé (temps officiel, temps
 * intermédiaires d'un triathlon).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RaceEditor(initial: RaceEntity, today: LocalDate, upcoming: Boolean, onCancel: () -> Unit, onSave: (RaceEntity) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var date by remember { mutableStateOf(initial.date) }
    var sport by remember {
        mutableStateOf(
            if (Backyard.isBackyard(initial)) RaceHistory.SPORT_BACKYARD else when (RaceHistory.kind(initial)) {
                RaceHistory.Kind.TRIATHLON -> RaceHistory.SPORT_TRIATHLON
                RaceHistory.Kind.TRAIL -> RaceHistory.SPORT_TRAIL
                RaceHistory.Kind.ROAD -> RaceHistory.SPORT_RUN
                // Autre sport (vélo…) : gardé tel quel, sans puce cochée.
                RaceHistory.Kind.OTHER -> initial.sport
            },
        )
    }
    var priority by remember { mutableStateOf(initial.priority) }
    var distance by remember { mutableStateOf(RaceHistory.km(initial)?.toString()?.removeSuffix(".0").orEmpty()) }
    var loops by remember { mutableStateOf(Backyard.plan(initial)?.loops?.toString().orEmpty()) }
    var gain by remember { mutableStateOf(initial.elevationGainM?.toString().orEmpty()) }
    var format by remember { mutableStateOf(RaceHistory.TriFormat.of(initial.triFormat)) }
    var goal by remember { mutableStateOf(initial.goal) }
    var official by remember { mutableStateOf(RaceHistory.field(initial.officialSeconds)) }
    var swim by remember { mutableStateOf(RaceHistory.field(initial.swimSeconds)) }
    var t1 by remember { mutableStateOf(RaceHistory.field(initial.t1Seconds)) }
    var bike by remember { mutableStateOf(RaceHistory.field(initial.bikeSeconds)) }
    var t2 by remember { mutableStateOf(RaceHistory.field(initial.t2Seconds)) }
    var run by remember { mutableStateOf(RaceHistory.field(initial.runSeconds)) }
    var notes by remember { mutableStateOf(initial.notes) }
    var saving by remember { mutableStateOf(false) }

    val triathlon = sport == RaceHistory.SPORT_TRIATHLON
    val trail = sport == RaceHistory.SPORT_TRAIL
    val backyard = sport == RaceHistory.SPORT_BACKYARD
    val parsedDate = runCatching { LocalDate.parse(date) }.getOrNull()
    val dateValid = parsedDate != null && if (upcoming) !parsedDate.isBefore(today) else !parsedDate.isAfter(today)
    // Backyard : l'objectif en boucles fait la distance (boucles × 6,706 km).
    val loopCount = loops.trim().toIntOrNull()?.takeIf { it in 1..200 }
    val km = when {
        triathlon -> null
        backyard -> loopCount?.let(Backyard::km)
        else -> distance.replace(',', '.').toDoubleOrNull() ?: RaceDetector.distance(name)
    }
    val distanceInvalid = if (backyard) loops.isNotBlank() && loopCount == null else !triathlon && distance.isNotBlank() && distance.replace(',', '.').toDoubleOrNull() == null
    val gainM = RaceHistory.parseGain(gain)
    val gainValid = !trail || gain.isBlank() || gainM != null
    // Distance qui départage h:mm et mm:ss : format du triathlon, km-effort d'un trail.
    val parsingKm = when {
        triathlon -> format?.totalKm
        trail && km != null && gainM != null -> km + gainM / 100.0
        else -> km
    }
    val officialSeconds = if (upcoming) null else RaceHistory.parseTime(official, parsingKm, if (triathlon) RaceHistory.Leg.TRIATHLON else RaceHistory.Leg.RUN)
    fun split(text: String, km: Double?, leg: RaceHistory.Leg) = RaceHistory.parseTime(text, km, leg)
    val splits = listOf(
        Triple("Nage", swim, split(swim, format?.swimKm, RaceHistory.Leg.SWIM)),
        Triple("T1", t1, split(t1, null, RaceHistory.Leg.TRANSITION)),
        Triple("Vélo", bike, split(bike, format?.bikeKm, RaceHistory.Leg.BIKE)),
        Triple("T2", t2, split(t2, null, RaceHistory.Leg.TRANSITION)),
        Triple("Course", run, split(run, format?.runKm, RaceHistory.Leg.RUN)),
    )
    // Temps lu affiché sous le champ (« 1:36 » d'un semi devient 1:36:00), et celui de la montre pour comparer.
    val officialHint = listOfNotNull(
        officialSeconds?.takeIf { official.isNotBlank() }?.let { "Lu : ${RaceResults.format(it)}" },
        initial.resultSeconds?.let { "montre : ${RaceResults.format(it)}" },
    ).joinToString(" · ").ifEmpty { null }
    val timesValid = upcoming || (official.isBlank() || officialSeconds != null) &&
        (!triathlon || splits.all { (_, text, seconds) -> text.isBlank() || seconds != null })
    val goalValid = !upcoming || goal.isBlank() || GoalSuggestion.isValidGoal(goal, backyard)
    val valid = name.isNotBlank() && dateValid && timesValid && gainValid && goalValid && !saving
    // Fermeture (croix, retour, geste) avec une saisie modifiée : confirmation avant de tout perdre.
    val fields = listOf(name, date, sport, priority, distance, loops, gain, format, goal, official, swim, t1, bike, t2, run, notes)
    val initialFields = remember { fields }
    val close = rememberDiscardGuard(fields != initialFields && !saving, onCancel)

    fun save() {
        saving = true
        onSave(
            initial.copy(
                name = name.trim(),
                date = date,
                sport = sport,
                priority = priority,
                distanceKm = if (triathlon) null else km,
                elevationGainM = if (trail) gainM ?: RaceDetector.elevationGain(name) else null,
                triFormat = if (triathlon) format?.key else null,
                goal = if (upcoming) goal.trim() else initial.goal,
                officialSeconds = if (upcoming) initial.officialSeconds else officialSeconds,
                swimSeconds = if (triathlon && !upcoming) splits[0].third else initial.swimSeconds.takeIf { triathlon },
                t1Seconds = if (triathlon && !upcoming) splits[1].third else initial.t1Seconds.takeIf { triathlon },
                bikeSeconds = if (triathlon && !upcoming) splits[2].third else initial.bikeSeconds.takeIf { triathlon },
                t2Seconds = if (triathlon && !upcoming) splits[3].third else initial.t2Seconds.takeIf { triathlon },
                runSeconds = if (triathlon && !upcoming) splits[4].third else initial.runSeconds.takeIf { triathlon },
                notes = notes.trim(),
            ),
        )
    }

    val title = when {
        initial.id != 0L -> if (upcoming) "Modifier la course" else "Modifier le résultat"
        upcoming -> "Nouvelle course"
        else -> "Nouveau résultat"
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            modifier = Modifier.safeDrawingPadding(),
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = close) { Icon(Icons.Filled.Close, contentDescription = "Annuler") } },
                    title = { Text(title) },
                    actions = { TextButton(onClick = ::save, enabled = valid) { Text("Enregistrer") } },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nom") }, modifier = Modifier.fillMaxWidth())
                DateField(
                    iso = date,
                    onIso = { date = it },
                    label = "Date",
                    isError = !dateValid,
                    supportingText = if (!dateValid) {
                        {
                            Text(
                                when {
                                    parsedDate == null -> "Date illisible : choisis-la dans le calendrier."
                                    upcoming -> "Date hors plage : une course à venir est à partir d'aujourd'hui (une course passée va dans Passées)."
                                    else -> "Date hors plage : un résultat est au plus tard aujourd'hui (une course à venir va dans À venir)."
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
                Text("Type", style = MaterialTheme.typography.labelLarge)
                val pickSport: (String) -> Unit = { picked ->
                    // La distance suit le changement de type : km vers boucles pour un backyard, et retour.
                    if (picked == RaceHistory.SPORT_BACKYARD && loops.isBlank()) {
                        distance.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { loops = Backyard.loops(it).toString() }
                    } else if (sport == RaceHistory.SPORT_BACKYARD && picked != sport && loopCount != null) {
                        distance = String.format(Locale.US, "%.1f", Backyard.km(loopCount))
                    }
                    sport = picked
                }
                // Deux puces par ligne : à quatre de front, « Triathlon » et « Backyard » se coupaient au milieu du mot.
                SPORT_LABELS.map { (value, label) -> value to label }.chunked(2).forEach { row -> ChoiceChips(row, sport, pickSport) }
                Text("Priorité", style = MaterialTheme.typography.labelLarge)
                // Lettre seule dans la puce (un tiers de l'écran) : le sens de chaque priorité est dans la ligne dessous.
                ChoiceChips(PRIORITY_NAMES.map { (value, _) -> value to value }, priority, { priority = it })
                Text(
                    "A : objectif · B : préparation · C : sortie, sans briefing",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (triathlon) {
                    Text("Format", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RaceHistory.TriFormat.entries.forEach { f -> FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.label) }) }
                    }
                } else if (backyard) {
                    Text(if (upcoming) "Objectif" else "Résultat", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = loops,
                        onValueChange = { loops = it },
                        label = { Text(if (upcoming) "Boucles visées" else "Boucles bouclées") },
                        isError = distanceInvalid,
                        supportingText = {
                            Text(
                                when {
                                    distanceInvalid -> "Nombre de boucles non reconnu : saisis un entier (ex. 15)."
                                    loopCount != null -> "${Backyard.label(Backyard.Plan(loopCount))} en $loopCount h, une boucle de 6,706 km par heure"
                                    else -> "Une boucle de 6,706 km par heure : 15 boucles font 100 km"
                                },
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("Distance", style = MaterialTheme.typography.labelLarge)
                    if (sport == RaceHistory.SPORT_RUN) RoadDistanceChips(distance) { distance = it }
                    OutlinedTextField(
                        value = distance,
                        onValueChange = { distance = it },
                        label = { Text("Distance (km)") },
                        isError = distanceInvalid,
                        supportingText = if (distanceInvalid) { { Text("Distance non reconnue : saisis un nombre de km (ex. 10 ou 21,1).") } } else null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (trail) {
                    OutlinedTextField(
                        value = gain,
                        onValueChange = { gain = it },
                        label = { Text("D+ (m)") },
                        isError = !gainValid,
                        supportingText = {
                            Text(if (!gainValid) "D+ non reconnu : saisis un nombre de mètres (ex. 850)." else if (km != null && gainM != null) "${(km + gainM / 100.0).roundToInt()} km-effort (km + D+/100)" else "Pour l'allure au km-effort et les équivalences")
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (upcoming) {
                    OutlinedTextField(
                        value = goal,
                        onValueChange = { goal = it },
                        label = { Text(if (backyard) "Précision sur l'objectif (facultatif)" else "Objectif (ex. 40:00, 1:31:30 ou « finir »)") },
                        isError = !goalValid,
                        supportingText = if (!goalValid) { { Text("Objectif non reconnu : écris un temps (40:00, 1:31:30) ou « finir ».") } } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = official,
                        onValueChange = { official = it },
                        label = { Text("Temps officiel (h:mm:ss ou mm:ss)") },
                        isError = official.isNotBlank() && officialSeconds == null,
                        supportingText = when {
                            official.isNotBlank() && officialSeconds == null -> { { Text("Temps non reconnu : h:mm:ss ou mm:ss (ex. 1:36:20 ou 42:10).") } }
                            officialHint != null -> { { Text(officialHint) } }
                            else -> null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (triathlon) {
                        Text("Temps intermédiaires (facultatifs)", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val setters = listOf<(String) -> Unit>({ swim = it }, { t1 = it }, { bike = it }, { t2 = it }, { run = it })
                            splits.forEachIndexed { i, (label, text, seconds) ->
                                OutlinedTextField(
                                    value = text,
                                    onValueChange = setters[i],
                                    label = { Text(label) },
                                    isError = text.isNotBlank() && seconds == null,
                                    supportingText = if (text.isNotBlank() && seconds == null) { { Text("Format non reconnu") } } else null,
                                    singleLine = true,
                                    modifier = Modifier.width(140.dp),
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(if (upcoming) "Notes (parcours, D+, heure de départ)" else "Notes (parcours, place, conditions)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = ::save, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("Enregistrer") }
            }
        }
    }
}
