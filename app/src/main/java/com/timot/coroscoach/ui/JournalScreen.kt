package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import com.timot.coroscoach.data.WellnessWrites
import com.timot.coroscoach.data.db.Caffeine
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.data.TodayReadings
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.CheckInDecision
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.widget.WidgetUpdater
import com.timot.coroscoach.work.CheckInFlow
import com.timot.coroscoach.work.WorkScheduler
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Journal de forme : ressenti du jour (alimente le check-in et le contexte du coach) + historique. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun JournalScreen(container: AppContainer, onBack: () -> Unit, openChat: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = rememberToday().toString()
    val check by remember(today) { container.db.dailyChecks().observe(today) }.collectAsStateWithLifecycle(null)
    val stored by remember(today) { container.db.wellness().observe(today) }.collectAsStateWithLifecycle(null)
    val history by remember(14) { container.db.wellness().observeRecent(14) }.collectAsStateWithLifecycle(emptyList())
    // Récupération la plus récente (relue dans la journée), plutôt que celle du check-in du matin.
    val recovery by container.readings.recovery.collectAsStateWithLifecycle()
    val latestRecovery = recovery?.takeIf { it.on(java.time.LocalDate.parse(today)) }

    // Saisie gardée à la rotation et au retour de l'arrière-plan.
    var feeling by rememberSaveable { mutableStateOf<String?>(null) }
    var fatigue by rememberSaveable { mutableStateOf<Int?>(null) }
    var soreness by rememberSaveable { mutableStateOf<Int?>(null) }
    var stress by rememberSaveable { mutableStateOf<Int?>(null) }
    var pain by rememberSaveable { mutableStateOf(false) }
    var painNote by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    // Habitudes d'hier soir (constats de Suivi → Récup).
    var habitsLogged by rememberSaveable { mutableStateOf(false) }
    var caffeine by rememberSaveable { mutableStateOf(listOf<String>()) }
    var caffeineHour by rememberSaveable { mutableStateOf<Int?>(null) }
    var lateMeal by rememberSaveable { mutableStateOf(false) }
    var lateScreens by rememberSaveable { mutableStateOf(false) }
    var alcohol by rememberSaveable { mutableStateOf<Int?>(null) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // Journal tel qu'affiché à l'ouverture : seules les valeurs changées à l'écran seront écrites (WellnessWrites).
    var base by remember { mutableStateOf<WellnessEntity?>(null) }
    var baseRead by remember { mutableStateOf(false) }
    val snack = LocalSnack.current

    // Lecture unique à l'ouverture : un ressenti arrivé ensuite par la notification n'efface pas une saisie en cours.
    LaunchedEffect(today) {
        val first = container.db.wellness().get(today)
        // Après une rotation, la saisie gardée prime : seule la base de comparaison est relue.
        if (!loaded) first?.let {
            feeling = it.feeling
            fatigue = it.fatigue
            soreness = it.soreness
            stress = it.stress
            pain = it.pain
            painNote = it.painNote
            note = it.note
            habitsLogged = it.habitsLogged
            caffeine = it.caffeineSources.split(',').filter { s -> s.isNotBlank() }
            caffeineHour = it.caffeineLastHour
            lateMeal = it.lateMeal
            lateScreens = it.lateScreens
            alcohol = it.alcoholDrinks
        }
        base = first
        baseRead = true
        loaded = true
    }
    // Ressenti donné entre-temps par la notification : affiché s'il n'a pas été changé à l'écran.
    LaunchedEffect(stored) {
        val latest = stored ?: return@LaunchedEffect
        if (loaded && latest.feeling != base?.feeling && feeling == base?.feeling) {
            feeling = latest.feeling
            base = (base ?: WellnessEntity(date = today)).copy(feeling = latest.feeling)
        }
    }

    fun entry() = WellnessEntity(
        date = today,
        feeling = feeling,
        fatigue = fatigue,
        soreness = soreness,
        stress = stress,
        pain = pain,
        painNote = painNote.trim(),
        note = note.trim(),
        habitsLogged = habitsLogged,
        caffeineSources = caffeine.joinToString(","),
        caffeineLastHour = caffeineHour.takeIf { caffeine.isNotEmpty() },
        lateMeal = lateMeal,
        lateScreens = lateScreens,
        alcoholDrinks = alcohol,
    )
    val dirty = baseRead && JournalDraft.changed(base, entry())
    val back = rememberDiscardGuard(dirty && !saving, onBack)

    fun save() {
        if (saving) return
        // Rien de changé : simple retour, sans écriture ni nouvelle décision du check-in.
        if (baseRead && !dirty) {
            onBack()
            return
        }
        saving = true
        scope.launch {
            // Seuls les champs changés à l'écran sont écrits : un ressenti donné par la notification reste.
            base = WellnessWrites.saveJournal(container.db, base, entry())
            runCatchingCancellable { WidgetUpdater.redraw(context) }
            // Check-in du jour déjà lancé : on (ré)évalue la décision avec ce ressenti ; sinon il part
            // maintenant (« Mon check-in » de l'accueil), sauf si le check-in du matin est coupé.
            val analysis = if (container.db.dailyChecks().get(today) != null) {
                CheckInFlow.enqueueDecision(context, today)
                true
            } else if (container.settings.current().checkInEnabled) {
                WorkScheduler.runNow(context, AgentMode.CHECKIN, anyTime = false)
                true
            } else {
                false
            }
            // Retour d'où l'on vient : l'accueil montre ensuite l'analyse en cours, puis « Voir l'analyse ».
            snack?.show(if (analysis) "Ressenti enregistré, check-in en cours" else "Ressenti enregistré")
            onBack()
        }
    }

    // Réglage du check-in du matin : décide si « Enregistrer » lance une analyse (voir save()).
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    // Mêmes cas que save() : rien d'écrit si rien n'a changé ; sinon le check-in repart (relancé, ou actif au réglage).
    val launchesCheckIn = (!baseRead || dirty) && (check != null || settings?.checkInEnabled == true)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Journal de forme") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
        // Bouton toujours visible : pas besoin de faire défiler les habitudes pour enregistrer.
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.imePadding()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Button(enabled = !saving, modifier = Modifier.fillMaxWidth(), onClick = ::save) { Text("Enregistrer") }
                    if (launchesCheckIn) {
                        Text("Enregistrer lance le check-in du jour", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            check?.let { item { DailyCheckCard(it, openChat, latestRecovery = latestRecovery) } }

            // Bloc de tête : la question du moment (le statut, rarement utile, vient après la saisie).
            item {
                SectionCard(spacing = 12.dp) {
                    Text("Comment tu te sens aujourd'hui ?", style = MaterialTheme.typography.titleMedium)
                    ChoiceChips(
                        options = listOf(Feeling.GOOD to "En forme", Feeling.OK to "Moyen", Feeling.BAD to "Fatigué / douleur"),
                        selected = feeling,
                        onSelect = { feeling = if (feeling == it) null else it },
                    )
                }
            }
            item {
                SectionCard(spacing = 0.dp) {
                    BlockLabel("Détail — facultatif", Modifier.padding(bottom = 4.dp))
                    ScaleRow("Fatigue", fatigue) { fatigue = it }
                    RowDivider()
                    ScaleRow("Courbatures", soreness) { soreness = it }
                    RowDivider()
                    ScaleRow("Stress", stress) { stress = it }
                    Text("1 très bien · 5 très mal", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                    RowDivider()
                    ListRow(
                        title = "Douleur",
                        trailing = {
                            Switch(modifier = Modifier.semantics { contentDescription = "Douleur" }, checked = pain, onCheckedChange = { pain = it })
                        },
                    )
                    if (pain) {
                        OutlinedTextField(
                            value = painNote,
                            onValueChange = { painNote = it },
                            label = { Text("Où ? Depuis quand ?") },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (sommeil, travail, nutrition…)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item { StatusCard(container, inJournal = true) }
            item {
                // Replié, mais on voit qu'il y a une saisie dedans (elle part à l'enregistrement).
                CollapsibleCard("Hier soir — facultatif", caption = if (habitsLogged) "Renseigné" else null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Caffeine.LABELS.forEach { (key, label) ->
                            FilterChip(
                                selected = key in caffeine,
                                onClick = { caffeine = if (key in caffeine) caffeine - key else caffeine + key; habitsLogged = true },
                                label = { Text(label) },
                            )
                        }
                    }
                    if (caffeine.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                            Text("Dernière prise vers :", style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
                            // Comparée à l'heure de coucher COROS de la nuit : « tardive » à moins de 9 h (Gardiner 2023).
                            listOf(8, 10, 12, 14, 16, 18, 20).forEach { hour ->
                                FilterChip(selected = caffeineHour == hour, onClick = { caffeineHour = hour }, label = { Text(if (hour == 20) "20 h ou +" else "$hour h") })
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = lateMeal, onClick = { lateMeal = !lateMeal; habitsLogged = true }, label = { Text("Repas moins de 3 h avant le coucher") })
                        FilterChip(selected = lateScreens, onClick = { lateScreens = !lateScreens; habitsLogged = true }, label = { Text("Écrans au lit") })
                        val nothing = habitsLogged && caffeine.isEmpty() && !lateMeal && !lateScreens && (alcohol ?: 0) == 0
                        FilterChip(
                            selected = nothing,
                            onClick = { caffeine = emptyList(); caffeineHour = null; lateMeal = false; lateScreens = false; alcohol = null; habitsLogged = true },
                            label = { Text("Rien de tout ça") },
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Alcool :", style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterVertically))
                        listOf(0 to "aucun", 1 to "1 verre", 2 to "2 verres", 3 to "3 ou plus").forEach { (n, label) ->
                            FilterChip(selected = alcohol == n, onClick = { alcohol = if (alcohol == n) null else n; habitsLogged = true }, label = { Text(label) })
                        }
                    }
                    Text(
                        "Ces notes servent aux constats de Suivi → Récup (au moins 10 soirées avec et 10 sans). La caféine compte comme tardive à moins de 9 h de ton coucher (heure COROS de la nuit, 23 h à défaut).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (history.isNotEmpty()) {
                item {
                    CollapsibleCard("Historique") {
                        history.forEachIndexed { i, entry ->
                            if (i > 0) RowDivider()
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(entry.date, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(CheckInDecision.describe(entry).ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Comparaison saisie / journal enregistré, sur les seuls champs de l'écran. */
internal object JournalDraft {
    fun changed(base: WellnessEntity?, entry: WellnessEntity): Boolean {
        val b = base ?: WellnessEntity(date = entry.date)
        fun sources(e: WellnessEntity) = e.caffeineSources.split(',').filter { it.isNotBlank() }.toSet()
        return b.feeling != entry.feeling || b.fatigue != entry.fatigue || b.soreness != entry.soreness || b.stress != entry.stress ||
            b.pain != entry.pain || b.painNote != entry.painNote || b.note != entry.note || b.habitsLogged != entry.habitsLogged ||
            sources(b) != sources(entry) || (sources(entry).isNotEmpty() && b.caffeineLastHour != entry.caffeineLastHour) ||
            b.lateMeal != entry.lateMeal || b.lateScreens != entry.lateScreens || b.alcoholDrinks != entry.alcoholDrinks
    }
}

/** Une échelle 1-5 : libellé à gauche, cinq puces à droite (48 dp de haut) ; retoucher la valeur choisie l'efface. */
@Composable
private fun ScaleRow(label: String, value: Int?, onChange: (Int?) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        FitLabel(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        (1..5).forEach { n ->
            val selected = value == n
            Box(
                Modifier.size(48.dp)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onChange(if (selected) null else n) })
                    // Lu seul par TalkBack : « 3 » ne dit pas de quelle échelle il s'agit.
                    .semantics { contentDescription = "$label : $n sur 5" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .border(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$n",
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private val CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.FRENCH)

/**
 * Résumé du check-in avec la récupération la plus récente et son heure (« Récup 96 % à 14:20 ») : celle du matin
 * est dépassée dès que COROS la relit dans la journée, comme sur l'accueil.
 */
internal fun withLatestRecovery(summary: String, latest: TodayReadings.Recovery?): String {
    latest ?: return summary
    val at = java.time.Instant.ofEpochMilli(latest.at).atZone(java.time.ZoneId.systemDefault()).format(CLOCK)
    val text = "Récup ${latest.percent} % à $at"
    val known = Regex("""Récup \d+ ?%""")
    return if (known.containsMatchIn(summary)) summary.replaceFirst(known, text) else "$text · $summary"
}

@Composable
fun DailyCheckCard(
    check: DailyCheckEntity,
    openChat: (Long) -> Unit,
    onFill: (() -> Unit)? = null,
    /** Dernière récupération lue aujourd'hui (accueil, check-in, widget) ; null : celle du check-in du matin. */
    latestRecovery: TodayReadings.Recovery? = null,
) {
    val alerts = check.alerts.lines().filter { it.isNotBlank() }
    val workouts = check.todayWorkouts.lines().filter { it.isNotBlank() }
    Card(
        Modifier.fillMaxWidth().then(if (onFill != null) Modifier.clickable(role = Role.Button, onClickLabel = "Remplir le journal", onClick = onFill) else Modifier),
        colors = CardDefaults.cardColors(
            containerColor = if (alerts.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Check-in du jour", style = MaterialTheme.typography.titleSmall)
            Text(withLatestRecovery(check.summary, latestRecovery), style = MaterialTheme.typography.bodyMedium)
            alerts.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            Text(
                if (workouts.isEmpty()) "Pas de séance prévue." else "Au programme : ${workouts.joinToString(" + ")}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                when (check.status) {
                    DailyCheckStatus.AWAITING -> "En attente de ton ressenti"
                    DailyCheckStatus.LOCAL -> "Décision locale (sans IA)"
                    else -> "Analysé par le coach"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onFill != null) {
                    if (check.status == DailyCheckStatus.AWAITING) {
                        Button(onClick = onFill) { Text("Mon ressenti") }
                    } else {
                        OutlinedButton(onClick = onFill) { Text("Journal") }
                    }
                }
                check.conversationId?.let { id -> OutlinedButton(onClick = { openChat(id) }) { Text("Voir l'analyse") } }
            }
        }
    }
}
