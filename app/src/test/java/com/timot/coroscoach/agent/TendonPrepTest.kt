package com.timot.coroscoach.agent

import org.junit.Assert.assertNull
import org.junit.Test

class TendonPrepTest {
    @Test
    fun `aucune consigne tant que rien n'est source ni valide`() {
        assertNull(TendonPrep.text())
    }
}
