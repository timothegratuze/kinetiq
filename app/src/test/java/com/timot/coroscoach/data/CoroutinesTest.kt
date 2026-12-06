package com.timot.coroscoach.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** runCatching pour du code suspendu : l'annulation remonte, le reste devient un échec. */
class CoroutinesTest {
    @Test
    fun `erreur ordinaire, echec`() = runBlocking {
        assertTrue(runCatchingCancellable { error("COROS indisponible") }.isFailure)
        assertEquals(3, runCatchingCancellable { 3 }.getOrNull())
    }

    @Test
    fun `coroutine annulee, l'annulation n'est pas avalee`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var after = false
        val job = launch {
            runCatchingCancellable {
                started.complete(Unit)
                awaitCancellation()
            }
            // Avec runCatching, la suite s'exécuterait après l'arrêt.
            after = true
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(after)
    }

    @Test
    fun `delai d'un withTimeout interne, echec ordinaire`() = runBlocking {
        val result = runCatchingCancellable { withTimeout(10) { awaitCancellation() } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        // Et dans un withTimeoutOrNull englobant, le délai remonte jusqu'à lui.
        assertNull(withTimeoutOrNull(10) { runCatchingCancellable { awaitCancellation() }; "suite exécutée" })
    }
}
