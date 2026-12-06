package com.timot.coroscoach.mcp

import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Session partagée par des appels parallèles (instantané : une dizaine d'appels COROS à la fois). Un appel en échec ne
 * ferme que la session qu'il a utilisée (compare-and-reset) : jamais celle qu'un autre appel vient de recréer, d'où une
 * seule reconnexion après une coupure au lieu d'une rafale.
 */
class SharedSession<T : Any>(
    private val open: suspend () -> T,
    private val close: suspend (T) -> Unit,
) {
    private val mutex = Mutex()
    private var current: T? = null

    suspend fun get(): T = mutex.withLock { current ?: open().also { current = it } }

    /** Ferme [used] s'il est encore la session courante ; faux si un autre appel l'a déjà remplacée. */
    suspend fun reset(used: T): Boolean = mutex.withLock {
        if (current !== used) return@withLock false
        current = null
        runCatchingCancellable { close(used) }
        true
    }

    /** Fermeture voulue (déconnexion, changement de région) : la prochaine demande rouvre une session. */
    suspend fun resetAll() = mutex.withLock {
        current?.let { runCatchingCancellable { close(it) } }
        current = null
    }
}
