package com.timot.coroscoach.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.agent.AgendaRules
import com.timot.coroscoach.auth.CorosAuthState
import com.timot.coroscoach.data.CorosRegion
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.GeoResult
import com.timot.coroscoach.widget.CoachWidgetReceiver
import com.timot.coroscoach.work.AgendaFlow
import com.timot.coroscoach.work.WorkScheduler
import kotlinx.coroutines.launch

/** Sous-page « Connexions et clés » : connexion COROS (région comprise) et clé IA Gemini. */
@Composable
internal fun ConnectionSettings(st: SettingsState) {
    CorosSection(st)
    GeminiKeySection(st)
}

/** Sous-page « Météo et agenda » : lieu météo, agenda du téléphone, widget. */
@Composable
internal fun WeatherAgendaSettings(st: SettingsState) {
    WeatherSection(st)
    AgendaSection(st)
    WidgetSection()
}

/** Connexion COROS : état, région, connexion et déconnexion. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CorosSection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val auth by container.corosAuth.state.collectAsStateWithLifecycle()
    var confirmLogout by remember { mutableStateOf(false) }
    var regionMenu by remember { mutableStateOf(false) }
    if (confirmLogout) {
        ConfirmDialog(
            title = "Déconnecter COROS ?",
            text = "Le check-in, les débriefs et le plan ne pourront plus lire tes données ni écrire de séance jusqu'à la reconnexion.",
            confirmLabel = "Déconnecter",
            onConfirm = {
                container.appScope.launch {
                    container.corosAuth.logout()
                    container.mcp.reset()
                }
            },
            onDismiss = { confirmLogout = false },
        )
    }

    /** Région COROS : enregistrée et appliquée tout de suite (serveur MCP et session). */
    fun changeRegion(region: CorosRegion) {
        if (region == s.corosRegion) return
        st.updateDraft { it.copy(corosRegion = region) }
        // Portée de l'app : revenir à la page principale juste après ne coupe pas la remise à zéro de la session.
        container.appScope.launch {
            container.settings.update { it.copy(corosRegion = region) }
            container.mcp.reset()
            container.corosAuth.restore()
        }
    }

    SectionCard {
        Text("Connexion COROS", style = MaterialTheme.typography.titleMedium)
        ListRow(
            title = "État",
            value = when (val a = auth) {
                CorosAuthState.Connected -> "Connecté"
                CorosAuthState.Connecting -> "Connexion en cours…"
                CorosAuthState.Disconnected -> "Non connecté"
                is CorosAuthState.Error -> "Erreur : ${a.message}"
            },
            valueColor = if (auth is CorosAuthState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RowDivider()
        Box(Modifier.fillMaxWidth()) {
            ListRow(title = "Région COROS", value = s.corosRegion.label, onClick = { regionMenu = true })
            DropdownMenu(expanded = regionMenu, onDismissRequest = { regionMenu = false }) {
                CorosRegion.entries.forEach { region ->
                    DropdownMenuItem(
                        text = { Text(region.label + if (region == s.corosRegion) " ✓" else "") },
                        onClick = { regionMenu = false; changeRegion(region) },
                    )
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (auth != CorosAuthState.Connected) {
                Button(onClick = {
                    scope.launch {
                        container.settings.update { it.copy(corosRegion = s.corosRegion) }
                        container.corosAuth.startLogin(context)
                    }
                }) { Text("Connecter COROS") }
            } else {
                OutlinedButton(onClick = { confirmLogout = true }) { Text("Déconnecter") }
            }
        }
    }
}

/** Clé IA (Gemini) : saisie, enregistrement, test et mise de côté du modèle principal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeminiKeySection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val scope = rememberCoroutineScope()
    val hasKey by container.secure.has(SecureStore.LLM_API_KEY).collectAsStateWithLifecycle(false)
    val primaryBlock by container.llm.primaryBlock.collectAsStateWithLifecycle()
    var apiKey by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<String?>(null) }

    SectionCard {
        SectionTitle(
            "Clé IA (Gemini)",
            help = "Clé AI Studio : le modèle léger sert au check-in, le principal au chat, aux débriefs et aux bilans, l'approfondi aux plans et aux briefings (modèles dans Modèles IA).",
        )
        ListRow(title = "Clé", value = if (hasKey) "Enregistrée" else "Absente")
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(if (hasKey) "Clé API (enregistrée — saisir pour remplacer)" else "Clé API") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = SECRET_KEYBOARD,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = apiKey.isNotBlank(), onClick = {
                scope.launch {
                    container.secure.put(SecureStore.LLM_API_KEY, apiKey.trim())
                    apiKey = ""
                }
            }) { Text("Enregistrer la clé") }
            OutlinedButton(onClick = {
                scope.launch {
                    container.settings.update { it.withModelFieldsOf(s) }
                    testResult = "Test en cours…"
                    modelReport(container, s.llmLightModel, s.llmModel, s.llmPlanModel, useFallback = false) { testResult = it }
                }
            }) { Text("Tester") }
        }
        testResult?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
        primaryBlock?.let { block ->
            Text(
                "Gemini mis de côté jusqu'à ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(block.until))} : ${block.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { container.llm.resetPrimary() }) { Text("Réessayer Gemini maintenant") }
        }
    }
}

/** Lieu météo : lieu courant, recherche d'une ville. */
@Composable
private fun WeatherSection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val scope = rememberCoroutineScope()
    var placeQuery by remember { mutableStateOf("") }
    var placeResults by remember { mutableStateOf<List<GeoResult>>(emptyList()) }
    var weatherInfo by remember { mutableStateOf<String?>(null) }

    SectionCard {
        SectionTitle(
            "Lieu météo (Open-Meteo, gratuit)",
            help = "Le coach adapte les séances à la chaleur et au vent, et calcule l'hydratation et le " +
                "ravitaillement des sorties longues. Il peut aussi consulter un autre lieu (course à l'extérieur).",
        )
        ListRow(title = "Lieu", value = s.weatherPlaceName)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = placeQuery,
                onValueChange = { placeQuery = it },
                label = { Text("Changer de ville") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(enabled = placeQuery.isNotBlank(), onClick = {
                scope.launch {
                    weatherInfo = "Recherche…"
                    runCatchingCancellable { container.weatherService.geocode(placeQuery.trim()) }
                        .onSuccess {
                            placeResults = it
                            weatherInfo = if (it.isEmpty()) "Aucune ville trouvée." else null
                        }
                        .onFailure { weatherInfo = "Échec : ${it.message}" }
                }
            }) { Text("Rechercher") }
        }
        placeResults.forEach { place ->
            TextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = {
                scope.launch {
                    val change: (Settings) -> Settings = {
                        it.copy(weatherPlaceName = place.name, weatherLatitude = place.latitude, weatherLongitude = place.longitude)
                    }
                    container.settings.update(change)
                    st.updateDraft(change)
                    placeResults = emptyList()
                    placeQuery = ""
                    weatherInfo = container.weatherTool.summary() ?: "Météo indisponible pour l'instant."
                }
            }) { Text(place.label()) }
        }
        weatherInfo?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
    }
}

/** Agenda du téléphone : activation (permission de lecture) et vérification à la demande. */
@Composable
private fun AgendaSection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var agendaResult by remember { mutableStateOf<String?>(null) }
    // Agenda : l'option ne s'active qu'une fois la permission de lecture accordée.
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scope.launch {
                container.settings.update { it.copy(agendaEnabled = true) }
                WorkScheduler.apply(context, container.settings.current(), replace = true)
            }
            st.updateDraft { it.copy(agendaEnabled = true) }
        } else {
            agendaResult = "Permission refusée : l'agenda reste désactivé."
        }
    }

    SectionCard {
        SectionTitle(
            "Agenda du téléphone",
            help = "Lecture seule, sur le téléphone. Le dimanche, au brief de la semaine, l'app repère les jours difficiles de la " +
                "semaine qui commence (journées entières, voyages, mariages, anniversaires, journées de plus de 9 h d'agenda) ; " +
                "tu les relis avant l'envoi au coach. Sans charpente active, le coach lit l'agenda des 3 prochaines semaines. Seuls ces jours " +
                "(date + titre de l'événement) sont transmis au coach, jamais le reste de l'agenda. Anniversaires de " +
                "contacts et jours fériés ignorés.",
        )
        SwitchRow(
            "Lire mon agenda",
            s.agendaEnabled,
            { v ->
                if (v && !AgendaFlow.hasPermission(context)) {
                    calendarPermission.launch(android.Manifest.permission.READ_CALENDAR)
                } else {
                    st.applyNow { it.copy(agendaEnabled = v) }
                }
            },
        )
        if (s.agendaEnabled) {
            OutlinedButton(onClick = {
                scope.launch {
                    agendaResult = "Lecture de l'agenda et du calendrier COROS…"
                    agendaResult = runCatchingCancellable {
                        val unavailable = AgendaFlow.unavailability(context, container.settings.current())
                        val checked = runCatchingCancellable { AgendaFlow.check(context, container) }
                        val conflicts = checked.getOrDefault(emptyList())
                        buildString {
                            if (checked.isFailure) {
                                appendLine("${unavailable.size} jour(s) indisponible(s) repéré(s) ; calendrier COROS illisible (${checked.exceptionOrNull()?.message}).")
                            } else {
                                appendLine("${unavailable.size} jour(s) indisponible(s) repéré(s), ${conflicts.size} avec une séance prévue.")
                            }
                            unavailable.forEach { u ->
                                val conflict = conflicts.firstOrNull { it.date == u.date }
                                appendLine("• ${AgendaRules.label(u.date)} : ${u.reasons.joinToString(" ; ")}" + (conflict?.let { " → prévu : ${it.workouts.joinToString(" + ")}" } ?: ""))
                            }
                        }.trim()
                    }.getOrElse { "Échec : ${it.message}" }
                }
            }) { Text("Vérifier maintenant") }
        }
        agendaResult?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
    }
}

/** Widget : ajout à l'écran d'accueil du téléphone. */
@Composable
private fun WidgetSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var widgetHint by remember { mutableStateOf<String?>(null) }

    SectionCard {
        Text("Widget", style = MaterialTheme.typography.titleMedium)
        Text(
            "Séance du jour, récup, VFC, sommeil, FC repos, alerte et prochaine course sur l'écran d'accueil du téléphone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = {
            scope.launch {
                val pinned = runCatchingCancellable {
                    GlanceAppWidgetManager(context).requestPinGlanceAppWidget(CoachWidgetReceiver::class.java)
                }.getOrDefault(false)
                widgetHint = if (pinned) null else "Ajoute le widget depuis l'écran d'accueil : appui long → Widgets → KINÉTIQ."
            }
        }) { Text("Ajouter le widget à l'écran d'accueil") }
        widgetHint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
