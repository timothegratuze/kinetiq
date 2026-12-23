package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.timot.coroscoach.data.AiUsage

/** Consommation d'IA (aujourd'hui, 30 jours, par modèle) et plafond journalier des analyses automatiques. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiUsageSection(st: SettingsState) {
    val container = st.container
    val today = container.today()
    val rows by remember(today) { container.db.aiUsage().observeSince(today.minusDays(29).toString()) }
        .collectAsStateWithLifecycle(emptyList())
    val models = rows.map { it.model }.distinct()
    val aliases by produceState(emptyMap<String, String>(), models) { value = container.modelAliases.targets(models, today) }
    val todayRows = rows.filter { it.day == today.toString() }
    val todayTotal = AiUsage.total(todayRows, aliases)
    val month = AiUsage.total(rows, aliases)
    val automatic = todayRows.sumOf { it.automaticTokens }
    val reached = AiUsage.reached(automatic, st.s.aiDailyCap)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    SectionCard(spacing = 8.dp) {
        SectionTitle(
            "Consommation",
            help = "Jetons annoncés par le fournisseur à chaque réponse. Le coût est estimé avec la table de prix de l'app, jetons en cache " +
                "comptés plein tarif : la facture du fournisseur fait foi. Un appel interrompu ou un test de modèle n'est pas compté.",
        )
        ListRow(title = "Aujourd'hui", caption = AiUsage.describe(todayTotal))
        ListRow(title = "30 derniers jours", caption = AiUsage.describe(month))
        rows.groupBy { it.model }.mapValues { AiUsage.total(it.value, aliases) }.entries.sortedByDescending { it.value.tokens }.forEach { (model, total) ->
            Text("$model${aliases[model]?.let { " (→ $it)" }.orEmpty()} : ${AiUsage.describe(total)}", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (month.unpriced.isNotEmpty()) {
            Text("Prix non connu de l'app : ${month.unpriced.joinToString()}.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (month.unmeasured.isNotEmpty()) {
            Text(
                "Jetons non communiqués par le fournisseur : ${month.unmeasured.joinToString()}. Le plafond ne peut pas les compter.",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        ListRow(title = "Analyses automatiques aujourd'hui", caption = "${AiUsage.tokens(automatic)} jetons")
        Text("Plafond des analyses automatiques (jetons par jour)", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AiUsage.CAPS.forEach { cap ->
                FilterChip(
                    selected = st.s.aiDailyCap == cap,
                    onClick = { st.persistNow { it.copy(aiDailyCap = cap) } },
                    label = { Text(AiUsage.capLabel(cap)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text(
            if (reached) {
                "Plafond atteint : plus d'analyse automatique aujourd'hui. Tu peux toujours écrire au coach."
            } else {
                "Au-delà, check-ins et débriefs du jour restent sans analyse et les bilans passent au lendemain. Tes discussions ne comptent pas et ne sont jamais coupées."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (reached) MaterialTheme.colorScheme.error else muted,
        )
    }
}
