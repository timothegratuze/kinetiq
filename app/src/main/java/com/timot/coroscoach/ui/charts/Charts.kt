package com.timot.coroscoach.ui.charts

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timot.coroscoach.ui.theme.KColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import java.time.LocalDate
import java.util.Locale
import com.timot.coroscoach.ui.theme.KShapes

/**
 * Jetons des graphiques, tirés de [KColors] (docs/design.md) : grille discrète, axes lisibles (≥ 4,5:1), séries aux
 * couleurs des domaines. `series` sert de repli générique ; un graphique de domaine prend la couleur de son domaine.
 */
@Immutable
data class ChartColors(
    val surface: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val muted: Color,
    val grid: Color,
    val axis: Color,
    val series: List<Color>,
    val good: Color,
    val bad: Color,
)

private val Dark = ChartColors(
    surface = KColors.Surface,
    textPrimary = KColors.Text,
    textSecondary = KColors.TextMuted,
    muted = KColors.TextFaint,
    grid = KColors.Divider,
    axis = KColors.SurfaceHighest,
    series = listOf(KColors.Endurance, KColors.Load, KColors.Recovery, KColors.Sleep, KColors.Force),
    // « Faite », « Optimal » et l'anneau de récup ont la même teinte.
    good = KColors.Optimal,
    bad = KColors.Alert,
)

/** Couleur d'une catégorie de sport : l'endurance en trois nuances de cyan, la muscu en Force, le reste en neutre. */
fun sportColor(category: com.timot.coroscoach.agent.DashboardStats.SportCategory): Color = when (category) {
    com.timot.coroscoach.agent.DashboardStats.SportCategory.RUN -> KColors.Endurance
    com.timot.coroscoach.agent.DashboardStats.SportCategory.BIKE -> KColors.EnduranceSoft
    com.timot.coroscoach.agent.DashboardStats.SportCategory.SWIM -> KColors.EnduranceDeep
    com.timot.coroscoach.agent.DashboardStats.SportCategory.STRENGTH -> KColors.Force
    com.timot.coroscoach.agent.DashboardStats.SportCategory.OTHER -> KColors.Fair
}

/** Zones d'intensité (facile, modéré, dur) : du frais au chaud. */
val IntensityColors = listOf(KColors.Endurance, KColors.Attention, KColors.Alert)

/** Thème sombre permanent : une seule palette. */
@Composable
fun chartColors(): ChartColors = Dark

data class LineSeries(val label: String, val color: Color, val values: List<Float?>, val format: (Float) -> String)

/** Bande de référence (ex. plage normale de VFC) : bornes basse/haute par position x. */
data class Band(val low: List<Float?>, val high: List<Float?>, val color: Color)

data class ReferenceLine(val value: Float, val label: String)

data class BarSegment(val label: String, val color: Color, val value: Float)

/** Résumé d'un graphique en courbes pour TalkBack : pour chaque série, dernière valeur et étendue sur la période. */
internal fun lineSummary(xLabels: List<String>, series: List<LineSeries>): String = series.mapNotNull { s ->
    val values = s.values.filterNotNull()
    if (values.isEmpty()) return@mapNotNull null
    val last = s.values.indexOfLast { it != null }
    val name = s.label.ifBlank { "Valeur" }
    "$name : ${s.format(values.last())} (${xLabels.getOrElse(last) { "dernier point" }}), de ${s.format(values.min())} à ${s.format(values.max())} sur la période"
}.joinToString(". ").ifEmpty { "Pas de données sur la période" } + "."

/** Résumé d'un graphique en barres pour TalkBack : dernière valeur et maximum, avec leur libellé. */
internal fun barSummary(xLabels: List<String>, totals: List<Float>, valueFormat: (Float) -> String): String {
    if (totals.isEmpty()) return "Pas de données sur la période."
    val last = (totals.indices).lastOrNull { totals[it] > 0f } ?: totals.lastIndex
    val max = totals.indices.maxBy { totals[it] }
    return "${totals.size} barres. Dernière : ${valueFormat(totals[last])} (${xLabels.getOrElse(last) { "" }}). " +
        "Maximum : ${valueFormat(totals[max])} (${xLabels.getOrElse(max) { "" }})."
}

/** Clés de légende : trait pour une ligne, rectangle pour une barre. */
data class LegendItem(val label: String, val color: Color, val isLine: Boolean)

private val AXIS_LEFT = 40.dp
private val AXIS_BOTTOM = 22.dp
/** Hauteur du tracé des graphiques ; agrandie en plein écran ([ChartCard]). */
val LocalChartHeight = compositionLocalOf { 160.dp }

/** Graduation : entière si possible, sinon une décimale (2,5 ne doit pas s'afficher « 3 »). */
fun defaultTick(value: Float): String =
    if (abs(value - value.roundToInt()) < 0.01f) value.roundToInt().toString() else "%.1f".format(Locale.FRENCH, value)

