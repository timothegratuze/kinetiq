package com.timot.coroscoach.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [runCatching] pour du code suspendu : l'annulation de la coroutine en cours (tâche arrêtée, écran quitté) n'est
 * jamais avalée, elle remonte. Une CancellationException venue d'ailleurs (délai d'un `withTimeout` interne,
 * requête annulée par une librairie) reste un échec ordinaire.
 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: Throwable) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        Result.failure(e)
    }
