package com.timot.coroscoach.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val READABLE_DATE = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.FRENCH)

/**
 * Date choisie dans un calendrier, la même partout : affichée en clair, gardée en AAAA-MM-JJ ([iso]). Toucher le
 * champ ou l'icône ouvre le sélecteur ; une valeur illisible s'affiche telle quelle, à remplacer par un choix.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(
    iso: String,
    onIso: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: (@Composable () -> Unit)? = null,
) {
    var picking by remember { mutableStateOf(false) }
    val parsed = runCatching { LocalDate.parse(iso) }.getOrNull()
    if (picking) {
        // Le sélecteur compte en UTC : même repère à l'aller et au retour, pas de décalage d'un jour.
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = parsed?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { onIso(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                    picking = false
                }) { Text("Valider") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Annuler") } },
        ) { DatePicker(state = pickerState) }
    }
    val interaction = remember { MutableInteractionSource() }
    LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is PressInteraction.Release) picking = true }
    }
    OutlinedTextField(
        value = parsed?.format(READABLE_DATE) ?: iso,
        onValueChange = {},
        readOnly = true,
        interactionSource = interaction,
        label = { Text(label) },
        trailingIcon = {
            IconButton(onClick = { picking = true }) { Icon(Icons.Filled.CalendarMonth, contentDescription = "Choisir la date") }
        },
        isError = isError,
        supportingText = supportingText,
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
    )
}
