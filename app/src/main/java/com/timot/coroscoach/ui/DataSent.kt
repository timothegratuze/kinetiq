package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.llm.LlmUrl
import kotlinx.coroutines.launch

/** Ce que le coach reçoit à chaque appel, en clair (même liste que docs/reference.md, « Données envoyées aux IA »). */
internal val DATA_SENT = listOf(
    "ton profil, tes objectifs et la mémoire du coach ;",
    "ton journal : ressenti, fatigue, courbatures, stress, douleur, notes, habitudes du soir, et ton statut (malade, voyage, reprise) ;",
    "tes données COROS : VFC, sommeil, FC de repos, stress, pas, charge, activités, fiches et tours de séance, foulée, muscu, prédictions, calendrier ;",
    "tes séances de muscu notées dans l'app et tes séances types ;",
    "tes courses et leurs résultats, la météo du lieu choisi, les jours d'indisponibilité de l'agenda si tu l'as activé ;",
    "la discussion elle-même.",
)

/** Hôte d'une adresse de fournisseur, pour dire à qui les données partent ; l'adresse telle quelle si elle est illisible. */
internal fun providerHost(url: String): String =
    runCatching { java.net.URI(url.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url.trim()

/** Légende de la ligne « Données envoyées » des Réglages : où en est l'accord. */
internal fun dataSentCaption(s: Settings): String = when {
    !s.aiConsent -> "Envoi non accepté : le coach ne répond pas"
    s.autoAi -> "Envoi accepté, analyses automatiques activées"
    else -> "Envoi accepté, analyses automatiques désactivées"
}

/**
 * « Données envoyées » : ce qui part au fournisseur d'IA et à qui, puis l'accord de l'athlète. Sans accord, aucun appel
 * au coach ne part (garde dans le routage) ; les analyses en tâche de fond demandent une activation à part.
 * [apply] enregistre tout de suite.
 */
@Composable
internal fun DataSentContent(container: AppContainer, s: Settings, apply: ((Settings) -> Settings) -> Unit) {
    val hasFallback by container.secure.has(SecureStore.FALLBACK_API_KEY).collectAsStateWithLifecycle(false)
    val body = MaterialTheme.typography.bodyMedium
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    SectionCard(spacing = 8.dp) {
        SectionTitle("Ce qui part au coach")
        Text(
            "Le coach est un modèle d'IA hébergé chez un fournisseur. À chaque message, et à chaque analyse automatique, l'app lui envoie :",
            style = body,
        )
        DATA_SENT.forEach { Text("• $it", style = body) }
        Text(
            "Ne partent jamais : tes clés API, tes jetons COROS, les coordonnées GPS de tes activités (retirées avant l'envoi), ton adresse e-mail.",
            style = body,
            color = muted,
        )
    }

    SectionCard(spacing = 8.dp) {
        SectionTitle("À qui")
        // Destinataire réel : l'adresse du fournisseur se règle dans Modèles IA, l'écran ne présume pas de Google.
        val gemini = LlmUrl.isGemini(s.llmBaseUrl)
        Text(
            if (gemini) {
                "Google (Gemini), avec ta clé API. Sur le palier payant, Google n'utilise pas les requêtes pour entraîner ses modèles ; " +
                    "sur le palier gratuit, il pourrait le faire."
            } else {
                "Le fournisseur réglé dans Modèles IA (${providerHost(s.llmBaseUrl)}), avec ta clé API. Ses propres conditions d'usage des données s'appliquent."
            },
            style = body,
        )
        Text(
            if (hasFallback) {
                val mimo = LlmUrl.isMimo(s.fallbackBaseUrl)
                (if (mimo) "Xiaomi (MiMo)" else "Le fournisseur de secours réglé dans Modèles IA (${providerHost(s.fallbackBaseUrl)})") +
                    ", en secours : tu as enregistré une clé. Quand le fournisseur principal est indisponible ou son quota épuisé, il reçoit " +
                    "les mêmes données" +
                    (if (s.fallbackBaseUrl.trimEnd('/') == Settings.MIMO_BASE_URL) ", traitées hors de l'Union européenne" else "") +
                    ". La réponse le signale. Retire la clé dans Modèles IA pour qu'aucune donnée n'y parte."
            } else {
                "Pas de fournisseur de secours : sans clé de secours enregistrée, rien ne part ailleurs."
            },
            style = body,
        )
        Text(
            "Hors IA : tes données sont lues dans COROS, où seules les séances que tu valides sont écrites ; Open-Meteo ne reçoit que des coordonnées.",
            style = body,
            color = muted,
        )
    }

    SectionCard(spacing = 0.dp) {
        SwitchRow(
            "J'accepte l'envoi de ces données",
            s.aiConsent,
            // Accord retiré : les analyses automatiques s'arrêtent avec lui.
            { v -> apply { it.copy(aiConsent = v, autoAi = it.autoAi && v) } },
            caption = "Sans cet accord, le coach ne répond pas et rien ne part.",
        )
        RowDivider()
        SwitchRow(
            "Analyses automatiques",
            s.aiConsent && s.autoAi,
            { v -> if (s.aiConsent) apply { it.copy(autoAi = v) } },
            enabled = s.aiConsent,
            caption = if (s.aiConsent) {
                "Check-in en cas d'alerte, débrief des séances, bilans de la semaine et du mois, semaine du dimanche, briefing de course : " +
                    "envoyés sans que tu ouvres l'app. Désactivé, le coach ne répond que quand tu lui écris."
            } else {
                "Accepte d'abord l'envoi des données."
            },
        )
    }
    Text(
        "Tu peux revenir sur ces choix à tout moment. Ce qui a déjà été envoyé reste soumis aux règles de conservation du fournisseur.",
        style = MaterialTheme.typography.bodySmall,
        color = muted,
    )
}

/** Écran « Données envoyées » ouvert depuis l'accueil ou une discussion (la même page existe dans les Réglages). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataSentScreen(container: AppContainer, onBack: () -> Unit) {
    val stored by container.settings.flow.collectAsStateWithLifecycle(null)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Données envoyées") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
            )
        },
    ) { padding ->
        val s = stored ?: return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Portée de l'app : l'écriture aboutit même si l'écran se ferme juste après.
            DataSentContent(container, s) { change -> container.appScope.launch { container.settings.update(change) } }
        }
    }
}