/** Format des graduations selon leur pas : entières, sinon autant de décimales que le pas en demande. */
fun stepTick(ticks: List<Float>): (Float) -> String {
    val step = ticks.zipWithNext { a, b -> b - a }.minOrNull() ?: return ::defaultTick
    if (ticks.all { abs(it - it.roundToInt()) < 0.001f }) return ::defaultTick
    val decimals = ceil(-log10(step.toDouble())).toInt().coerceIn(1, 3)
    return { v -> "%.${decimals}f".format(Locale.FRENCH, v) }
}

/** Graduations « rondes » couvrant [min, max]. */
fun niceTicks(min: Float, max: Float, count: Int = 4): List<Float> {
    if (max <= min) return listOf(min)
    val raw = (max - min) / count
    val magnitude = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
    val step = listOf(1f, 2f, 2.5f, 5f, 10f).map { it * magnitude }.first { it >= raw }
    val start = floor(min / step) * step
    val end = ceil(max / step) * step
    return generateSequence(start) { it + step }.takeWhile { it <= end + step / 2 }.toList()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Legend(items: List<LegendItem>, colors: ChartColors) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(width = if (item.isLine) 14.dp else 10.dp, height = if (item.isLine) 2.dp else 10.dp)
                        .background(item.color, RoundedCornerShape(if (item.isLine) 1.dp else 2.dp)),
                )
                Spacer(Modifier.width(6.dp))
                Text(item.label, color = colors.textSecondary, fontSize = 12.sp)
            }
        }
    }
}

/** Ligne de lecture (le « tooltip » mobile) : valeurs en tête, libellés ensuite, clé en trait. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Readout(title: String, rows: List<Triple<Color, String, String>>, colors: ChartColors) {
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Text(title, color = colors.textSecondary, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rows.forEach { (color, value, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 12.dp, height = 2.dp).background(color))
                    Spacer(Modifier.width(4.dp))
                    Text(value, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    if (label.isNotEmpty()) {
                        Spacer(Modifier.width(4.dp))
                        Text(label, color = colors.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

/** Index de la position x la plus proche du doigt. */
private fun nearestIndex(x: Float, plotLeft: Float, plotWidth: Float, count: Int): Int {
    if (count <= 1) return 0
    val step = plotWidth / (count - 1)
    return ((x - plotLeft) / step).roundToInt().coerceIn(0, count - 1)
}

private fun DrawScope.gridAndAxis(
    ticks: List<Float>,
    yOf: (Float) -> Float,
    plotLeft: Float,
    plotRight: Float,
    colors: ChartColors,
    measurer: TextMeasurer,
    tickFormat: (Float) -> String,
) {
    val style = TextStyle(color = colors.muted, fontSize = 11.sp)
    ticks.forEach { t ->
        val y = yOf(t)
        drawLine(colors.grid, Offset(plotLeft, y), Offset(plotRight, y), strokeWidth = 1f)
        val layout = measurer.measure(tickFormat(t), style)
        drawText(layout, topLeft = Offset(plotLeft - layout.size.width - 6.dp.toPx(), y - layout.size.height / 2f))
    }
}

private fun DrawScope.xLabels(
    labels: List<String>,
    xOf: (Int) -> Float,
    baseY: Float,
    colors: ChartColors,
    measurer: TextMeasurer,
) {
    if (labels.isEmpty()) return
    val style = TextStyle(color = colors.muted, fontSize = 11.sp)
    val n = labels.size
    val picks = if (n <= 5) labels.indices.toList() else listOf(0, n / 3, 2 * n / 3, n - 1).distinct()
    var lastRight = Float.NEGATIVE_INFINITY
    picks.forEach { i ->
        val layout = measurer.measure(labels[i], style)
        val x = (xOf(i) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width.toFloat())
        // Un libellé qui chevaucherait le précédent est omis (le tableau et la lecture gardent la valeur).
        if (x >= lastRight + 8.dp.toPx()) {
            drawText(layout, topLeft = Offset(x, baseY + 6.dp.toPx()))
            lastRight = x + layout.size.width
        }
    }
}

/**
 * Courbes sur un seul axe, avec bande et ligne de référence optionnelles.
 * Toucher / glisser : réticule vertical aimanté sur le jour le plus proche, valeurs dans la ligne de lecture.
 */
