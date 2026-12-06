package com.timot.coroscoach.agent

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Lectures COROS simultanées d'une synchro, au plus : assez pour ne plus attendre en série, sans rafale. */
const val COROS_PARALLEL = 4

/** [block] sur chaque élément, [COROS_PARALLEL] à la fois au plus, dans l'ordre de la liste. */
internal suspend fun <T, R> List<T>.mapInParallel(block: suspend (T) -> R): List<R> {
    val gate = Semaphore(COROS_PARALLEL)
    return coroutineScope { map { item -> async { gate.withPermit { block(item) } } }.awaitAll() }
}
