package com.timot.coroscoach.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureStoreTest {
    @Test
    fun `seul un trousseau orphelin de sa cle maitre est considere perdu`() {
        assertTrue(SecureStore.keysetLost(masterKeyExists = false, keysetExists = true))
        // Clé maître présente (erreur passagère) ou premier lancement : rien n'est effacé.
        assertFalse(SecureStore.keysetLost(masterKeyExists = true, keysetExists = true))
        assertFalse(SecureStore.keysetLost(masterKeyExists = false, keysetExists = false))
    }
}