@Composable
fun LineChart(
    xLabels: List<String>,
    series: List<LineSeries>,
    colors: ChartColors,
    band: Band? = null,
    reference: ReferenceLine? = null,
    /** Null : décimales selon le pas des graduations. */
    tickFormat: ((Float) -> String)? = null,
    /** Écart minimal de l'axe (évite de grossir un bruit de 1-2 unités). */
    minSpan: Float = 0f,
    /** Précision de la ligne de lecture sur la dernière valeur (« dernier », « semaine en cours »). */
    lastNote: String = "dernier",
) {
    var selected by remember(xLabels.size) { mutableStateOf<Int?>(null) }
    val measurer = rememberTextMeasurer()
    val n = xLabels.size
    val all = series.flatMap { it.values.filterNotNull() } +
        (band?.low?.filterNotNull().orEmpty()) + (band?.high?.filterNotNull().orEmpty()) +
        listOfNotNull(reference?.value)
    if (n == 0 || all.isEmpty()) {
        Text("Pas encore de données sur la période.", color = colors.textSecondary, fontSize = 13.sp)
        return
    }
    val center = (all.min() + all.max()) / 2
    val half = maxOf((all.max() - all.min()) / 2, minSpan / 2)
    val ticks = niceTicks(center - half, center + half)
    val yMin = ticks.first()
    val yMax = ticks.last()

    val readIndex = selected ?: (n - 1 downTo 0).firstOrNull { i -> series.any { it.values.getOrNull(i) != null } } ?: (n - 1)
    Readout(
        title = xLabels[readIndex] + if (selected == null) " ($lastNote)" else "",
        rows = series.map { s -> Triple(s.color, s.values.getOrNull(readIndex)?.let(s.format) ?: "—", if (series.size > 1) s.label else "") },
        colors = colors,
    )

    val plotHeight = LocalChartHeight.current
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(plotHeight + AXIS_BOTTOM)
            .selectionInput(n, AXIS_LEFT, centered = false, current = { selected }) { selected = it }
            // TalkBack : le canvas est muet sans résumé ; le tableau reste l'alternative détaillée.
            .semantics { contentDescription = "Graphique. " + lineSummary(xLabels, series) },
    ) {
        val plotLeft = AXIS_LEFT.toPx()
        val plotRight = size.width - 8.dp.toPx()
        val plotTop = 6.dp.toPx()
        val plotBottom = plotHeight.toPx()
        val plotWidth = plotRight - plotLeft
        fun xOf(i: Int) = if (n == 1) plotLeft + plotWidth / 2 else plotLeft + plotWidth * i / (n - 1)
        fun yOf(v: Float) = plotBottom - (v - yMin) / (yMax - yMin) * (plotBottom - plotTop)

        gridAndAxis(ticks, ::yOf, plotLeft, plotRight, colors, measurer, tickFormat ?: stepTick(ticks))

        band?.let { b ->
            // Zone continue entre les jours où les deux bornes sont connues (lavis à 10 %).
            val upper = mutableListOf<Offset>()
            val lower = mutableListOf<Offset>()
            fun flush() {
                if (upper.size >= 2) {
                    val area = Path().apply {
                        moveTo(upper.first().x, upper.first().y)
                        upper.drop(1).forEach { lineTo(it.x, it.y) }
                        lower.asReversed().forEach { lineTo(it.x, it.y) }
                        close()
                    }
                    drawPath(area, b.color.copy(alpha = 0.10f))
                }
                upper.clear()
                lower.clear()
            }
            for (i in 0 until n) {
                val lo = b.low.getOrNull(i)
                val hi = b.high.getOrNull(i)
                if (lo != null && hi != null) {
                    upper += Offset(xOf(i), yOf(hi))
                    lower += Offset(xOf(i), yOf(lo))
                } else {
                    flush()
                }
            }
            flush()
        }

        // Ligne de référence sous les courbes ; son étiquette est posée après elles (voir plus bas).
        reference?.let { r ->
            val y = yOf(r.value)
            drawLine(colors.textSecondary, Offset(plotLeft, y), Offset(plotRight, y), strokeWidth = 1f)
        }

        drawLine(colors.axis, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), strokeWidth = 1f)

        series.forEach { s ->
            val path = Path()
            var drawing = false
            s.values.forEachIndexed { i, v ->
                if (v == null) {
                    drawing = false
                } else if (!drawing) {
                    path.moveTo(xOf(i), yOf(v))
                    drawing = true
                } else {
                    path.lineTo(xOf(i), yOf(v))
                }
            }
            drawPath(path, s.color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            // Points isolés (sans voisin) : un marqueur pour qu'ils restent visibles.
            s.values.forEachIndexed { i, v ->
                if (v != null && s.values.getOrNull(i - 1) == null && s.values.getOrNull(i + 1) == null) {
                    drawCircle(s.color, 3.dp.toPx(), Offset(xOf(i), yOf(v)))
                }
            }
        }

        // Étiquette de la référence par-dessus les courbes, sur un cache couleur surface : lisible même quand la
        // courbe passe dessus (petite surface sombre, rien d'allumé en grand).
        reference?.let { r ->
            val y = yOf(r.value)
            val layout = measurer.measure(r.label, TextStyle(color = colors.textSecondary, fontSize = 11.sp))
            val pad = 3.dp.toPx()
            val topLeft = Offset(plotLeft + 4.dp.toPx(), y - layout.size.height - 2.dp.toPx())
            drawRoundRect(
                colors.surface,
                topLeft = Offset(topLeft.x - pad, topLeft.y - pad / 2),
                size = androidx.compose.ui.geometry.Size(layout.size.width + 2 * pad, layout.size.height + pad),
                cornerRadius = CornerRadius(pad),
            )
            drawText(layout, topLeft = topLeft)
        }

        // Réticule + marqueurs (anneau de 2 px couleur surface).
        val cx = xOf(readIndex)
        if (selected != null) drawLine(colors.muted, Offset(cx, plotTop), Offset(cx, plotBottom), strokeWidth = 1f)
        series.forEach { s ->
            s.values.getOrNull(readIndex)?.let { v ->
                drawCircle(colors.surface, 6.dp.toPx(), Offset(cx, yOf(v)))
                drawCircle(s.color, 4.dp.toPx(), Offset(cx, yOf(v)))
            }
        }

        xLabels(xLabels, ::xOf, plotBottom, colors, measurer)
    }
}

