package com.timot.coroscoach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.time.LocalDate

/**
 * Date du jour pour un écran : relue à chaque retour dans l'app, pour qu'un écran resté ouvert la veille
 * n'affiche pas le journal, le check-in ou les courses d'hier.
 */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = LocalDate.now()
        if (now != today) today = now
    }
    return today
}
