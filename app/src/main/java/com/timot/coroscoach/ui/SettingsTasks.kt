package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.ui.charts.InfoPanel
import com.timot.coroscoach.ui.charts.InfoToggle
import com.timot.coroscoach.ui.charts.chartColors

/** Titre d'une section de réglages ; [help] (texte long) reste replié derrière le bouton ⓘ. */
@Composable
internal fun SectionTitle(title: String, help: String? = null) {
    var open by remember { mutableStateOf(false) }
    val colors = chartColors()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (help != null) InfoToggle(open, colors) { open = !open }
        }
        if (help != null && open) InfoPanel(help, colors)
    }
}

/** Ligne d'interrupteur : titre (et précision) à gauche, interrupteur à droite ; [description] est lue par l'accessibilité. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    caption: String? = null,
    description: String = title,
    /** Faux : l'interrupteur est grisé et annoncé désactivé (réglage qui dépend d'un autre). */
    enabled: Boolean = true,
) {
    ListRow(
        title = title,
        caption = caption,
        trailing = {
            Switch(modifier = Modifier.semantics { contentDescription = description }, checked = checked, onCheckedChange = onChange, enabled = enabled)
        },
    )
}

/** Ligne de réglage d'une heure : libellé à gauche, champs numériques à droite. */
@Composable
internal fun TimeRow(label: String, fields: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
        fields()
    }
}

private fun toggleAutomation(st: SettingsState, checkIn: Boolean? = null, weekly: Boolean? = null) = st.applyNow {
    it.copy(checkInEnabled = checkIn ?: it.checkInEnabled, weeklyEnabled = weekly ?: it.weeklyEnabled)
}

/** Rendez-vous du coach : check-in, tâche du soir, bilans. Appelé dans un bloc ; sections séparées par un filet. */
@Composable
internal fun TaskSettings(st: SettingsState) {
    CheckInSection(st)
    RowDivider()
    EveningSection(st)
    RowDivider()
    ReviewsSection(st)
    RowDivider()
    WeekBriefSection(st)
    RowDivider()
    MonthlySection(st)
}