/** Point daté : jour (epochDay), valeur, couleur d'identité, libellé de la ligne de lecture. */
data class DatedPoint(val day: Long, val value: Float, val color: Color, val label: String)

/** Graduations de durée « rondes » (5 s à 2 h) couvrant [min, max], 4 intervalles au plus. */
fun durationTicks(min: Float, max: Float): List<Float> {
    val steps = listOf(5f, 10f, 15f, 30f, 60f, 120f, 300f, 600f, 900f, 1800f, 3600f, 7200f)
    val step = steps.firstOrNull { (max - min) / it <= 4f } ?: steps.last()
    val start = floor(min / step) * step
    val end = ceil(max / step) * step
    return generateSequence(start) { it + step }.takeWhile { it <= end + step / 2 }.toList()
}

/** Graduation de durée : « 40' », « 1h », « 1h05 » en minutes rondes, « 5:30 » sinon. */
fun minuteTick(seconds: Float): String {
    val s = seconds.roundToInt()
    if (s % 60 != 0) return "%d:%02d".format(Locale.FRENCH, s / 60, s % 60)
    val m = s / 60
    return when {
        m < 60 -> "$m'"
        m % 60 == 0 -> "${m / 60}h"
        else -> "%dh%02d".format(Locale.FRENCH, m / 60, m % 60)
    }
}

/**
 * Points sur un axe de dates réel (écart proportionnel au temps), reliés par des segments droits neutres (une course
 * est un point : rien n'est inventé entre deux), aire légère dessous ; la couleur du point porte l'identité.
 * Marqueurs de 8 dp avec anneau de surface de 2 dp. [invert] : plus rapide en haut, une progression monte.
 * [reference] en pointillés (objectif), [highlight] entouré et nommé (record). Années sous l'axe dès 18 mois d'écart.
 * Toucher ou glisser : point le plus proche, détaillé dans la ligne de lecture (le dernier sinon).
 */
