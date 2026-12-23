package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.StrengthEntry
import com.timot.coroscoach.agent.StrengthRecords
import com.timot.coroscoach.agent.plainText
import com.timot.coroscoach.data.runCatchingCancellable
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.timot.coroscoach.ui.theme.KColors
import com.timot.coroscoach.ui.theme.Space

private val SHORT_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)

private fun kg(v: Double) = String.format(Locale.FRENCH, if (v % 1.0 == 0.0) "%.0f" else "%.1f", v)

private fun lift(l: StrengthRecords.Lift) =
    StrengthRecords.setLabel(l.reps, l.kg) + (l.rpe?.let { " à RPE ${StrengthEntry.rpeText(it)}" } ?: "") + " · ${l.date.format(SHORT_DATE)}"

internal fun filterRecords(records: List<StrengthRecords.Exercise>, query: String): List<StrengthRecords.Exercise> {
    val needle = plainText(query.trim())
    if (needle.isEmpty()) return records
    return records.filter { plainText(it.name).contains(needle) }
}

/**
 * Meilleures performances par exercice (toutes les séances en base), à regarder à la salle : cible du jour, la même que
 * la séance en salle, 1RM estimé, charge la plus lourde, meilleure charge par nombre de répétitions. Calcul local
 * ([StrengthRecords]), sans réseau.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StrengthRecordsScreen(container: AppContainer, onBack: () -> Unit, openSession: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val records by produceState<Result<List<StrengthRecords.Exercise>>?>(null, attempt) {
        value = runCatchingCancellable { StrengthRecords.load(container.db, container.settings.current(), container.today()) }
    }
    var filter by rememberSaveable { mutableStateOf("") }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mes records") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour") } },
                actions = { TextButton(onClick = openSession) { Text("Saisir") } },
            )
        },
    ) { padding ->
        val list = records?.getOrNull()
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(Space.screen),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            item {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    label = { Text("Exercice") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            records?.exceptionOrNull()?.let { e ->
                item { ErrorRetry(e.message ?: e.javaClass.simpleName, onRetry = { attempt++ }) }
            }
            if (list != null && list.isEmpty()) {
                item {
                    Text(
                        "Aucun exercice nommé pour l'instant : saisis une séance, ou déclare au coach les exercices d'une séance libre.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(filterRecords(list.orEmpty(), filter), key = { it.name }) { ex ->
                RecordCard(ex)
            }
            item {
                Text(
                    "1RM estimé par la formule d'Epley (jusqu'à 15 répétitions), une estimation. Cible : celle de « Séance en salle », d'après ta dernière séance normale. " +
                        "${kg(StrengthRecords.INCREMENT_KG)} kg de plus, ou le pas choisi pour l'exercice, si la série la plus dure était à RPE ${StrengthEntry.rpeText(StrengthRecords.PROGRESS_RPE)} ou moins " +
                        "(sous ${kg(StrengthRecords.INCREMENT_KG / StrengthRecords.MAX_STEP)} kg, une répétition de plus) ; au-dessus ou sans RPE, une répétition de plus, jusqu'à ce qu'elles valent le pas suivant ; " +
                        "à RPE 10, la même séance. Des séries plus courtes en fin d'exercice se complètent d'abord (règle de l'app).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecordCard(ex: StrengthRecords.Exercise) {
    SectionCard(spacing = Space.xs) {
        Text(ex.name, style = MaterialTheme.typography.titleMedium)
        // Groupes musculaires à la couleur du domaine Force, le reste en texte secondaire.
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = KColors.Force)) { append(ex.groups.joinToString(" + ") { it.label }) }
                append(" · ${ex.sessions} séance(s) · dernière le ${ex.lastDate.format(SHORT_DATE)}")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ex.target?.let {
            BlockLabel("Cible du jour", Modifier.padding(top = Space.s), color = MaterialTheme.colorScheme.primary)
            Text(it, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.SemiBold)
        }
        ex.bestE1rm?.let {
            BlockLabel("1RM estimé", Modifier.padding(top = Space.s))
            Text("${kg(it.e1rm)} kg — ${lift(it)}", style = Tabular)
        }
        ex.heaviest?.takeIf { it != ex.bestE1rm }?.let {
            BlockLabel("Plus lourd", Modifier.padding(top = Space.s))
            Text(lift(it), style = Tabular)
        }
        if (ex.byReps.isNotEmpty()) {
            BlockLabel("Meilleure charge par répétitions", Modifier.padding(top = Space.s))
            ex.byReps.forEach { l ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${l.reps} rép.", style = Tabular)
                    Text(
                        (if (l.kg > 0) "${kg(l.kg)} kg" else "poids du corps") + (l.rpe?.let { " · RPE ${StrengthEntry.rpeText(it)}" } ?: "") + " · ${l.date.format(SHORT_DATE)}",
                        style = Tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (ex.lastSets.isNotEmpty()) {
            BlockLabel("Dernière séance", Modifier.padding(top = Space.s))
            Text(
                ex.lastSets.joinToString(" · ") { s -> StrengthRecords.setLabel(s.reps, s.kg).replace(" rép. au poids du corps", " PDC") + (s.rpe?.let { " @${StrengthEntry.rpeText(it)}" } ?: "") },
                style = Tabular,
            )
        }
    }
}

/** Charges et répétitions à chasse fixe : les colonnes de chiffres restent alignées d'une ligne à l'autre. */
private val Tabular: TextStyle
    @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
