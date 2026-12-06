package com.timot.coroscoach.mcp

import org.junit.Assert.assertNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.agent.ContextSnapshot
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.auth.CorosAuth
import com.timot.coroscoach.data.db.CoachDatabase
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** Coupure réseau pendant des appels COROS parallèles : une reconnexion, un renouvellement, un lot d'appels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedSessionTest {
    private class Session(val n: Int)

    @Test
    fun `9 appels paralleles et une coupure, une seule fermeture et une seule reconnexion`() = runBlocking {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val sessions = SharedSession(open = { delay(20); Session(opened.incrementAndGet()) }, close = { closed.incrementAndGet() })
        val used = (1..9).map { async { sessions.get() } }.awaitAll()
        assertTrue(used.all { it === used.first() })
        // Les 9 appels échouent sur la même session : seul le premier la ferme.
        val resets = (1..9).map { async { sessions.reset(used.first()) } }.awaitAll()
        assertEquals(1, resets.count { it })
        assertEquals(1, closed.get())
        val again = (1..9).map { async { sessions.get() } }.awaitAll()
        assertEquals(2, opened.get())
        // Un appel en retard sur l'ancienne session ne ferme pas la nouvelle.
        assertFalse(sessions.reset(used.first()))
        assertTrue(again.all { it.n == 2 })
    }

    @Test
    fun `401 recu par plusieurs appels, un seul renouvellement du jeton`() {
        val now = 1_000_000L
        val tokens = CorosAuth.TokenSet(baseUrl = "https://mcpeu.coros.com", accessToken = "neuf", expiresAt = now + 3_600_000)
        // Le jeton refusé (« ancien ») a déjà été renouvelé par un autre appel : pas de second renouvellement.
        assertFalse(CorosAuth.needsRefresh(tokens, forceRefresh = true, staleToken = "ancien", now = now))
        assertTrue(CorosAuth.needsRefresh(tokens, forceRefresh = true, staleToken = "neuf", now = now))
        assertFalse(CorosAuth.needsRefresh(tokens, forceRefresh = false, staleToken = null, now = now))
        assertTrue(CorosAuth.needsRefresh(tokens.copy(expiresAt = now + 30_000), forceRefresh = false, staleToken = null, now = now))
    }

    @Test
    fun `deux demandes d'instantane simultanees, un seul lot d'appels COROS`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
        val mcp = (ApplicationProvider.getApplicationContext<android.content.Context>() as CoachApp).container.mcp
        val batches = AtomicInteger()
        val snapshot = ContextSnapshot(mcp, db, collector = {
            batches.incrementAndGet()
            delay(100)
            mapOf(SnapshotSection.RECOVERY to "Recovery: 92%")
        })
        val results = listOf(async { snapshot.refresh() }, async { snapshot.refresh() }).awaitAll()
        assertEquals(1, batches.get())
        assertEquals(results[0], results[1])
        // Après une écriture COROS, l'instantané est relu.
        snapshot.invalidate()
        snapshot.refresh()
        assertEquals(2, batches.get())
        db.close()
    }

    @Test
    fun `ecriture COROS pendant une lecture de l'instantane - lecture rendue mais pas gardee`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java).allowMainThreadQueries().build()
        val mcp = (ApplicationProvider.getApplicationContext<android.content.Context>() as CoachApp).container.mcp
        val batches = AtomicInteger()
        val reading = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val snapshot = ContextSnapshot(mcp, db, collector = {
            if (batches.incrementAndGet() == 1) {
                reading.complete(Unit)
                release.await()
            }
            mapOf(SnapshotSection.RECOVERY to "Recovery: 92%")
        })
        val first = async { snapshot.refresh() }
        reading.await()
        snapshot.invalidate()
        release.complete(Unit)
        assertEquals(mapOf(SnapshotSection.RECOVERY to "Recovery: 92%"), first.await())
        assertNull(db.snapshots().get())
        snapshot.refresh()
        assertEquals(2, batches.get())
        db.close()
    }
}