@Composable
fun TimelineChart(
    points: List<DatedPoint>,
    colors: ChartColors,
    dateLabel: (Long) -> String,
    tickFormat: (Float) -> String = ::minuteTick,
    /** Étendue minimale de l'axe des valeurs (un seul point, ou des points très proches). */
    minSpan: Float = 60f,
    invert: Boolean = true,
    reference: ReferenceLine? = null,
    highlight: DatedPoint? = null,
    highlightLabel: String = "Record",
) {
    val sorted = remember(points) { points.sortedBy { it.day } }
    var selected by remember(sorted) { mutableStateOf<Int?>(null) }
    val measurer = rememberTextMeasurer()
    if (sorted.isEmpty()) {
        Text("Aucune course sur la période.", color = colors.textSecondary, fontSize = 13.sp)
        return
    }
    val values = sorted.map { it.value } + listOfNotNull(reference?.value)
    val center = (values.min() + values.max()) / 2
    val half = maxOf((values.max() - values.min()) / 2, minSpan / 2)
    val ticks = durationTicks(center - half, center + half)
    val yMin = ticks.first()
    val yMax = ticks.last()
    val d0 = sorted.first().day
    val d1 = sorted.last().day
    val readIndex = selected ?: sorted.lastIndex
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Text(if (selected == null) "Dernière course" else "Course choisie", color = colors.textSecondary, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(sorted[readIndex].color, RoundedCornerShape(4.dp)))
            Spacer(Modifier.width(6.dp))
            Text(sorted[readIndex].label, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }

    // Position x d'un point dans une largeur donnée (marge d'un marqueur de chaque côté).
    fun xOf(day: Long, left: Float, right: Float): Float =
        if (d1 == d0) (left + right) / 2 else left + (right - left) * (day - d0).toFloat() / (d1 - d0).toFloat()

    fun nearest(x: Float, left: Float, right: Float): Int = sorted.indices.minBy { abs(xOf(sorted[it].day, left, right) - x) }

    val plotHeight = LocalChartHeight.current
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(plotHeight + AXIS_BOTTOM)
            .semantics { contentDescription = "Graphique. ${sorted.size} course${if (sorted.size > 1) "s" else ""} ; dernière : ${sorted.last().label}." }
            .pointerInput(sorted) {
                val left = AXIS_LEFT.toPx() + 8.dp.toPx()
                val right = size.width - 16.dp.toPx()
                detectTapGestures(onTap = { o ->
                    val i = nearest(o.x, left, right)
                    selected = if (selected == i) null else i
                })
            }
            .pointerInput(sorted.size + 10_000) {
                val left = AXIS_LEFT.toPx() + 8.dp.toPx()
                val right = size.width - 16.dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { selected = nearest(it.x, left, right) },
                    onHorizontalDrag = { change, _ -> selected = nearest(change.position.x, left, right) },
                )
            },
    ) {
        val plotLeft = AXIS_LEFT.toPx()
        val plotRight = size.width - 8.dp.toPx()
        val left = plotLeft + 8.dp.toPx()
        val right = size.width - 16.dp.toPx()
        val plotTop = 8.dp.toPx()
        val plotBottom = plotHeight.toPx()
        fun yOf(v: Float): Float {
            val share = (v - yMin) / (yMax - yMin)
            return if (invert) plotTop + share * (plotBottom - plotTop) else plotBottom - share * (plotBottom - plotTop)
        }
        fun at(p: DatedPoint) = Offset(xOf(p.day, left, right), yOf(p.value))

        gridAndAxis(ticks, ::yOf, plotLeft, plotRight, colors, measurer, tickFormat)
        drawLine(colors.axis, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), strokeWidth = 1f)

        if (sorted.size > 1) {
            val line = Path().apply {
                sorted.forEachIndexed { i, p -> at(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
            }
            val area = Path().apply {
                addPath(line)
                lineTo(at(sorted.last()).x, plotBottom)
                lineTo(at(sorted.first()).x, plotBottom)
                close()
            }
            drawPath(area, colors.muted.copy(alpha = 0.10f))
            drawPath(line, colors.muted, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }

        reference?.let { r ->
            val y = yOf(r.value)
            drawLine(
                colors.textSecondary, Offset(plotLeft, y), Offset(plotRight, y), strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            )
            val layout = measurer.measure(r.label, TextStyle(color = colors.textSecondary, fontSize = 11.sp))
            val above = y - layout.size.height - 2.dp.toPx()
            drawText(layout, topLeft = Offset(plotRight - layout.size.width, if (above >= 0f) above else y + 2.dp.toPx()))
        }

        val cx = xOf(sorted[readIndex].day, left, right)
        if (selected != null) drawLine(colors.muted, Offset(cx, plotTop), Offset(cx, plotBottom), strokeWidth = 1f)
        sorted.forEachIndexed { i, p ->
            val o = at(p)
            val r = if (i == readIndex) 5.dp.toPx() else 4.dp.toPx()
            drawCircle(colors.surface, r + 2.dp.toPx(), o)
            drawCircle(p.color, r, o)
        }
        highlight?.takeIf { it in sorted }?.let { h ->
            val o = at(h)
            drawCircle(colors.textPrimary, 8.dp.toPx(), o, style = Stroke(width = 1.5.dp.toPx()))
            val layout = measurer.measure(highlightLabel, TextStyle(color = colors.textSecondary, fontSize = 11.sp))
            val x = (o.x - layout.size.width / 2f).coerceIn(plotLeft, size.width - layout.size.width)
            val above = o.y - 10.dp.toPx() - layout.size.height
            drawText(layout, topLeft = Offset(x, if (above >= plotTop) above else o.y + 10.dp.toPx()))
        }

        val style = TextStyle(color = colors.muted, fontSize = 11.sp)
        val gap = 8.dp.toPx()
        val labelY = plotBottom + 6.dp.toPx()
        fun placed(day: Long, text: String) = measurer.measure(text, style).let { layout ->
            layout to (xOf(day, left, right) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
        }
        // Années au 1er janvier dès 18 mois d'écart (comme une frise) ; sinon première, dernière et milieu.
        val years = if (d1 - d0 >= 540) {
            (LocalDate.ofEpochDay(d0).year + 1..LocalDate.ofEpochDay(d1).year).map { LocalDate.of(it, 1, 1).toEpochDay() to it.toString() }
        } else {
            emptyList()
        }
        if (years.isNotEmpty()) {
            var lastRight = Float.NEGATIVE_INFINITY
            years.forEach { (day, text) ->
                val (layout, x) = placed(day, text)
                if (x >= lastRight + gap) {
                    drawText(layout, topLeft = Offset(x, labelY))
                    lastRight = x + layout.size.width
                }
            }
        } else {
            val (first, firstX) = placed(d0, dateLabel(d0))
            drawText(first, topLeft = Offset(firstX, labelY))
            if (d1 != d0) {
                val (last, lastX) = placed(d1, dateLabel(d1))
                if (lastX >= firstX + first.size.width + gap) drawText(last, topLeft = Offset(lastX, labelY))
                val (mid, midX) = placed((d0 + d1) / 2, dateLabel((d0 + d1) / 2))
                if (midX >= firstX + first.size.width + gap && midX + mid.size.width + gap <= lastX) drawText(mid, topLeft = Offset(midX, labelY))
            }
        }
    }
}

/**
 * Colonnes (empilées si plusieurs segments) : ≤ 24 dp, extrémité arrondie 4 dp, carré à la base,
 * 2 dp de surface entre segments et entre colonnes. Toucher une colonne : détail dans la ligne de lecture.
 */
@Composable
fun BarChart(
    xLabels: List<String>,
    bars: List<List<BarSegment>>,
    colors: ChartColors,
    reference: ReferenceLine? = null,
    valueFormat: (Float) -> String,
    /** Null : décimales selon le pas des graduations. */
    tickFormat: ((Float) -> String)? = null,
    /** Précision de la ligne de lecture sur la dernière valeur (« dernier », « semaine en cours »). */
    lastNote: String = "dernier",
) {
    var selected by remember(xLabels.size) { mutableStateOf<Int?>(null) }
    val measurer = rememberTextMeasurer()
    val n = xLabels.size
    val totals = bars.map { b -> b.sumOf { it.value.toDouble() }.toFloat() }
    if (n == 0 || totals.all { it == 0f }) {
        Text("Pas encore de données sur la période.", color = colors.textSecondary, fontSize = 13.sp)
        return
    }
    val ticks = niceTicks(0f, maxOf(totals.max(), reference?.value ?: 0f))
    val yMax = ticks.last()

    val readIndex = selected ?: (n - 1 downTo 0).firstOrNull { totals[it] > 0f } ?: (n - 1)
    val segments = bars[readIndex].filter { it.value > 0f }
    Readout(
        title = xLabels[readIndex] + if (selected == null) " ($lastNote)" else "",
        rows = if (bars[readIndex].size > 1) {
            listOf(Triple(colors.textSecondary, valueFormat(totals[readIndex]), "total")) +
                segments.map { Triple(it.color, valueFormat(it.value), it.label) }
        } else {
            listOf(Triple(bars[readIndex].firstOrNull()?.color ?: colors.series[0], valueFormat(totals[readIndex]), ""))
        },
        colors = colors,
    )

    val plotHeight = LocalChartHeight.current
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(plotHeight + AXIS_BOTTOM)
            .selectionInput(n, AXIS_LEFT, centered = true, current = { selected }) { selected = it }
            .semantics { contentDescription = "Graphique en barres. " + barSummary(xLabels, totals, valueFormat) },
    ) {
        val plotLeft = AXIS_LEFT.toPx()
        val plotRight = size.width - 8.dp.toPx()
        val plotTop = 6.dp.toPx()
        val plotBottom = plotHeight.toPx()
        val slot = (plotRight - plotLeft) / n
        val gap = 2.dp.toPx()
        val barWidth = minOf(24.dp.toPx(), slot - gap).coerceAtLeast(1f)
        val radius = minOf(4.dp.toPx(), barWidth / 2)
        fun xCenter(i: Int) = plotLeft + slot * (i + 0.5f)
        fun yOf(v: Float) = plotBottom - v / yMax * (plotBottom - plotTop)

        gridAndAxis(ticks, ::yOf, plotLeft, plotRight, colors, measurer, tickFormat ?: stepTick(ticks))

        bars.forEachIndexed { i, segs ->
            var base = plotBottom
            val visible = segs.filter { it.value > 0f }
            visible.forEachIndexed { k, seg ->
                val top = yOf(totals[i] - visible.drop(k + 1).sumOf { it.value.toDouble() }.toFloat())
                val bottom = if (k == 0) base else base - gap
                val left = xCenter(i) - barWidth / 2
                val isTop = k == visible.lastIndex
                val alpha = if (selected == null || selected == i) 1f else 0.45f
                if (bottom - top > 0.5f) {
                    val rect = RoundRect(
                        left = left, top = top, right = left + barWidth, bottom = bottom,
                        topLeftCornerRadius = if (isTop) CornerRadius(radius) else CornerRadius.Zero,
                        topRightCornerRadius = if (isTop) CornerRadius(radius) else CornerRadius.Zero,
                    )
                    drawPath(Path().apply { addRoundRect(rect) }, seg.color.copy(alpha = alpha))
                }
                base = top
            }
        }

        reference?.let { r ->
            val y = yOf(r.value)
            drawLine(colors.textSecondary, Offset(plotLeft, y), Offset(plotRight, y), strokeWidth = 1f)
            val layout = measurer.measure(r.label, TextStyle(color = colors.textSecondary, fontSize = 11.sp))
            drawText(layout, topLeft = Offset(plotLeft + 4.dp.toPx(), y - layout.size.height - 2.dp.toPx()))
        }
        drawLine(colors.axis, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), strokeWidth = 1f)
        xLabels(xLabels, ::xCenter, plotBottom, colors, measurer)
    }
}

