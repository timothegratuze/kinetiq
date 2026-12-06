package com.timot.coroscoach.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timot.coroscoach.agent.DashboardStats
import com.timot.coroscoach.agent.DashboardText
import com.timot.coroscoach.agent.RunningForm
import com.timot.coroscoach.data.db.RunningFormEntity
import com.timot.coroscoach.ui.charts.ChartCard
import com.timot.coroscoach.ui.charts.ChartColors
import com.timot.coroscoach.ui.charts.LineChart
import com.timot.coroscoach.ui.charts.LineSeries
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.ui.charts.InfoToggle
import com.timot.coroscoach.ui.charts.StatTile
import com.timot.coroscoach.ui.charts.TextCard
import com.timot.coroscoach.ui.charts.TileInfoPanel
import com.timot.coroscoach.ui.theme.HeroNumberStyle
import com.timot.coroscoach.ui.theme.KColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val RUN_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

/**
 * Onglet Foulée de Suivi, sans IA : moyennes des footings (4 semaines face aux 4 précédentes, allure à côté),
 * courbe par mesure, dérive en fin de sortie ; l'analyse et les exercices viennent du coach, à la demande.
 */
@Composable
fun RunningFormTab(forms: List<RunningFormEntity>, today: LocalDate, colors: ChartColors, onAnalyse: () -> Unit) {
    val analysed = forms.filter(RunningForm::hasDynamics)
    if (analysed.isEmpty()) {
        SectionCard {
            Text(
                "Pas encore de sortie analysée : à chaque synchro, KINÉTIQ lit les tours de tes courses des ${RunningForm.HISTORY_WEEKS} dernières semaines (10 par passage).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val recent = RunningForm.recent(forms, today)
    val previous = RunningForm.previous(forms, today)

    val drifts = RunningForm.drifts(forms)
    val tiles = RunningForm.Metric.entries.map { m ->
        val r = recent.values[m]
        val p = previous.values[m]
        DashboardStats.Tile(
            label = m.label,
            value = r?.let(m::format) ?: "—",
            delta = when {
                r != null && p != null -> "${m.signed(r - p)} vs 4 sem. avant"
                r != null -> if (recent.runs > 1) "${recent.runs} footings" else "1 footing"
                else -> "pas de footing en 4 sem."
            },
            deltaGood = null,
            info = DashboardText.formInfo(m),
        )
    } + DashboardStats.Tile(
        label = "Fin de sortie",
        value = drifts.take(5).mapNotNull { it.groundDriftMs }.takeIf { it.isNotEmpty() }?.average()?.let { RunningForm.Metric.GROUND.signed(it) } ?: "—",
        delta = if (drifts.isEmpty()) "aucune sortie de 7 km et plus" else "temps au sol, ${minOf(drifts.size, 5)} dernières sorties",
        deltaGood = null,
        info = DashboardText.INFO_STRIDE_DRIFT,
    )
    var tileInfo by rememberSaveable { mutableStateOf<String?>(null) }

    // Bloc de tête : la cadence, chiffre clé de l'onglet ; son ⓘ et la ligne d'allure restent avec lui.
    val head = tiles.first { it.label == RunningForm.Metric.CADENCE.label }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BlockLabel(head.label, Modifier.weight(1f))
            head.info?.let { InfoToggle(tileInfo == head.label, colors) { tileInfo = if (tileInfo == head.label) null else head.label } }
        }
        Text(head.value, style = HeroNumberStyle, color = MaterialTheme.colorScheme.onSurface)
        head.delta?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        // Le conseil de lecture (comparer à allure proche) est dans le ⓘ de chaque case.
        Text(RunningForm.paceLine(recent, previous), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (tileInfo == head.label) head.info?.let { InfoPanel(it, colors) }
    }

    // Autres mesures : gardent leur ⓘ (les tuiles de Blocks.kt n'en ont pas).
    tiles.filter { it !== head }.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { t ->
                StatTile(
                    t.label, t.value, t.delta, t.deltaGood, colors, Modifier.weight(1f),
                    infoOpen = tileInfo == t.label,
                    onInfo = t.info?.let { { tileInfo = if (tileInfo == t.label) null else t.label } },
                )
            }
        }
        pair.firstOrNull { it.label == tileInfo }?.info?.let { info -> TileInfoPanel(tileInfo!!, info, colors) { tileInfo = null } }
    }

    // Courbe d'une mesure, un point par footing stable.
    var metricName by rememberSaveable { mutableStateOf(RunningForm.Metric.CADENCE.name) }
    val metric = RunningForm.Metric.valueOf(metricName)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RunningForm.Metric.entries.forEach { m -> FilterChip(selected = metric == m, onClick = { metricName = m.name }, label = { Text(m.label) }) }
    }
    val steady = analysed.filter { it.steady && metric.value(it) != null }
    ChartCard(
        title = "${metric.label} des footings",
        subtitle = recent.values[metric]?.let { r ->
            "Moyenne 4 sem. : ${metric.format(r)}" + (previous.values[metric]?.let { " (4 précédentes : ${metric.format(it)})" } ?: "")
        } ?: "Pas de footing stable ces 4 dernières semaines.",
        colors = colors,
        info = DashboardText.INFO_STRIDE_TREND,
        table = listOf("Date", "Séance", "Allure", metric.label) to steady.reversed().map { f ->
            listOf(LocalDate.parse(f.date).format(RUN_DAY), f.title, f.paceSec?.let(RunningForm::pace) ?: "—", metric.format(metric.value(f)!!))
        },
    ) {
        LineChart(
            xLabels = steady.map { LocalDate.parse(it.date).format(RUN_DAY) },
            series = listOf(LineSeries(metric.label, KColors.Endurance, steady.map { metric.value(it)!!.toFloat() }) { metric.format(it.toDouble()) }),
            colors = colors,
        )
    }

    TextCard(
        "Fin de sortie",
        RunningForm.driftSummary(drifts.take(5))?.let { "En moyenne : $it." } ?: "Pas encore de sortie d'au moins 7 km analysée.",
        colors,
        info = DashboardText.INFO_STRIDE_DRIFT,
    ) {
        drifts.take(5).forEach { Text(RunningForm.driftLine(it), color = colors.textPrimary, fontSize = 12.sp) }
    }

    OutlinedButton(onClick = onAnalyse, Modifier.heightIn(min = 48.dp)) { Text("Analyse avec le coach") }
    Text(
        "Le coach lit ces mesures (get_running_form) et ne propose un travail de force, de pliométrie, de cadence ou des gammes que si les données le justifient, avec le niveau de preuve.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
