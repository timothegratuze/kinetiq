package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.llm.LlmException
import com.timot.coroscoach.llm.ModelTier
import com.timot.coroscoach.llm.Msg
import com.timot.coroscoach.llm.RoutingLlmProvider
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * « Données envoyées » : le coach n'est appelable qu'avec la clé et l'accord de l'athlète ; en tâche de fond, il faut
 * en plus les analyses automatiques. Nouvelle installation : rien n'est accepté.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiConsentTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container

    @After
    fun tearDown() = runBlocking { container.settings.update { Settings() } }

    private suspend fun allowed() = container.aiAllowed(background = false) to container.aiAllowed(background = true)

    @Test
    fun `nouvelle installation - ni accord ni analyses automatiques`() {
        assertFalse(Settings().aiConsent)
        assertFalse(Settings().autoAi)
    }

    @Test
    fun `coach appelable - cle et accord, et en tache de fond les analyses automatiques en plus`() = runBlocking {
        container.settings.update { it.copy(aiConsent = true, autoAi = true) }
        // Sans clé : jamais, même avec les accords.
        assertEquals(false to false, allowed())
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        assertEquals(true to true, allowed())
        // Analyses automatiques coupées : le coach répond quand on lui écrit, les tâches de fond se taisent.
        container.settings.update { it.copy(autoAi = false) }
        assertEquals(true to false, allowed())
        // Accord retiré : plus rien, même si le réglage des analyses automatiques était resté coché.
        container.settings.update { it.copy(aiConsent = false, autoAi = true) }
        assertEquals(false to false, allowed())
        // COROS non connecté : les tâches qui en dépendent ne sont pas prêtes non plus.
        assertFalse(container.isReady(background = true))
    }

    @Test
    fun `accord retire - le routage refuse l'appel, d'ou qu'il vienne`() = runBlocking {
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        container.settings.update { it.copy(aiConsent = false) }
        try {
            container.llm.chat(ModelTier.MAIN, listOf(Msg.user("bonjour")), emptyList())
            fail("attendu : refus faute d'accord")
        } catch (e: LlmException) {
            assertEquals(RoutingLlmProvider.CONSENT_MISSING, e.message)
        }
        assertEquals(0, app.coros.count("llm"))
    }
}