/**
 * Sélection au toucher (re-toucher = désélectionner) et au glisser horizontal,
 * sur toute la hauteur du graphique : le doigt vise une date, jamais un trait de 2 px.
 */
private fun Modifier.selectionInput(
    count: Int,
    axisLeft: Dp,
    centered: Boolean,
    current: () -> Int?,
    onSelect: (Int?) -> Unit,
): Modifier {
    fun PointerInputScope.index(x: Float): Int {
        val left = axisLeft.toPx()
        val right = size.width - 8.dp.toPx()
        return if (centered) {
            ((x - left) / ((right - left) / count)).toInt().coerceIn(0, count - 1)
        } else {
            nearestIndex(x, left, right - left, count)
        }
    }
    return this
        .pointerInput(count) {
            detectTapGestures(onTap = { offset ->
                val i = index(offset.x)
                onSelect(if (current() == i) null else i)
            })
        }
        .pointerInput(count + 10_000) {
            detectHorizontalDragGestures(
                onDragStart = { onSelect(index(it.x)) },
                onHorizontalDrag = { change, _ -> onSelect(index(change.position.x)) },
            )
        }
}

/**
 * Carte de graphique : titre (avec ⓘ si [info] : à quoi ça sert, comment lire, quoi viser), sous-titre (verdict),
 * légende éventuelle, graphique, et vue tableau (jumeau accessible).
 */
