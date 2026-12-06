package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/**
 * Pastille « Coach » de la barre du haut (Plan, Suivi, Courses, Moi) : toujours au même endroit, ne masque aucun
 * contenu ; la discussion ouverte reçoit les données de l'écran.
 */
@Composable
fun AskCoachPill(onClick: () -> Unit) {
    // Pastille tonale neutre : la Craie reste réservée à l'action principale de l'écran.
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        modifier = Modifier.padding(end = 8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
        Text("Coach", Modifier.padding(start = 6.dp))
    }
}

/**
 * Champ de question en tête de l'accueil : la question part directement au coach, et le champ repart vide. Chaque envoi
 * recrée le champ (nouvelle saisie pour le clavier) : le mot en cours, que le clavier réécrit parfois après coup quand
 * l'écran perd le focus en ouvrant la discussion, tombe dans l'ancien champ, abandonné.
 */
@Composable
fun AskCoachField(onSend: (String) -> Unit) {
    var sent by rememberSaveable { mutableIntStateOf(0) }
    key(sent) {
        var text by rememberSaveable { mutableStateOf("") }
        val focus = LocalFocusManager.current
        fun send() {
            val question = text.trim()
            if (question.isEmpty()) return
            onSend(question)
            focus.clearFocus()
            sent++
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Pose ta question au coach…") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null) },
            trailingIcon = {
                IconButton(enabled = text.isNotBlank(), onClick = ::send) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Envoyer au coach") }
            },
            shape = RoundedCornerShape(28.dp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
