package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.Starters
import com.timot.coroscoach.data.Settings
import kotlinx.coroutines.launch

/** Bandeau d'une action du coach : ce qu'elle fait en deux mots, une phrase, et le détail derrière ⓘ. */
@Composable
fun ModeBanner(info: Starters.Info, settings: Settings?, modifier: Modifier = Modifier) {
    var showDetails by remember { mutableStateOf(false) }
    // Bloc de tête : ce que fait l'action ; le détail reste derrière ⓘ.
    SectionCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(info.summary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(info.tagline, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { showDetails = true }) { Icon(Icons.Outlined.Info, contentDescription = "Détails") }
        }
    }
    if (showDetails) {
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text(info.summary) },
            text = { Text(info.details(settings ?: Settings()), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = { showDetails = false }) { Text("OK") } },
        )
    }
}

/**
 * Lancement d'une action de l'accueil : bandeau explicatif, champs à compléter (préremplis depuis le profil)
 * et message modifiable avant l'envoi. Un champ obligatoire vide reste un trou qui bloque l'envoi.
 */
/** Clé du champ « date » du lanceur de plan ([Starters]) : le seul saisi au calendrier. */
private const val DATE_BLANK = "date"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StarterScreen(
    container: AppContainer,
    mode: AgentMode,
    onBack: () -> Unit,
    onStarted: (Long) -> Unit,
    /** Écran « Données envoyées » : sans accord d'envoi, rien ne part. */
    openData: () -> Unit = {},
) {
    val starter = Starters.of(mode) ?: return
    val settings by container.settings.flow.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    // Saisie gardée à la rotation et au retour de l'arrière-plan.
    val values = rememberSaveable(
        saver = listSaver<SnapshotStateMap<String, String>, String>(
            save = { map -> map.flatMap { (k, v) -> listOf(k, v) } },
            restore = { list -> mutableStateMapOf<String, String>().apply { list.chunked(2).forEach { (k, v) -> put(k, v) } } },
        ),
    ) { mutableStateMapOf() }
    var message by rememberSaveable { mutableStateOf("") }
    var edited by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    // Message prérempli à l'ouverture : la saisie compte comme modifiée dès qu'elle s'en écarte.
    var initialMessage by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val snack = LocalSnack.current
    val back = rememberDiscardGuard(loaded && !sending && message.trim() != initialMessage.trim(), onBack)
    // Analyse IA : la nuit est-elle déjà dans l'historique (lu au check-in ou à la synchro du tableau de bord) ?
    var nightMissing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!loaded) {
            val today = java.time.LocalDate.now()
            values.putAll(Starters.prefill(starter, com.timot.coroscoach.agent.RaceLabels.effectiveProfile(container.db.profile().get(), container.db.races().all(), today)))
            if (mode == AgentMode.CHECKIN) {
                val today = container.db.metrics().get(java.time.LocalDate.now().toString())
                nightMissing = today == null || (today.sleepMinutes == null && today.hrv == null)
            }
            message = Starters.assemble(starter, values)
            initialMessage = message
            loaded = true
        }
    }
    fun update(key: String, value: String) {
        values[key] = value
        if (!edited) message = Starters.assemble(starter, values)
    }

    val missing = if (edited) emptyList() else Starters.missing(starter, values)
    val canSend = !sending && message.isNotBlank() && missing.isEmpty() && !Starters.hasHoles(message, starter)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(starter.button) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModeBanner(Starters.Info(starter.summary, starter.tagline, starter.details), settings)
            if (nightMissing) {
                Text(
                    "Pas encore de données de la nuit dans l'app. Synchronise ta montre dans l'app COROS avant d'envoyer : " +
                        "le coach relit COROS à l'envoi. Sans données, il s'appuiera sur ton ressenti et les jours précédents.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (starter.blanks.isNotEmpty() && !edited) {
                SectionCard(spacing = 12.dp) {
                    starter.blanks.forEach { blank ->
                        val label = blank.label + if (blank.required) " *" else ""
                        val missing = blank.required && loaded && values[blank.key].isNullOrBlank()
                        // La date du plan se choisit au calendrier, comme celle d'une course (gardée en AAAA-MM-JJ).
                        if (blank.key == DATE_BLANK) {
                            DateField(iso = values[blank.key].orEmpty(), onIso = { update(blank.key, it) }, label = label, isError = missing)
                        } else {
                            OutlinedTextField(
                                value = values[blank.key].orEmpty(),
                                onValueChange = { update(blank.key, it) },
                                label = { Text(label) },
                                placeholder = { if (blank.hint.isNotEmpty()) Text(blank.hint) },
                                isError = missing,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            // Message replié par défaut : on le relit ou on le modifie seulement si on le veut.
            SectionCard(spacing = 8.dp) {
                ListRow(
                    title = "Message envoyé au coach",
                    caption = if (editing) null else message.lines().firstOrNull { it.isNotBlank() }?.trim()?.let { if (it.length > 80) it.take(80) + "…" else it },
                    trailing = {
                        TextButton(onClick = { editing = !editing }) { Text(if (editing) "Replier" else "Modifier") }
                    },
                )
                if (editing) {
                    OutlinedTextField(
                        value = message,
                        onValueChange = {
                            message = it
                            edited = true
                            editing = true
                        },
                        label = { Text("Message envoyé au coach (modifiable)") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // Message modifié à la main : les champs sont masqués ; le retour reste offert même message replié.
                if (edited) {
                    TextButton(onClick = {
                        edited = false
                        message = Starters.assemble(starter, values)
                    }) { Text("Revenir aux champs") }
                }
            }
            if (missing.isNotEmpty()) {
                Text(
                    "À compléter : " + missing.joinToString { it.label },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (Starters.hasHoles(message, starter)) {
                Text("Remplace les passages entre crochets avant d'envoyer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(
                enabled = canSend,
                onClick = onClick@{
                    // Sans accord d'envoi des données, la demande ne partirait pas : l'écran de l'accord d'abord.
                    if (settings?.aiConsent == false) {
                        openData()
                        return@onClick
                    }
                    sending = true
                    scope.launch {
                        try {
                            // Données fraîches : la montre vient peut-être d'être synchronisée.
                            if (mode == AgentMode.CHECKIN) container.snapshot.invalidate()
                            val id = container.runner.newConversation(mode)
                            container.runner.send(id, message.trim())
                            onStarted(id)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            sending = false
                            snack?.show("Envoi impossible : ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Envoyer au coach") }
            if (mode == Starters.PLAN.mode) {
                Text(
                    "Le coach propose, tu valides chaque séance",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
