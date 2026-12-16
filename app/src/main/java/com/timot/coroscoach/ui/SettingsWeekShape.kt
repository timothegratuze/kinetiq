package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.agent.StrengthTarget
import com.timot.coroscoach.agent.WeekShape

/**
 * Semaine type : séances par semaine de chaque discipline, et priorité entre course et force. Lue par le coach et par
 * le brief de la semaine ([WeekShape], [StrengthTarget]). Compteurs − / + plutôt que des puces : une ligne par
 * discipline, sans retour à la ligne quelle que soit la largeur de l'écran.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeekShapeSettings(st: SettingsState) {
    val s = st.s
    val shape = WeekShape.from(s)
    val pref = shape.strength
    SectionTitle(
        "Semaine type",
        help = "Le coach et le modèle qui prépare la semaine placent ces séances. Par défaut : ${WeekShape.RUN_DEFAULT} courses, " +
            "${WeekShape.SWIM_DEFAULT} natations, ${StrengthTarget.RUN_DEFAULT} séances de muscu et ${WeekShape.BIKE_DEFAULT} sortie vélo. " +
            "Muscu : ${StrengthTarget.STRENGTH_DEFAULT} par défaut si la force est prioritaire ; en affûtage et en récupération, " +
            "${StrengthTarget.MAINTENANCE} séance d'entretien à intensité gardée ; en semaine de récup, ${StrengthTarget.DELOAD} séance plus légère, et une seule sortie vélo, facile. " +
            "Les jours de course d'une préparation sont fixés quand elle est construite.",
    )
    CountRow("Course", shape.run, WeekShape.RUN_RANGE) { v -> st.applyNow { it.copy(runSessions = v) } }
    CountRow("Natation", shape.swim, WeekShape.SWIM_RANGE) { v -> st.applyNow { it.copy(swimSessions = v) } }
    CountRow(
        "Muscu",
        StrengthTarget.base(pref),
        1..STRENGTH_MAX,
        caption = if (pref.sessions == null) "Défaut selon la priorité" else "Réglé à la main",
    ) { v -> st.applyNow { it.copy(strengthSessions = v) } }
    if (pref.sessions != null) {
        TextButton(onClick = { st.applyNow { it.copy(strengthSessions = 0) } }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Muscu : revenir au défaut (${StrengthTarget.base(pref.copy(sessions = null))})")
        }
    }
    CountRow("Vélo", shape.bike, WeekShape.BIKE_RANGE) { v -> st.applyNow { it.copy(bikeSessions = v) } }
    Text("Priorité", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StrengthTarget.Priority.entries.forEach { p ->
            FilterChip(
                selected = pref.priority == p,
                onClick = { st.applyNow { it.copy(strengthPriority = p.name) } },
                label = { Text(p.label.replaceFirstChar { c -> c.uppercase() }) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

/** Une discipline : libellé, compteur − / + (cibles de 48 dp), bornes [range]. */
@Composable
private fun CountRow(label: String, value: Int, range: IntRange, caption: String? = null, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        IconButton(onClick = { onChange(value - 1) }, enabled = value > range.first) {
            Icon(Icons.Filled.Remove, contentDescription = "$label : une séance de moins")
        }
        Text(
            "$value",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 24.dp),
        )
        IconButton(onClick = { onChange(value + 1) }, enabled = value < range.last) {
            Icon(Icons.Filled.Add, contentDescription = "$label : une séance de plus")
        }
    }
}

/** Au-delà, la muscu prendrait le pas sur une préparation de course : choix de l'app. */
private const val STRENGTH_MAX = 5
