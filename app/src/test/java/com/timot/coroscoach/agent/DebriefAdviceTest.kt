package com.timot.coroscoach.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebriefAdviceTest {
    @Test
    fun `conseil selon la seance, la decision reste a l'athlete`() {
        assertNull(DebriefAdvice.hint(keySession = false, rpe = 5, pain = false))
        assertTrue(DebriefAdvice.hint(keySession = true, rpe = 5, pain = false)!!.startsWith("Séance clé"))
        assertTrue(DebriefAdvice.hint(keySession = false, rpe = 8, pain = false)!!.startsWith("Effort très élevé"))
        assertEquals("Douleur signalée : analyse conseillée.", DebriefAdvice.hint(keySession = true, rpe = 9, pain = true))
    }
}
