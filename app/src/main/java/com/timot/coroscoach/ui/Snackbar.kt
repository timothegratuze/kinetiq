package com.timot.coroscoach.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Snackbar de l'app, porté par la navigation : le message survit à la fermeture de l'écran qui l'a demandé
 * (« Séance enregistrée » après un retour) et peut proposer « Annuler ».
 */
class Snack(val host: SnackbarHostState, private val scope: CoroutineScope) {
    fun show(message: String, action: String? = null, onAction: (suspend () -> Unit)? = null) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            val result = host.showSnackbar(
                message,
                actionLabel = action,
                duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }
}

/** Absent hors de la navigation (aperçus, tests d'écran isolés) : les messages sont alors ignorés. */
val LocalSnack = staticCompositionLocalOf<Snack?> { null }
