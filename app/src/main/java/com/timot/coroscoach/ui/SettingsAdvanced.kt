package com.timot.coroscoach.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.data.BackupManager
import com.timot.coroscoach.data.PrivateExports
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.LlmUrl
import com.timot.coroscoach.llm.RoutingLlmProvider
import com.timot.coroscoach.data.ExportWriter
import com.timot.coroscoach.work.AutoExportWorker
import com.timot.coroscoach.work.WorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sous-page « Modèles IA » : modèles Gemini, réflexion, secours MiMo, consommation et plafond. */
@Composable
internal fun ModelSettings(st: SettingsState) {
    GeminiModelsSection(st)
    FallbackSection(st)
    AiUsageSection(st)
}

/** Modèles Gemini : adresse et modèles par tâche, réflexion ; un seul bouton enregistre tous les champs modèles. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeminiModelsSection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SectionCard {
        SectionTitle(
            "Modèles IA (Gemini)",
            help = "Gemini via AI Studio (crédits Google AI Pro). Le modèle est choisi selon la tâche : léger pour le check-in, " +
                "principal pour le chat, le débrief et le bilan, approfondi pour les plans et les briefings de course.",
        )
        BaseUrlField(s.llmBaseUrl) { v -> st.edit { it.copy(llmBaseUrl = v) } }
        OutlinedTextField(
            value = s.llmLightModel,
            onValueChange = { v -> st.edit { it.copy(llmLightModel = v.trim()) } },
            label = { Text("Modèle léger (check-in)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.llmModel,
            onValueChange = { v -> st.edit { it.copy(llmModel = v.trim()) } },
            label = { Text("Modèle principal (chat, débrief, bilan)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.llmPlanModel,
            onValueChange = { v -> st.edit { it.copy(llmPlanModel = v.trim()) } },
            label = { Text("Modèle approfondi (plan, briefing de course)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = {
            st.edit {
                it.copy(
                    llmBaseUrl = Settings.GEMINI_OPENAI_BASE_URL,
                    llmLightModel = "gemini-flash-lite-latest",
                    llmModel = "gemini-flash-latest",
                    llmPlanModel = "gemini-4-argon",
                )
            }
        }) { Text("Valeurs Gemini par défaut") }
        Text("Réflexion du modèle (chat, check-in, bilan)", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("low" to "Rapide", "medium" to "Moyenne", "high" to "Poussée", "" to "Défaut modèle").forEach { (value, label) ->
                FilterChip(
                    selected = s.reasoningEffort == value,
                    onClick = { st.edit { it.copy(reasoningEffort = value) } },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Button(
            onClick = {
                scope.launch {
                    // Seuls les champs modèles du brouillon : un réglage enregistré ailleurs entre-temps n'est pas écrasé
                    // (la région COROS s'enregistre à part, tout de suite).
                    container.settings.update { it.withModelFieldsOf(s) }
                    WorkScheduler.apply(context, container.settings.current(), replace = true)
                    st.markSaved()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (st.saved) "Enregistré" else "Enregistrer les modèles") }
    }
}

/** Secours MiMo : autorisation Token Plan, adresse et modèles, clé, test. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FallbackSection(st: SettingsState) {
    val container = st.container
    val s = st.s
    val scope = rememberCoroutineScope()
    var fallbackKey by remember { mutableStateOf("") }
    var fallbackTest by remember { mutableStateOf<String?>(null) }
    val hasFallbackKey by container.secure.has(SecureStore.FALLBACK_API_KEY).collectAsStateWithLifecycle(false)

    SectionCard {
        SectionTitle(
            "Secours : MiMo pay-as-you-go",
            help = "Utilisé automatiquement quand le quota Gemini est épuisé (429 quota, 402 solde nul), jusqu'à l'heure de reprise annoncée. " +
                "Clé « sk-… » de platform.xiaomimimo.com. Une clé Token Plan (tp-…) n'est acceptée qu'avec l'autorisation de test ci-dessous. " +
                "MiMo reçoit alors les mêmes données que Gemini (santé comprise), traitées hors UE : sans clé, rien n'y part.",
        )
        SwitchRow(
            "Autoriser une clé Token Plan (tests)",
            s.allowTokenPlan,
            { v -> st.persistNow { it.copy(allowTokenPlan = v) } },
            description = "Autoriser une clé Token Plan",
        )
        if (s.allowTokenPlan) {
            Text(
                "Attention : les conditions du Token Plan le réservent aux outils de code : la clé peut être bloquée. " +
                    "URL Token Plan Europe : ${Settings.MIMO_TOKEN_PLAN_EU_URL}. Désactive l'option après les tests.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        BaseUrlField(s.fallbackBaseUrl) { v -> st.edit { it.copy(fallbackBaseUrl = v) } }
        OutlinedTextField(
            value = s.fallbackLightModel,
            onValueChange = { v -> st.edit { it.copy(fallbackLightModel = v.trim()) } },
            label = { Text("Modèle léger") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.fallbackModel,
            onValueChange = { v -> st.edit { it.copy(fallbackModel = v.trim()) } },
            label = { Text("Modèle principal") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.fallbackPlanModel,
            onValueChange = { v -> st.edit { it.copy(fallbackPlanModel = v.trim()) } },
            label = { Text("Modèle approfondi") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = fallbackKey,
            onValueChange = { fallbackKey = it },
            label = { Text(if (hasFallbackKey) "Clé MiMo (enregistrée — saisir pour remplacer)" else "Clé MiMo pay-as-you-go (sk-…)") },
            singleLine = true,
            isError = RoutingLlmProvider.isForbiddenKey(fallbackKey, s.allowTokenPlan),
            supportingText = {
                if (RoutingLlmProvider.isForbiddenKey(fallbackKey, s.allowTokenPlan)) Text("Clé Token Plan : active d'abord l'autorisation de test.")
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = SECRET_KEYBOARD,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = fallbackKey.isNotBlank() && !RoutingLlmProvider.isForbiddenKey(fallbackKey, s.allowTokenPlan), onClick = {
                scope.launch {
                    val key = fallbackKey.trim()
                    // Une clé tp-… ne fonctionne qu'avec l'URL Token Plan : bascule si l'URL est celle du pay-as-you-go.
                    if (RoutingLlmProvider.isTokenPlanKey(key) && s.fallbackBaseUrl.trimEnd('/') == Settings.MIMO_BASE_URL) {
                        st.persistNow { it.copy(fallbackBaseUrl = Settings.MIMO_TOKEN_PLAN_EU_URL) }
                    }
                    container.secure.put(SecureStore.FALLBACK_API_KEY, key)
                    fallbackKey = ""
                }
            }) { Text("Enregistrer la clé") }
            if (hasFallbackKey) {
                OutlinedButton(onClick = {
                    scope.launch {
                        container.settings.update { it.withModelFieldsOf(s) }
                        fallbackTest = "Test en cours…"
                        modelReport(container, s.fallbackLightModel, s.fallbackModel, s.fallbackPlanModel, useFallback = true) { fallbackTest = it }
                    }
                }) { Text("Tester") }
                TextButton(onClick = { scope.launch { container.secure.put(SecureStore.FALLBACK_API_KEY, null) } }) {
                    Text("Retirer la clé")
                }
            }
        }
        fallbackTest?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
    }
}

/** URL de base d'un fournisseur : la clé API y part, le défaut ([LlmUrl.problem]) s'affiche sous le champ. */
@Composable
private fun BaseUrlField(value: String, onChange: (String) -> Unit) {
    val problem = LlmUrl.problem(value)
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.trim()) },
        label = { Text("URL de base") },
        singleLine = true,
        isError = problem != null,
        supportingText = problem?.let { { Text("URL refusée, rien n'est envoyé : $it") } },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Sous-page « Sauvegarde » : export et import, export automatique, durée de conservation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupSettings(st: SettingsState) {
    val container = st.container
    val s = st.s
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lastExport by remember(AutoExportWorker.TASK) { container.db.runLog().observeLast(AutoExportWorker.TASK) }.collectAsStateWithLifecycle(null)
    var backupStatus by remember { mutableStateOf<String?>(null) }
    // Export du moment ; base illisible : le dernier export auto (gardé dans l'app) est enregistré à la place.
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupStatus = runCatchingCancellable {
                val fresh = runCatchingCancellable { container.backup.export(container.settings.current().autoExportConversations) }
                fresh.fold(
                    onSuccess = { text ->
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                                ?: error("fichier inaccessible")
                        }
                        "Exporté (${text.length / 1024} Ko)."
                    },
                    onFailure = { e ->
                        val latest = PrivateExports.latest(context, ExportWriter.PREFIX) ?: throw e
                        withContext(Dispatchers.IO) { PrivateExports.copyTo(context, latest, uri) }
                        "Base illisible (${e.message}) : dernier export auto enregistré à la place (${latest.name})."
                    },
                )
            }.getOrElse { "Échec de l'export : ${it.message}" }
        }
    }
    var importUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importUri = uri
    }
    fun runImport(uri: android.net.Uri) {
        // Portée de l'app : quitter la sous-page pendant l'import ne l'arrête pas à mi-chemin (tâches à replanifier).
        container.appScope.launch {
            backupStatus = runCatchingCancellable {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { BackupManager.read(it) } ?: error("fichier illisible")
                }
                val report = container.backup.import(text)
                WorkScheduler.apply(context, container.settings.current(), replace = true)
                st.setDraft(container.settings.current())
                "Importé : ${report.describe()}."
            }.getOrElse { "Échec de l'import : ${it.message}" }
        }
    }
    importUri?.let { uri ->
        ConfirmDialog(
            title = "Importer cette sauvegarde ?",
            text = "Le profil et les réglages seront remplacés par ceux du fichier ; mémoire, journal, courses et discussions " +
                "y sont ajoutés sans doublon. Les adresses des fournisseurs IA et la région COROS de ce téléphone sont conservées.",
            confirmLabel = "Importer",
            destructive = false,
            onConfirm = { runImport(uri) },
            onDismiss = { importUri = null },
        )
    }

    SectionCard {
        SectionTitle(
            "Sauvegarde de mes données",
            help = "Fichier JSON : profil, mémoire, journal, RPE, courses, bilans, historique du tableau de bord et réglages. " +
                "Aucune clé API ni token COROS (à ressaisir après une réinstallation). L'import fusionne sans doublon.",
        )
        SwitchRow(
            "Inclure les discussions",
            s.autoExportConversations,
            { v -> st.applyNow { it.copy(autoExportConversations = v) } },
            caption = "Inclure les discussions (export et export auto)",
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exportLauncher.launch("coros-coach-${java.time.LocalDate.now()}.json") }) { Text("Exporter") }
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                Text("Importer")
            }
        }
        backupStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    SectionCard {
        Text("Export automatique", style = MaterialTheme.typography.titleMedium)
        SwitchRow(
            "Export auto chaque semaine",
            s.autoExportEnabled,
            { v -> st.applyNow { it.copy(autoExportEnabled = v) } },
            caption = "Export auto chaque semaine, avec le bilan (${DAYS[(s.weeklyDay - 1).coerceIn(0, 6)].lowercase()} à ${s.weeklyHour} h)",
        )
        if (s.autoExportEnabled) {
            Text(
                "Gardés dans l'app, 8 derniers conservés : illisibles par les autres apps, mais effacés si tu désinstalles KINÉTIQ. " +
                    "Avant un changement de téléphone, utilise Exporter. Si la base devient illisible, Exporter enregistre le dernier export auto.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            lastExport?.let { e ->
                Text(
                    "Dernier export auto : ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(e.at))} — ${e.status}" +
                        (e.detail?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    SectionCard {
        Text("Garder les check-ins et débriefs de séance", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(6 to "6 mois", 12 to "12 mois", 24 to "2 ans", 0 to "Toujours").forEach { (value, label) ->
                FilterChip(
                    selected = s.retentionMonths == value,
                    onClick = { st.applyNow { it.copy(retentionMonths = value) } },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text(
            "Purge chaque semaine, après l'export auto. Jamais : tes discussions, plans, briefings, bilans ni le débrief d'une course. " +
                "Les RPE et notes de séance restent.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
