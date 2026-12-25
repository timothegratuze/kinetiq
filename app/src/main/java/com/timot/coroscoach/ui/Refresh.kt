package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.timot.coroscoach.ui.theme.Space
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Tirer pour rafraîchir, même geste sur tous les onglets (relit COROS comme le bouton Rafraîchir). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshBox(refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier, content = content)
}

/** Âge d'une lecture COROS, en clair : « à l'instant », « il y a 12 min », « il y a 3 h », « hier », « le 2/11 ». */
object SyncAge {
    fun label(at: Long?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String? {
        if (at == null || at <= 0) return null
        val minutes = ((now - at).coerceAtLeast(0)) / 60_000
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when {
            minutes < 1 -> "à l'instant"
            minutes < 60 -> "il y a $minutes min"
            day == today -> "il y a ${minutes / 60} h"
            day == today.minusDays(1) -> "hier"
            else -> "le " + day.format(DateTimeFormatter.ofPattern("d/MM"))
        }
    }

    fun line(at: Long?, now: Long = System.currentTimeMillis()): String? = label(at, now)?.let { "COROS lu $it" }
}

/** Erreur technique (réseau, COROS, quota) → phrase compréhensible ; le détail brut reste dans le journal technique. */
object FriendlyError {
    /** Tables locales nommées d'après une séance : une erreur de base n'est pas une session COROS expirée. */
    private val TABLES = Regex("""\w+_sessions|session_labels""")

    /** Session COROS expirée ou révoquée : réessayer ne sert à rien, il faut se reconnecter. */
    fun isSession(raw: String?): Boolean {
        val low = raw.orEmpty().lowercase().replace(TABLES, "")
        if (listOf("unable to resolve host", "unknownhost", "failed to connect", "timeout", "timed out").any { it in low }) return false
        return listOf("401", "403", "unauthorized", "forbidden", "revoked", "non connecté", "not connected", "session").any { it in low }
    }

    fun of(raw: String?): String {
        val text = raw.orEmpty()
        val low = text.lowercase()
        return when {
            listOf("unable to resolve host", "unknownhost", "failed to connect", "connectexception", "network is unreachable", "no address associated")
                .any { it in low } -> "Pas de réseau : vérifie ta connexion, puis réessaie."
            listOf("timeout", "timed out").any { it in low } -> "COROS met trop de temps à répondre. Réessaie dans un moment."
            isSession(text) -> "Session COROS expirée : reconnecte COROS dans Réglages."
            listOf("429", "quota", "rate limit", "too many requests").any { it in low } -> "Trop de requêtes pour l'instant : réessaie dans quelques minutes."
            listOf(" 500", " 502", " 503", " 504", "service unavailable", "bad gateway").any { it in low } -> "COROS ne répond pas pour l'instant. Réessaie plus tard."
            text.isBlank() -> "Lecture impossible. Réessaie dans un moment."
            else -> "Lecture impossible : ${text.take(160)}"
        }
    }
}

/**
 * Message d'erreur lisible et son action, dans une carte : l'alerte tient dans l'icône, le texte reste en couleur de
 * lecture (pas d'aplat rouge). Session COROS expirée : « Reconnecter COROS » ([onSettings]) plutôt que « Réessayer »,
 * qui n'y changerait rien. [onDismiss] : bouton de fermeture, pour rendre la place à l'écran.
 */
@Composable
fun ErrorRetry(
    raw: String?,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSettings: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val session = FriendlyError.isSession(raw)
    SectionCard(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = "Erreur", tint = MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(FriendlyError.of(raw), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                when {
                    session && onSettings != null -> TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = Space.touch)) { Text("Reconnecter COROS") }
                    !session && onRetry != null -> TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = Space.touch)) { Text("Réessayer") }
                }
            }
            onDismiss?.let {
                IconButton(onClick = it) { Icon(Icons.Filled.Close, contentDescription = "Masquer le message") }
            }
        }
    }
}

/** Sous-titre discret d'un en-tête : heure de la dernière lecture COROS. */
@Composable
fun SyncAgeText(at: Long?, modifier: Modifier = Modifier) {
    SyncAge.line(at)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier) }
}
