package com.timot.coroscoach.testutil

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.auth.CorosAuth
import com.timot.coroscoach.auth.LoopbackReceiver
import com.timot.coroscoach.data.SecureStore
import io.ktor.client.engine.mock.MockEngine
import kotlinx.serialization.json.Json
import java.security.KeyStoreException

/**
 * Application des tests Robolectric (robolectric.properties) : Keystore remplacé par une clé Tink en mémoire,
 * réseau remplacé par [coros], aucune tâche de démarrage.
 */
class TestCoachApp : CoachApp() {
    /** Faux serveur COROS de ce test (une application neuve par test). */
    val coros = FakeCoros()

    /** Vrai : le Keystore refuse de déchiffrer (verrouillé, occupé). */
    @Volatile
    var keystoreDown = false

    /** Horloge de l'app : heure réelle sauf si le test la fixe. */
    val clock = TestClock()

    override fun createContainer() = AppContainer(
        this,
        secure = SecureStore(this, fileName = "secure-test") {
            if (keystoreDown) throw KeyStoreException("Keystore indisponible") else aead
        },
        engine = MockEngine { request -> coros.handle(this, request) },
        clock = clock,
        // Pas d'attente réelle avant le nouvel essai d'une lecture COROS.
        corosRetryDelayMs = { 0L },
    ).also { c ->
        // App « configurée » par défaut : envoi des données accepté, analyses automatiques activées. Les tests du
        // consentement retirent eux-mêmes ces accords.
        kotlinx.coroutines.runBlocking { c.settings.update { it.copy(aiConsent = true, autoAi = true) } }
    }

    override fun startUp() = Unit

    /** Session COROS enregistrée (région Europe) : jeton [accessToken] valable [validForMs]. */
    suspend fun connectCoros(accessToken: String = "at-old", refreshToken: String? = "rt-1", validForMs: Long = 3_600_000) {
        val json = Json
        container.secure.put(
            SecureStore.COROS_CLIENT,
            json.encodeToString(
                CorosAuth.RegisteredClient.serializer(),
                CorosAuth.RegisteredClient(FakeCoros.BASE, "client-1", redirectUris = LoopbackReceiver.REDIRECT_URIS),
            ),
        )
        container.secure.put(
            SecureStore.COROS_TOKENS,
            json.encodeToString(
                CorosAuth.TokenSet.serializer(),
                CorosAuth.TokenSet(FakeCoros.BASE, accessToken, refreshToken, System.currentTimeMillis() + validForMs),
            ),
        )
    }

    suspend fun storedTokens(): CorosAuth.TokenSet? =
        container.secure.get(SecureStore.COROS_TOKENS)?.let { Json.decodeFromString(CorosAuth.TokenSet.serializer(), it) }

    companion object {
        private val aead: Aead by lazy {
            AeadConfig.register()
            KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }
}
