package com.timot.coroscoach.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyStore
import java.util.Base64

/** Clé maître du Keystore indisponible (souvent passager) : le secret existe mais ne peut pas être lu maintenant. */
class SecretUnavailableException(cause: Throwable) :
    Exception("Coffre-fort des clés indisponible (${cause.message ?: cause.javaClass.simpleName}) : nouvel essai plus tard", cause)

/**
 * Stockage chiffré des secrets (clé API LLM, tokens COROS).
 * Chiffrement AES-256-GCM via Tink, clé maître dans l'Android Keystore.
 * [aeadProvider] et [fileName] : tests seulement.
 */
class SecureStore(
    private val context: Context,
    private val fileName: String = "secure",
    private val aeadProvider: (suspend () -> Aead)? = null,
) {

    private val dataStore = PreferenceDataStoreFactory.create {
        context.preferencesDataStoreFile(fileName)
    }

    private val aeadLock = Mutex()

    @Volatile private var aeadCache: Aead? = null

    private fun manager() = AndroidKeysetManager.Builder()
        .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
        .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
        .withMasterKeyUri("android-keystore://$MASTER_KEY")
        .build()

    /**
     * Chiffrement prêt à l'emploi. Si la clé maître a disparu du Keystore alors qu'un trousseau existe (données
     * restaurées ou transférées sans le Keystore), les secrets sont perdus pour de bon : trousseau et secrets
     * illisibles sont effacés, l'app redemande clés et connexion COROS. Clé maître présente mais erreur (souvent
     * passagère) : rien n'est effacé, l'erreur remonte et le prochain appel réessaie.
     */
    private suspend fun aead(): Aead = aeadCache ?: aeadLock.withLock {
        aeadCache ?: run {
            AeadConfig.register()
            val keysetPrefs = context.getSharedPreferences(KEYSET_PREFS, Context.MODE_PRIVATE)
            // Relevé avant la tentative : Tink recrée une clé maître absente en ouvrant le trousseau.
            val hadMasterKey = masterKeyExists()
            val handle = runCatchingCancellable { manager().keysetHandle }.getOrElse { error ->
                // Un trousseau qui s'ouvre n'est jamais effacé ; seul un trousseau orphelin de sa clé l'est.
                if (!keysetLost(hadMasterKey, keysetPrefs.contains(KEYSET_NAME))) throw error
                keysetPrefs.edit().clear().commit()
                dataStore.edit { it.clear() }
                manager().keysetHandle
            }
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java).also { aeadCache = it }
        }
    }

    private fun masterKeyExists(): Boolean =
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(MASTER_KEY) }.getOrDefault(true)

    private suspend fun primitive(): Aead = aeadProvider?.invoke() ?: aead()

    /**
     * Secret déchiffré, ou null s'il est absent. Keystore indisponible : [SecretUnavailableException] (le secret n'est
     * pas déclaré absent, les tâches réessaient). Valeur illisible pour de bon (chiffrée par un autre trousseau) :
     * traitée comme absente, l'app la redemande.
     */
    suspend fun get(key: String): String? {
        val stored = dataStore.data.first()[stringPreferencesKey(key)] ?: return null
        val aead = try {
            primitive()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SecretUnavailableException(e)
        }
        return runCatchingCancellable {
            String(aead.decrypt(Base64.getDecoder().decode(stored), key.toByteArray()), Charsets.UTF_8)
        }.getOrNull()
    }

    suspend fun put(key: String, value: String?) {
        // Chiffré avant l'écriture : jamais de réinitialisation du trousseau au milieu d'une écriture.
        val encrypted = value?.let { Base64.getEncoder().encodeToString(primitive().encrypt(it.toByteArray(Charsets.UTF_8), key.toByteArray())) }
        dataStore.edit { prefs ->
            val prefKey = stringPreferencesKey(key)
            if (encrypted == null) prefs.remove(prefKey) else prefs[prefKey] = encrypted
        }
    }

    fun has(key: String): Flow<Boolean> =
        dataStore.data.map { it[stringPreferencesKey(key)] != null }

    companion object {
        private const val KEYSET_NAME = "coach_keyset"
        private const val KEYSET_PREFS = "coach_keyset_prefs"
        private const val MASTER_KEY = "coach_master_key"

        /** Trousseau présent sans sa clé maître : impossible à déchiffrer, il faut repartir de zéro. */
        internal fun keysetLost(masterKeyExists: Boolean, keysetExists: Boolean) = keysetExists && !masterKeyExists

        const val LLM_API_KEY = "llm_api_key"
        const val COROS_CLIENT = "coros_client"
        const val COROS_TOKENS = "coros_tokens"

        /** Session coupée par COROS (et non par l'athlète) : rappel quotidien jusqu'à la reconnexion. */
        const val COROS_REVOKED = "coros_revoked"
        const val FALLBACK_API_KEY = "fallback_api_key"
    }
}
