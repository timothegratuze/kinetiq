package com.timot.coroscoach.data

import kotlinx.coroutines.delay
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/**
 * Vrai si la requête n'a pas pu partir (DNS / connexion) : la rejouer est sans risque, même pour un POST.
 * Cas typique : Android 15+ coupe le réseau d'une app en arrière-plan (ex. pendant le login COROS
 * dans le Custom Tab), ce qui se traduit par « Unable to resolve host ».
 */
fun Throwable.isConnectivityFailure(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is UnknownHostException || current is ConnectException || current is NoRouteToHostException) return true
        current = current.cause
    }
    return false
}

/** Rejoue [block] tant que la requête ne peut pas partir, jusqu'à [maxWaitMs] (le temps de revenir dans l'app). */
suspend fun <T> retryWhileOffline(maxWaitMs: Long, block: suspend () -> T): T {
    val deadline = System.currentTimeMillis() + maxWaitMs
    var wait = 1_000L
    while (true) {
        try {
            return block()
        } catch (e: Exception) {
            if (!e.isConnectivityFailure() || System.currentTimeMillis() + wait > deadline) throw e
            delay(wait)
            wait = (wait * 2).coerceAtMost(5_000L)
        }
    }
}
