package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.produceState
import com.timot.coroscoach.agent.ActivityDetailParser
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.agent.DebriefAdvice
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.HrAnomaly
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.work.DebriefFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(label: String, options: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(if (selected == option) null else option) },
                    label = { Text(option) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

private val RPE_LABELS = mapOf(
    1 to "très facile", 2 to "très facile", 3 to "facile", 4 to "facile", 5 to "modéré",
    6 to "modéré", 7 to "dur", 8 to "dur", 9 to "très dur", 10 to "maximal",
)

/**
 * Débrief d'une séance course/vélo : RPE 1-10, douleur, note. « Enregistrer » ferme l'écran ; « analyse IA » ouvre
 * la discussion du coach à sa place ([onAnalyzed]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DebriefScreen(
    container: AppContainer,
    labelId: String,
    onBack: () -> Unit,
    openChat: (Long) -> Unit,
    onAnalyzed: (Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = LocalSnack.current
    val debrief by remember(labelId) { container.db.debriefs().observe(labelId) }.collectAsStateWithLifecycle(null)
    val race by remember(labelId) { container.db.races().observeByActivity(labelId) }.collectAsStateWithLifecycle(null)
    // Fiche COROS et analyse des tours, lues le soir (ou maintenant si la séance n'est pas encore détaillée).
    val detail by produceState<com.timot.coroscoach.data.db.ActivityDetailEntity?>(null, labelId) {
        value = container.db.details().get(labelId) ?: runCatchingCancellable {
            container.db.metrics().activity(labelId)?.let { container.details.fetch(it) }
        }.getOrNull()
    }
    val hrAssessment by produceState<HrAnomaly.Assessment?>(null, labelId, detail, race) {
        value = if (!HrAnomaly.isAvailable) {
            null
        } else {
            runCatchingCancellable {
                val activity = container.db.metrics().activity(labelId) ?: return@runCatchingCancellable null
                val actDate = LocalDate.parse(activity.date)
                val history = container.db.metrics().activitiesBetween(actDate.minusDays(30).toString(), activity.date)
                val elevPerKm = race?.elevationGainM?.let { e -> activity.distanceKm?.takeIf { it > 0 }?.let { e / it } } ?: 0.0
                HrAnomaly.assessActivity(activity, history, detail, isRace = race != null, elevPerKm = elevPerKm)
            }.getOrNull()
        }
    }
    // Saisie gardée à la rotation et au retour de l'arrière-plan ; chargée une seule fois depuis la base.
    var goalMet by rememberSaveable { mutableStateOf<String?>(null) }
    var startFeeling by rememberSaveable { mutableStateOf<String?>(null) }
    var pacingFeeling by rememberSaveable { mutableStateOf<String?>(null) }
    var fuelingFeeling by rememberSaveable { mutableStateOf<String?>(null) }
    var conditions by rememberSaveable { mutableStateOf("") }
    var raceLoaded by rememberSaveable { mutableStateOf(false) }

    var rpe by rememberSaveable { mutableStateOf<Int?>(null) }
    var pain by rememberSaveable { mutableStateOf(false) }
    var painNote by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var showRaw by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(race) {
        val r = race ?: return@LaunchedEffect
        if (!raceLoaded) {
            goalMet = r.goalMet
            startFeeling = r.startFeeling
            pacingFeeling = r.pacingFeeling
            fuelingFeeling = r.fuelingFeeling
            conditions = r.conditions.orEmpty()
            raceLoaded = true
        }
    }

    LaunchedEffect(debrief) {
        val d = debrief ?: return@LaunchedEffect
        if (!loaded) {
            rpe = d.rpe
            pain = d.pain
            painNote = d.painNote
            note = d.note
            loaded = true
        }
    }

    val dirty = debrief?.let { d -> loaded && (rpe != d.rpe || pain != d.pain || painNote != d.painNote || note != d.note) } == true ||
        race?.let { r ->
            raceLoaded && (
                goalMet != r.goalMet || startFeeling != r.startFeeling || pacingFeeling != r.pacingFeeling ||
                    fuelingFeeling != r.fuelingFeeling || conditions != r.conditions.orEmpty()
                )
        } == true
    val back = rememberDiscardGuard(dirty && !saving, onBack)

    // L'athlète choisit : séance enregistrée seule (l'écran se ferme), ou analyse du coach (la discussion s'ouvre).
    fun save(analyze: Boolean) {
        val d = debrief ?: return
        if (saving) return
        saving = true
        scope.launch {
            try {
                val updated = d.copy(rpe = rpe, pain = pain, painNote = painNote.trim(), note = note.trim())
                container.db.debriefs().upsert(updated)
                race?.let { r ->
                    container.db.races().update(
                        r.copy(
                            goalMet = goalMet,
                            startFeeling = startFeeling,
                            pacingFeeling = pacingFeeling,
                            fuelingFeeling = fuelingFeeling,
                            conditions = conditions.trim().ifBlank { null },
                        ),
                    )
                }
                when {
                    d.status == DebriefStatus.COACH -> {
                        snack?.show("Débrief mis à jour")
                        onBack()
                    }
                    analyze -> {
                        val id = DebriefFlow.analyzeNow(context, container, updated)
                        if (id != null) {
                            onAnalyzed(id)
                        } else {
                            snack?.show("Séance enregistrée. Ajoute une clé API dans Réglages pour l'analyse du coach.")
                            onBack()
                        }
                    }
                    else -> {
                        DebriefFlow.keepLocal(context, container, updated)
                        snack?.show("Séance enregistrée")
                        onBack()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saving = false
                snack?.show("Enregistrement impossible : ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Débrief de séance") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
        // Boutons toujours visibles, sans faire défiler tout le formulaire.
        bottomBar = {
            debrief?.let { d -> Surface(tonalElevation = 3.dp, modifier = Modifier.imePadding()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (d.status == DebriefStatus.COACH) {
                        // Déjà débriefée : on met à jour la saisie, sans nouvel envoi.
                        Button(enabled = rpe != null && !saving, modifier = Modifier.fillMaxWidth(), onClick = { save(analyze = false) }) {
                            Text("Enregistrer")
                        }
                    } else {
                        Button(enabled = rpe != null && !saving, modifier = Modifier.fillMaxWidth(), onClick = { save(analyze = true) }) {
                            Text("Envoyer au coach")
                        }
                        TextButton(enabled = rpe != null && !saving, modifier = Modifier.fillMaxWidth(), onClick = { save(analyze = false) }) {
                            Text("Enregistrer sans analyse")
                        }
                    }
                    if (rpe == null) {
                        Text("Choisis ton effort ressenti pour continuer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } }
        },
    ) { padding ->
        val d = debrief
        if (d == null) {
            Text("Séance introuvable.", Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Bloc de tête : la séance à débriefer.
            SectionCard {
                BlockLabel("${d.sport} · ${d.date}", color = MaterialTheme.colorScheme.primary)
                Text(d.title, style = MaterialTheme.typography.titleMedium)
                Text(d.stats, style = MaterialTheme.typography.bodyMedium)
                Text(
                    when (d.status) {
                        DebriefStatus.AWAITING -> "En attente de ton RPE"
                        DebriefStatus.CHOICE -> "RPE enregistré — analyse du coach ?"
                        DebriefStatus.COACH -> "Débriefé par le coach"
                        else -> "Enregistré, sans analyse IA"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                d.conversationId?.let { id ->
                    OutlinedButton(onClick = { openChat(id) }) { Text("Voir le débrief du coach") }
                }
            }

            race?.let { r ->
                SectionCard {
                    Text("Course : ${r.name}", style = MaterialTheme.typography.titleMedium)
                    RaceResults.summary(r)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (r.goal.isNotBlank()) Text("Objectif : ${r.goal}", style = MaterialTheme.typography.bodySmall)
                    r.lessons?.takeIf { it.isNotBlank() }?.let {
                        Text("Leçons retenues", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            SectionCard(spacing = 8.dp) {
                Text("Effort ressenti (RPE)", style = MaterialTheme.typography.titleMedium)
                ChoiceChips(options = (1..5).map { it to "$it" }, selected = rpe, onSelect = { rpe = it })
                ChoiceChips(options = (6..10).map { it to "$it" }, selected = rpe, onSelect = { rpe = it })
                rpe?.let { Text("$it/10 — ${RPE_LABELS[it]}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }

            SectionCard(spacing = 4.dp) {
                ListRow(
                    title = "Douleur pendant ou après",
                    trailing = {
                        Switch(modifier = Modifier.semantics { contentDescription = "Douleur pendant ou après" }, checked = pain, onCheckedChange = { pain = it })
                    },
                )
                if (pain) {
                    OutlinedTextField(
                        value = painNote,
                        onValueChange = { painNote = it },
                        label = { Text("Où ? Quel type ?") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (race != null) {
                SectionCard(spacing = 8.dp) {
                    Text("Ta course", style = MaterialTheme.typography.titleMedium)
                    BlockLabel("Facultatif : ça aide le coach à comprendre ta course")
                    ChoiceRow("Objectif atteint ? (facultatif)", listOf("oui", "presque", "non"), goalMet) { goalMet = it }
                    ChoiceRow("Départ (facultatif)", listOf("trop rapide", "bien", "trop prudent"), startFeeling) { startFeeling = it }
                    ChoiceRow("Gestion (facultatif)", listOf("régulier", "coup de mou", "explosé"), pacingFeeling) { pacingFeeling = it }
                    ChoiceRow("Nutrition / hydratation (facultatif)", listOf("ok", "insuffisant", "souci digestif"), fuelingFeeling) { fuelingFeeling = it }
                    OutlinedTextField(
                        value = conditions,
                        onValueChange = { conditions = it },
                        label = { Text("Conditions (chaleur, vent, parcours, foule…) — facultatif") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note (sensations, météo, nutrition…)") },
                modifier = Modifier.fillMaxWidth(),
            )
            DebriefAdvice.hint(d.keySession, rpe, pain)?.takeIf { d.status != DebriefStatus.COACH }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            hrAssessment?.let { assessment ->
                val statusColor = when (assessment.verdict) {
                    HrAnomaly.Verdict.PEAK_FORM -> KColors.Optimal
                    HrAnomaly.Verdict.NORMAL -> KColors.Fair
                    HrAnomaly.Verdict.ELEVATED -> KColors.Attention
                    HrAnomaly.Verdict.OVERREACHING -> KColors.Alert
                }
                SectionCard {
                    BlockLabel("Modèle FC personnel", color = statusColor)
                    Text(assessment.summary, style = MaterialTheme.typography.bodySmall)
                }
            }

            detail?.let { info ->
                val fiche = ActivityDetailParser.describe(info)
                if (fiche.isNotBlank() || info.lapSummary.isNotBlank()) {
                    SectionCard {
                        Text("Fiche COROS et tours", style = MaterialTheme.typography.titleSmall)
                        if (fiche.isNotBlank()) Text(fiche.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
                        info.lapSummary.lines().filter { it.isNotBlank() }.forEach {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Texte COROS brut : replié, utile seulement pour vérifier un chiffre.
            TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Masquer les données brutes" else "Données brutes COROS") }
            if (showRaw) SelectionContainer { Text(d.details, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
