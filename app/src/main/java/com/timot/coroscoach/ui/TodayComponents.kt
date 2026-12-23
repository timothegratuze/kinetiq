package com.timot.coroscoach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.agent.GymSession
import com.timot.coroscoach.agent.TodayStatus
import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.ui.theme.NumberStyle
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.Space
import java.time.LocalDate

fun TodayStatus.Domain.color(): Color = when (this) {
    TodayStatus.Domain.RECOVERY -> KColors.Recovery
    TodayStatus.Domain.SLEEP -> KColors.Sleep
    TodayStatus.Domain.LOAD -> KColors.Load
}

fun TodayStatus.Status.color(): Color = when (this) {
    TodayStatus.Status.OPTIMAL -> KColors.Optimal
    TodayStatus.Status.FAIR -> KColors.Fair
    TodayStatus.Status.ATTENTION -> KColors.Attention
    TodayStatus.Status.UNKNOWN -> KColors.TextMuted
}

/** Anneau fin (piste + arc), valeur au centre, libellé et précision dessous. Dessiné sans image ni animation. */
@Composable
fun ScoreRing(ring: TodayStatus.Ring, modifier: Modifier = Modifier) {
    val color = ring.domain.color()
    Column(
        modifier.clearAndSetSemantics { contentDescription = ring.spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(92.dp)) {
                val stroke = 8.dp.toPx()
                val inset = stroke / 2
                val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                // Piste à 16 % : le domaine reste lisible sans aplat vif.
                drawArc(color.copy(alpha = 0.16f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                ring.fraction?.let { f ->
                    drawArc(color, -90f, 360f * f.coerceIn(0.02f, 1f), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
            Text(ring.display, style = NumberStyle, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(ring.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        ring.caption?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Tête de l'accueil : l'anneau de récupération et la phrase d'état du jour, la réponse à « comment je vais ? ». */
@Composable
fun TodayHero(today: TodayStatus.Today) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, CardShape).padding(Space.xl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        today.rings.firstOrNull { it.domain == TodayStatus.Domain.RECOVERY }?.let { ScoreRing(it) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(today.headline, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            today.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Sous la tête : les autres domaines (sommeil, charge) en tuiles de même hauteur. */
@Composable
fun StatTiles(rings: List<TodayStatus.Ring>, contributors: List<TodayStatus.Contributor> = emptyList()) {
    val others = rings.filter { it.domain != TodayStatus.Domain.RECOVERY }
    if (others.isEmpty()) return
    // La jauge reprend la part que montrait l'ancien anneau du domaine.
    TileRow {
        others.forEach { ring ->
            // Statut du contributeur du même domaine (sommeil) : dit ici, sa ligne n'est plus répétée dessous.
            val status = contributors.firstOrNull { it.domain == ring.domain }?.status?.takeIf { it != TodayStatus.Status.UNKNOWN }
            StatTile(
                // « Ratio de charge », comme dans Suivi : le mot « charge » seul désigne aussi la charge d'une séance.
                if (ring.domain == TodayStatus.Domain.LOAD) "Ratio de charge" else ring.label,
                ring.display,
                Modifier.weight(1f).fillMaxHeight(),
                color = ring.domain.color(),
                caption = listOfNotNull(ring.caption, status?.label).joinToString(" · ").ifEmpty { null },
                fraction = ring.fraction,
            )
        }
    }
}

/** Séance du jour et action principale (ressenti, journal, analyse du coach) : la réponse à « je fais quoi ? ». */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodaySessionCard(
    today: TodayStatus.Today,
    check: DailyCheckEntity?,
    /** Check-in du matin actif : le journal enregistré le lance s'il n'a pas eu lieu (« Mon check-in »). */
    checkInEnabled: Boolean,
    onJournal: () -> Unit,
    openChat: (Long) -> Unit,
    /** Tour du coach en cours sur ce check-in (analyse lancée par le journal ou le matin). */
    analyzing: Boolean = false,
    /** Muscu prévue aujourd'hui et pas encore faite : ouvre la séance en salle ; null sinon. */
    onGym: (() -> Unit)? = null,
    /** Sous les actions : lecture de COROS (« Récupérer ma séance »), rangée avec la séance du jour. */
    extra: @Composable () -> Unit = {},
) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, CardShape).padding(Space.xl),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        if (today.workouts.isNotEmpty()) {
            Text("Au programme", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // La réponse à « je fais quoi ? » : la séance du jour porte le titre de la carte.
            Text(today.workouts.joinToString(" + "), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            // Pré-activation : vide tant qu'aucun contenu n'est sourcé ou validé (TendonPrep).
            com.timot.coroscoach.agent.TendonPrep.text()?.let { prep ->
                Text("Avant la séance", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
                Text(prep, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        if (analyzing) {
            Text("Le coach analyse ton check-in…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = Space.xs))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        // Un seul bouton plein (le check-in, puis la muscu du jour) ; les autres actions en contour, renvoyées à la ligne si besoin.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(top = Space.xs)) {
            if (check == null || check.status == DailyCheckStatus.AWAITING) {
                Button(onClick = onJournal) { Text(if (checkInEnabled) "Mon check-in" else "Mon ressenti") }
                onGym?.let { OutlinedButton(onClick = it) { Text("Démarrer la muscu") } }
            } else {
                onGym?.let { Button(onClick = it) { Text("Démarrer la muscu") } }
                OutlinedButton(onClick = onJournal) { Text("Journal") }
            }
            check?.conversationId?.let { id -> OutlinedButton(onClick = { openChat(id) }) { Text("Voir l'analyse") } }
        }
        extra()
    }
}

/** Séance en salle commencée : elle passe avant tout le reste, jusqu'à son enregistrement. */
@Composable
fun GymInProgressCard(session: GymSession, today: LocalDate, onOpen: () -> Unit) {
    SectionCard(onClick = onOpen, onClickLabel = "Reprendre la séance en salle") {
        ListRow(
            title = "Séance en cours : ${session.title}",
            caption = session.progress +
                if (session.date == today.toString()) "" else " · pas encore enregistrée (commencée un autre jour)",
            trailing = { Text("Reprendre", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
        )
    }
}

/** Contributeurs du jour : valeur et statut (Optimal, Correct, À surveiller). */
@Composable
fun ContributorsCard(contributors: List<TodayStatus.Contributor>, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClickLabel = "Voir le détail", onClick = onOpen).padding(vertical = Space.m),
    ) {
        SectionTitle("Contributeurs", Modifier.padding(horizontal = Space.xl, vertical = Space.s))
        contributors.forEachIndexed { i, c ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = Space.xl), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).padding(horizontal = Space.xl, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.label, style = MaterialTheme.typography.bodyLarge)
                    c.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Text(c.value, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = Space.m))
                Box(Modifier.size(8.dp).background(c.status.color(), CircleShape))
                Text(
                    c.status.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = c.status.color(),
                    modifier = Modifier.padding(start = Space.s).width(92.dp),
                )
            }
        }
    }
}
