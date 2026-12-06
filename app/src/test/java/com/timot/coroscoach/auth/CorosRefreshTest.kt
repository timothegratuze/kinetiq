package com.timot.coroscoach.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosRefreshTest {
    @Test
    fun `seul un jeton refuse deconnecte`() {
        assertTrue(revokes(400, """{"error": "invalid_grant", "error_description": "expired"}"""))
        assertTrue(revokes(401, """{"error":"invalid_client"}"""))
        // Quota, erreur passagère ou réponse sans motif : on garde la session et on réessaie plus tard.
        assertFalse(revokes(429, """{"error":"invalid_grant"}"""))
        assertFalse(revokes(400, """{"error":"temporarily_unavailable"}"""))
        assertFalse(revokes(401, ""))
    }
}