@Composable
private fun CheckInSection(st: SettingsState) {
    val s = st.s
    SectionTitle(
        "Check-in du matin",
        help = "Lecture COROS et question sur ton ressenti, sans IA. Une seule alerte faible et une séance clé écrite par l'app : séance allégée de 25 % " +
            "proposée sans IA (Appliquer / Garder). Le coach n'est appelé que pour les autres signaux anormaux ou si tu réponds « Fatigué / douleur ».",
    )
    SwitchRow("Activé", s.checkInEnabled, { v -> toggleAutomation(st, checkIn = v) }, description = "Check-in du matin")
    TimeRow("Heure") {
        NumberField(s.checkInHour, 0..23) { v -> st.applyNow { it.copy(checkInHour = v) } }
        Text(" h ")
        NumberField(s.checkInMinute, 0..59) { v -> st.applyNow { it.copy(checkInMinute = v) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EveningSection(st: SettingsState) {
    val s = st.s
    SectionTitle(
        "Tâche du soir",
        help = "Un seul réveil du téléphone, sans IA : séances du jour, courses du calendrier COROS, météo du lendemain " +
            "(une seule notification « Demain ») et, le dimanche, envoi au coach du brief de la semaine s'il n'est pas parti. " +
            "L'agenda est lu au brief du dimanche.",
    )
    TimeRow("Chaque soir à") {
        NumberField(s.debriefHour, 0..23) { v -> st.applyNow { it.copy(debriefHour = v) } }
        Text(" h")
    }
    SwitchRow(
        "Débrief des séances course et vélo",
        s.debriefEnabled,
        { v -> st.applyNow { it.copy(debriefEnabled = v) } },
        caption = "RPE demandé après la séance ; salle, padel et autres ignorés",
    )
    if (s.debriefEnabled) {
        Text("Analyse IA après le RPE", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !s.debriefAll,
                onClick = { st.applyNow { it.copy(debriefAll = false) } },
                label = { Text("Me demander à chaque séance") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = s.debriefAll,
                onClick = { st.applyNow { it.copy(debriefAll = true) } },
                label = { Text("Toujours, sans demander") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    SwitchRow(
        "Courses du calendrier et briefing à J-2",
        s.racePrepEnabled,
        { v -> st.applyNow { it.copy(racePrepEnabled = v) } },
        caption = "Lues dans le calendrier COROS ; briefing IA, sauf priorité C",
        description = "Courses du calendrier et briefing à J-2",
    )
    SwitchRow(
        "Météo la veille d'une séance clé",
        s.keyWeatherEnabled,
        { v -> st.applyNow { it.copy(keyWeatherEnabled = v) } },
        caption = "Chaleur et allures corrigées, pluie, vent, meilleur créneau",
    )
    SwitchRow(
        "Séance clé non faite",
        s.missedEnabled,
        { v -> st.applyNow { it.copy(missedEnabled = v) } },
        caption = "Le soir, proposer de l'adapter avec le coach",
    )
    if (s.keyWeatherEnabled) {
        TimeRow("Début habituel en semaine à") {
            NumberField(s.keySlotWeekdayHour, 5..21) { v -> st.persistNow { it.copy(keySlotWeekdayHour = v) } }
            Text(" h")
        }
        TimeRow("Début habituel le week-end à") {
            NumberField(s.keySlotWeekendHour, 5..21) { v -> st.persistNow { it.copy(keySlotWeekendHour = v) } }
            Text(" h")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewsSection(st: SettingsState) {
    val s = st.s
    Text("Bilans", style = MaterialTheme.typography.titleMedium)
    Text(
        "Le bilan hebdo et le bilan du mois appellent le modèle principal (un appel chacun).",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SwitchRow("Bilan hebdo", s.weeklyEnabled, { v -> toggleAutomation(st, weekly = v) })
    // Deux horaires pour un seul bilan : dire lequel compte quand le brief de la semaine est activé.
    if (s.weeklyEnabled && s.planningEnabled) {
        Text(
            "Avec le brief de la semaine, le bilan hebdo est fait une seule fois, avec lui, le dimanche à ${s.planningHour} h. " +
                "Le jour et l'heure ci-dessous servent à l'export automatique et au ménage, et de filet si le brief n'a pas pu faire le bilan.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    TimeRow("Heure du bilan hebdo") {
        NumberField(s.weeklyHour, 0..23) { v -> st.applyNow { it.copy(weeklyHour = v) } }
        Text(" h")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DAYS.forEachIndexed { index, day ->
            FilterChip(
                selected = s.weeklyDay == index + 1,
                onClick = { st.applyNow { it.copy(weeklyDay = index + 1) } },
                label = { Text(day) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun WeekBriefSection(st: SettingsState) {
    val s = st.s
    SectionTitle(
        "Brief de la semaine",
        help = "Le dimanche, avec une charpente active : bilan hebdo fait juste avant (s'il est activé, au lieu de son heure), agenda de la semaine lu une fois, " +
            "une seule notification « Semaine prochaine » à relire et modifier (type de semaine, jours, agenda, notes), puis envoi au coach, bilan joint, " +
            "qui génère les séances. Sans envoi, le brief part tel quel à 22 h.",
    )
    SwitchRow("Activé", s.planningEnabled, { v -> st.applyNow { it.copy(planningEnabled = v) } }, description = "Brief de la semaine")
    TimeRow("Le dimanche à") {
        NumberField(s.planningHour, 0..23) { v -> st.applyNow { it.copy(planningHour = v) } }
        Text(" h")
    }
}

@Composable
private fun MonthlySection(st: SettingsState) {
    val s = st.s
    SwitchRow(
        "Bilan du mois",
        s.monthlyEnabled,
        { v -> st.applyNow { it.copy(monthlyEnabled = v) } },
        caption = "Bilan du mois écoulé, début du mois à ${s.weeklyHour} h",
    )
}