@Composable
fun ChartCard(
    title: String,
    subtitle: String?,
    colors: ChartColors,
    legend: List<LegendItem> = emptyList(),
    table: Pair<List<String>, List<List<String>>>,
    info: String? = null,
    chart: @Composable () -> Unit,
) {
    var showTable by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface, KShapes.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (info != null) InfoToggle(showInfo, colors) { showInfo = !showInfo }
            IconButton(onClick = { fullscreen = true }) {
                Icon(Icons.Filled.Fullscreen, contentDescription = "Plein écran : $title", tint = colors.textSecondary)
            }
        }
        // Verdict d'une ligne sous le titre ; les précisions suivantes s'ouvrent avec l'explication (ⓘ).
        val lines = subtitle?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val lead = if (info != null) lines.take(1) else lines
        lead.forEach { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
        if (info != null && showInfo) {
            lines.drop(1).forEach { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
            InfoPanel(info, colors)
        }
        if (legend.size >= 2) Legend(legend, colors)
        if (showTable) DataTable(table.first, table.second, colors) else chart()
        TextButton(onClick = { showTable = !showTable }) {
            Text(if (showTable) "Voir le graphique" else "Voir le tableau", fontSize = 12.sp)
        }
    }
    if (fullscreen) FullscreenChart(title, subtitle, colors, legend, onClose = { fullscreen = false }, chart = chart)
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Graphique en plein écran, en paysage le temps de l'affichage (orientation d'avant rendue à la fermeture) : tracé
 * agrandi à la hauteur disponible, mêmes interactions (toucher, glisser), mêmes commandes que dans la carte.
 */
@Composable
private fun FullscreenChart(
    title: String,
    subtitle: String?,
    colors: ChartColors,
    legend: List<LegendItem>,
    onClose: () -> Unit,
    chart: @Composable () -> Unit,
) {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val activity = context.activity()
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { if (activity != null && before != null) activity.requestedOrientation = before }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // En-tête compact (titre et légende sur une ligne, verdict sur une ligne) : la hauteur restante va au tracé.
        // Zone sûre explicite : ni la barre de navigation ni l'encoche ne cachent les dates de l'axe.
        Column(Modifier.fillMaxSize().background(colors.surface).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Box(Modifier.weight(1f)) { if (legend.size >= 2) Legend(legend, colors) }
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.FullscreenExit, contentDescription = "Quitter le plein écran", tint = colors.textSecondary)
                }
            }
            subtitle?.let { Text(it, color = colors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
                // Lecture au-dessus du tracé (deux lignes de texte, qui suivent la taille de police) et dates dessous ;
                // les commandes propres au graphique (puces, légende du bas) restent accessibles en faisant défiler.
                val chrome = AXIS_BOTTOM + 16.dp + with(LocalDensity.current) { 48.sp.toDp() }
                val plot = (maxHeight - chrome).coerceAtLeast(100.dp)
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    CompositionLocalProvider(LocalChartHeight provides plot) { chart() }
                }
            }
        }
    }
}

