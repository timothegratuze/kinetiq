package com.timot.coroscoach.data

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.timot.coroscoach.work.RunTracker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStoreException

/** Keystore indisponible : erreur retentée, jamais « secret absent » (COROS non connecté, clé manquante). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecureStoreReadTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val aead: Aead = run {
        AeadConfig.register()
        KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    @Test
    fun `keystore en panne une fois, erreur typee puis lecture normale`() = runBlocking {
        var failures = 0
        val store = SecureStore(context, fileName = "secure-test-transient") {
            if (failures-- > 0) throw KeyStoreException("Keystore occupé") else aead
        }
        store.put(SecureStore.COROS_TOKENS, "jetons")
        failures = 1
        try {
            store.get(SecureStore.COROS_TOKENS)
            fail("une erreur Keystore ne doit pas passer pour un secret absent")
        } catch (e: SecretUnavailableException) {
            // La tâche réessaie au lieu de s'arrêter en succès sur « COROS non connecté ».
            val result = RunTracker(context, "Test").error(e, attempt = 0)
            assertTrue(result is ListenableWorker.Result.Retry)
        }
        assertEquals("jetons", store.get(SecureStore.COROS_TOKENS))
    }

    @Test
    fun `secret absent ou illisible pour de bon, null`() = runBlocking {
        val store = SecureStore(context, fileName = "secure-test-absent") { aead }
        assertNull(store.get(SecureStore.LLM_API_KEY))
        // Chiffré par un autre trousseau : l'app redemande la clé au lieu de rester bloquée.
        var current = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        val other = SecureStore(context, fileName = "secure-test-other") { current }
        other.put(SecureStore.LLM_API_KEY, "cle")
        current = aead
        assertNull(other.get(SecureStore.LLM_API_KEY))
    }
}
