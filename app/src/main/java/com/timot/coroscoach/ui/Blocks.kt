package com.timot.coroscoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.timot.coroscoach.ui.theme.KShapes
import com.timot.coroscoach.ui.theme.NumberStyle
import com.timot.coroscoach.ui.theme.OverlineStyle
import com.timot.coroscoach.ui.theme.Space

/*
 * Briques de mise en page communes aux écrans. Règles : un bloc de tête par écran (la réponse à la question du
 * moment), un seul bouton plein, le secondaire en liste groupée ou replié, les couleurs du thème seulement.
 */

/** Forme des blocs de contenu. */
internal val CardShape = KShapes.card

/** Bloc de contenu : carte à peine relevée sur le fond noir, coins de 20 dp ; cliquable en entier si [onClick]. */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    spacing: Dp = 6.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .padding(horizontal = Space.cardH, vertical = Space.cardV),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * Titre de section KINÉTIQ : petites capitales espacées, discrètes. Il remplace le titre de la section ; jamais
 * au-dessus d'un autre titre.
 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text.uppercase(), style = OverlineStyle, color = color, modifier = modifier.semantics { heading() })
}

/**
 * Libellé d'un mot dans une place comptée (onglet, barre du bas, échelle du journal) : avec une grande taille de police,
 * il rétrécit jusqu'à tenir sur une ligne au lieu d'être coupé (« Courbatur-es »).
 */
@Composable
fun FitLabel(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current) {
    Text(
        text,
        modifier,
        style = style,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

/** Petit libellé au-dessus d'une valeur ou d'un groupe. */
@Composable
fun BlockLabel(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = color, modifier = modifier)
}

/** Tuile chiffrée : libellé (à la couleur du domaine), valeur en grand, jauge fine et précision facultatives. */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    caption: String? = null,
    fraction: Float? = null,
) {
    Column(
        modifier.clip(KShapes.tile).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = Space.l, vertical = Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = color)
        Text(value, style = NumberStyle, color = MaterialTheme.colorScheme.onSurface)
        fraction?.let { f ->
            // Piste à 16 % : le domaine reste lisible sans aplat vif.
            Box(Modifier.fillMaxWidth().height(4.dp).background(color.copy(alpha = 0.16f), CircleShape)) {
                Box(Modifier.fillMaxWidth(f.coerceIn(0.02f, 1f)).fillMaxHeight().background(color, CircleShape))
            }
        }
        caption?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Rangée de tuiles de même hauteur : chaque tuile reçoit `Modifier.weight(1f).fillMaxHeight()`. */
@Composable
fun TileRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.s), content = content)
}

/**
 * Ligne d'une liste groupée (dans un [SectionCard]) : titre et précision à gauche, valeur ou [trailing] à droite.
 * Cliquable si [onClick] (chevron ajouté quand il n'y a pas de [trailing]) ; 48 dp de haut au moins.
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    value: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = Space.touch).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            caption?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        value?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = valueColor, textAlign = TextAlign.End) }
        trailing?.invoke()
        if (onClick != null && trailing == null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Filet entre deux [ListRow] d'un même bloc. */
@Composable
fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** Bloc repliable : titre, précision et chevron ; le contenu s'affiche dessous une fois ouvert. */
@Composable
fun CollapsibleCard(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    initiallyOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable(title) { mutableStateOf(initiallyOpen) }
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = if (open) "Replier" else "Déplier") { open = !open }
                .heightIn(min = 56.dp).padding(horizontal = Space.cardH, vertical = Space.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                caption?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) {
            Column(
                Modifier.padding(start = Space.cardH, end = Space.cardH, bottom = Space.cardV),
                verticalArrangement = Arrangement.spacedBy(Space.s),
                content = content,
            )
        }
    }
}

/** Choix unique en puces de même largeur (2 à 4 options courtes, sur deux lignes au plus), 48 dp de haut au moins. */
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 2) },
                modifier = Modifier.weight(1f).heightIn(min = Space.touch),
            )
        }
    }
}
