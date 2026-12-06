package com.timot.coroscoach.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/** Confirmation d'une action difficile à défaire (suppression, import, déconnexion). */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) {
                Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/**
 * Saisie en cours ([dirty]) : le retour (geste, flèche, fermeture d'un éditeur plein écran) demande confirmation
 * avant d'abandonner les modifications. Renvoie l'action « retour » à brancher sur la flèche ou `onDismissRequest`.
 */
@Composable
fun rememberDiscardGuard(dirty: Boolean, onLeave: () -> Unit): () -> Unit {
    var asking by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty) { asking = true }
    if (asking) {
        ConfirmDialog(
            title = "Abandonner tes modifications ?",
            text = "Ce que tu as saisi ne sera pas enregistré.",
            confirmLabel = "Abandonner",
            onConfirm = onLeave,
            onDismiss = { asking = false },
        )
    }
    val leave by rememberUpdatedState(onLeave)
    val isDirty by rememberUpdatedState(dirty)
    return remember { { if (isDirty) asking = true else leave() } }
}