@Composable
private fun DataTable(headers: List<String>, rows: List<List<String>>, colors: ChartColors) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            headers.forEach { Text(it, Modifier.weight(1f), color = colors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        }
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                row.forEach { cell ->
                    Text(cell, Modifier.weight(1f), color = colors.textPrimary, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                }
            }
        }
    }
}

/**
 * Tuile chiffre : libellé, valeur, delta signé coloré selon que la hausse est bonne ou non. Le ⓘ ([onInfo]) ne fait
 * que basculer : l'explication s'affiche sous la rangée de tuiles, sur toute la largeur ([TileInfoPanel]).
 */
@Composable
fun StatTile(
    label: String,
    value: String,
    delta: String?,
    deltaGood: Boolean?,
    colors: ChartColors,
    modifier: Modifier = Modifier,
    infoOpen: Boolean = false,
    onInfo: (() -> Unit)? = null,
) {
    Column(
        modifier
            .background(colors.surface, KShapes.card)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = colors.textSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
            if (onInfo != null) InfoToggle(infoOpen, colors, onInfo) else Spacer(Modifier.height(32.dp))
        }
        Text(value, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
        delta?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = when (deltaGood) {
                    true -> colors.good
                    false -> colors.bad
                    null -> colors.textSecondary
                },
            )
        }
    }
}

/** Explication d'une tuile, sur toute la largeur sous sa rangée : titre de la tuile, rubriques, fermeture. */
@Composable
fun TileInfoPanel(label: String, info: String, colors: ChartColors, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface, KShapes.card)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
            InfoToggle(true, colors, onClose)
        }
        Box(Modifier.padding(end = 10.dp)) { InfoPanel(info, colors) }
    }
}

/** Carte sans graphique : titre (avec ⓘ si [info]), verdict, puis contenu libre. */
@Composable
fun TextCard(title: String, subtitle: String?, colors: ChartColors, info: String? = null, content: @Composable () -> Unit = {}) {
    var showInfo by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface, KShapes.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (info != null) InfoToggle(showInfo, colors) { showInfo = !showInfo }
        }
        if (showInfo && info != null) InfoPanel(info, colors)
        subtitle?.let { Text(it, color = colors.textSecondary, fontSize = 12.sp) }
        content()
    }
}

/** Accent des intitulés d'explication : la Craie du thème. */
private val InfoAccent = KColors.Accent

/** Petit bouton ⓘ : discret fermé, en accent ouvert. */
@Composable
fun InfoToggle(open: Boolean, colors: ChartColors, onClick: () -> Unit) {
    // Cible tactile de 48 dp (icône de 18 dp).
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            if (open) Icons.Filled.Info else Icons.Outlined.Info,
            contentDescription = if (open) "Masquer l'explication" else "Comprendre",
            tint = if (open) InfoAccent else colors.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Explication ⓘ en rubriques (« À quoi ça sert », « Comment lire », « Quoi viser ») : intitulés en petites capitales
 * dans l'accent, texte petit et peu contrasté, sur un fond à peine distinct de la carte.
 */
@Composable
fun InfoPanel(info: String, colors: ChartColors) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.grid.copy(alpha = 0.5f), KShapes.field)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        com.timot.coroscoach.agent.DashboardText.infoSections(info).forEach { (label, text) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                label?.let {
                    Text(
                        it.uppercase(),
                        color = InfoAccent.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                }
                Text(text, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

/** Ligne d'un graphique en barres horizontales : libellé, valeur (longueur de la barre) et valeur affichée. */
data class HBar(val label: String, val value: Float, val valueText: String)

/**
 * Barres horizontales d'une seule série (une couleur), triées par l'appelant. Chaque barre porte sa valeur
 * en texte : la lecture ne dépend jamais de la couleur. Extrémité arrondie 4 dp, ancrée à gauche.
 */
@Composable
fun HorizontalBars(items: List<HBar>, color: Color, colors: ChartColors) {
    val max = items.maxOfOrNull { it.value }?.takeIf { it > 0f }
    if (items.isEmpty()) {
        Text("Pas encore de données sur la période.", color = colors.textSecondary, fontSize = 13.sp)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.label, Modifier.width(118.dp), color = colors.textPrimary, fontSize = 12.sp)
                Box(Modifier.weight(1f).height(12.dp)) {
                    val fraction = if (max == null) 0f else (item.value / max).coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(12.dp)
                                .background(color, RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
                        )
                    } else {
                        Box(Modifier.width(2.dp).height(12.dp).background(colors.axis))
                    }
                }
                Text(
                    item.valueText,
                    Modifier.padding(start = 8.dp).width(92.dp),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}
