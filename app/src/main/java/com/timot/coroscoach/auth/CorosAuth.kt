package com.timot.coroscoach.auth

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.timot.coroscoach.data.SecretUnavailableException
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.SettingsRepository
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.isConnectivityFailure
import com.timot.coroscoach.data.retryWhileOffline
import com.timot.coroscoach.data.runCatchingCancellable
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.withTimeout

class NotAuthenticatedException(message: String = "COROS non connecté") : Exception(message)

/** Réponse du renouvellement qui invalide vraiment la session (à l'inverse d'un 429 ou d'une erreur passagère). */
internal fun revokes(status: Int, body: String): Boolean =
    status in setOf(400, 401) && Regex(""""error"\s*:\s*"(invalid_grant|invalid_client|unauthorized_client)"""").containsMatchIn(body)

sealed interface CorosAuthState {
    data object Disconnected : CorosAuthState
    data object Connecting : CorosAuthState
    data object Connected : CorosAuthState
    data class Error(val message: String) : CorosAuthState
}

/**
 * OAuth 2.1 vers le serveur MCP officiel COROS : enregistrement dynamique du client (RFC 7591),
 * code d'autorisation + PKCE S256 dans un Custom Tab, retour sur un serveur loopback local
 * (COROS refuse les schémas d'URI d'app), refresh automatique.
 */
class CorosAuth(
    private val secure: SecureStore,
    private val settings: SettingsRepository,
    private val http: HttpClient,
    private val scope: CoroutineScope,
    /** Renouvellements du jeton (réussite, refus, révocation, panne) : sans jeton dans le détail. */
    private val log: TechLog? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val refreshMutex = Mutex()

    /**
     * Incrémenté à chaque déconnexion : un renouvellement parti avant n'enregistre pas ses jetons après (la déconnexion
     * n'attend pas le verrou, un renouvellement hors ligne peut durer).
     */
    private val logouts = java.util.concurrent.atomic.AtomicLong()
    private var loginJob: Job? = null

    private val _state = MutableStateFlow<CorosAuthState>(CorosAuthState.Disconnected)
    val state: StateFlow<CorosAuthState> = _state.asStateFlow()

    @Serializable
    data class ServerMetadata(
        @SerialName("authorization_endpoint") val authorizationEndpoint: String,
        @SerialName("token_endpoint") val tokenEndpoint: String,
        @SerialName("registration_endpoint") val registrationEndpoint: String? = null,
        @SerialName("revocation_endpoint") val revocationEndpoint: String? = null,
    )

    @Serializable
    data class RegisteredClient(
        val baseUrl: String,
        val clientId: String,
        val clientSecret: String? = null,
        val redirectUris: List<String> = emptyList(),
    )

    @Serializable
    data class TokenSet(
        val baseUrl: String,
        val accessToken: String,
        val refreshToken: String? = null,
        val expiresAt: Long,
    )

    @Serializable
    private data class TokenResponse(
        @SerialName("access_token") val accessToken: String? = null,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long? = null,
        val error: String? = null,
        @SerialName("error_description") val errorDescription: String? = null,
    )

    @Serializable
    private data class RegistrationResponse(
        @SerialName("client_id") val clientId: String,
        @SerialName("client_secret") val clientSecret: String? = null,
    )

    /** À appeler au démarrage de l'app pour refléter l'état persistant. */
    suspend fun restore() {
        val connected = try {
            hasSession()
        } catch (e: SecretUnavailableException) {
            // Keystore indisponible au démarrage : des jetons enregistrés valent session, ils seront relus plus tard.
            secure.has(SecureStore.COROS_TOKENS).first()
        }
        _state.value = if (connected) CorosAuthState.Connected else CorosAuthState.Disconnected
    }

    /** Tokens présents pour la région configurée (sans appel réseau). */
    suspend fun hasSession(): Boolean = loadTokens()?.baseUrl == baseUrl()

    /** Lance la connexion : ouvre la page COROS dans un Custom Tab et attend le retour loopback. */
    fun startLogin(activityContext: Context) {
        loginJob?.cancel()
        loginJob = scope.launch {
            _state.value = CorosAuthState.Connecting
            try {
                login(activityContext)
            } catch (e: Exception) {
                // Connexion annulée ou remplacée par une nouvelle : son échec n'écrase pas l'état de la suivante.
                if (!isActive) return@launch
                val message = if (e.isConnectivityFailure()) {
                    "Réseau indisponible pour joindre COROS (${e.message}). Réessaie."
                } else {
                    e.message ?: e.toString()
                }
                _state.value = CorosAuthState.Error(message)
            }
        }
    }

    private suspend fun login(activityContext: Context) {
        val base = baseUrl()
        val meta = fetchMetadata(base)
        val client = ensureClient(base, meta)
        val verifier = randomUrlSafe(64)
        val state = randomUrlSafe(24)

        LoopbackReceiver.open().use { receiver ->
            val redirectUri = receiver.redirectUri
            val uri = Uri.parse(meta.authorizationEndpoint).buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", client.clientId)
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge", codeChallenge(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("resource", base)
                .build()
            CustomTabsIntent.Builder().build().launchUrl(activityContext, uri)

            // Seul le retour de cette requête compte : un /callback au mauvais state (autre app) ne la fait pas échouer.
            val code = authorizationCode(receiver.awaitCallback(LOGIN_TIMEOUT_MS) { it["state"] == state }, state)

            // L'app est encore en arrière-plan (réseau coupé par Android) : on attend son retour au premier plan.
            val response = retryWhileOffline(TOKEN_EXCHANGE_WAIT_MS) {
                http.submitForm(
                url = meta.tokenEndpoint,
                formParameters = parameters {
                    append("grant_type", "authorization_code")
                    append("code", code)
                    append("redirect_uri", redirectUri)
                    append("client_id", client.clientId)
                    client.clientSecret?.let { append("client_secret", it) }
                    append("code_verifier", verifier)
                    append("resource", base)
                },
                )
            }
            saveTokens(parseTokens(response, base, previousRefresh = null))
        }
        _state.value = CorosAuthState.Connected
    }

    /**
     * Renvoie un access token valide, rafraîchi si besoin.
     * @throws NotAuthenticatedException si aucune session exploitable.
     */
    /**
     * Jeton d'accès valide. [forceRefresh] après un 401 : [staleToken] est le jeton refusé ; si un autre appel l'a déjà
     * renouvelé entre-temps, le nouveau est rendu sans second renouvellement.
     */
    suspend fun accessToken(forceRefresh: Boolean = false, staleToken: String? = null): String = refreshMutex.withLock {
        val tokens = loadTokens() ?: throw NotAuthenticatedException()
        if (tokens.baseUrl != baseUrl()) throw NotAuthenticatedException("Région COROS modifiée : reconnecte-toi")
        if (!needsRefresh(tokens, forceRefresh, staleToken, System.currentTimeMillis())) return tokens.accessToken
        refresh(tokens).accessToken
    }

    private suspend fun refresh(tokens: TokenSet): TokenSet = try {
        renew(tokens).also { log?.note(LOG_TASK, "ok", "jeton renouvelé") }
    } catch (e: Exception) {
        if (e !is CancellationException) log?.note(LOG_TASK, if (e is NotAuthenticatedException) "échec" else "erreur", "renouvellement : " + TechLog.describe(e))
        throw e
    }

    private suspend fun renew(tokens: TokenSet): TokenSet {
        val session = logouts.get()
        val refreshToken = tokens.refreshToken ?: run {
            disconnectLocally()
            throw NotAuthenticatedException("Session COROS expirée : reconnecte-toi")
        }
        val client = loadClient() ?: throw NotAuthenticatedException()
        val response = retryWhileOffline(OFFLINE_WAIT_MS) {
            val meta = fetchMetadata(tokens.baseUrl)
            http.submitForm(
                url = meta.tokenEndpoint,
                formParameters = parameters {
                    append("grant_type", "refresh_token")
                    append("refresh_token", refreshToken)
                    append("client_id", client.clientId)
                    client.clientSecret?.let { append("client_secret", it) }
                    append("resource", tokens.baseUrl)
                },
            )
        }
        if (response.status.value in 400..499) {
            // Seul un jeton refusé (invalid_grant, invalid_client) déconnecte ; un 429 ou une erreur passagère non.
            val body = runCatchingCancellable { response.bodyAsText() }.getOrDefault("")
            if (revokes(response.status.value, body)) {
                disconnectLocally()
                secure.put(SecureStore.COROS_REVOKED, "1")
                throw NotAuthenticatedException("Session COROS révoquée : reconnecte-toi")
            }
            throw java.io.IOException("Renouvellement COROS refusé (HTTP ${response.status.value}) : nouvel essai plus tard")
        }
        val newTokens = parseTokens(response, tokens.baseUrl, previousRefresh = refreshToken)
        if (logouts.get() != session) throw NotAuthenticatedException("Déconnecté de COROS pendant le renouvellement")
        saveTokens(newTokens)
        return newTokens
    }

    /**
     * Déconnexion choisie par l'athlète : effacée tout de suite sur le téléphone (pas de rappel), puis jetons révoqués
     * chez COROS (RFC 7009, au mieux en 10 s) pour qu'ils ne restent pas valables sur leurs serveurs.
     */
    suspend fun logout() {
        logouts.incrementAndGet()
        loginJob?.cancel()
        val tokens = loadTokens()
        val client = loadClient()
        disconnectLocally()
        secure.put(SecureStore.COROS_REVOKED, null)
        if (tokens != null && client != null) runCatchingCancellable { withTimeout(REVOKE_TIMEOUT_MS) { revokeRemote(tokens, client) } }
    }

    private suspend fun revokeRemote(tokens: TokenSet, client: RegisteredClient) {
        val endpoint = fetchMetadata(tokens.baseUrl).revocationEndpoint ?: return
        listOfNotNull(tokens.refreshToken?.let { it to "refresh_token" }, tokens.accessToken to "access_token").forEach { (token, hint) ->
            http.submitForm(
                url = endpoint,
                formParameters = parameters {
                    append("token", token)
                    append("token_type_hint", hint)
                    append("client_id", client.clientId)
                    client.clientSecret?.let { append("client_secret", it) }
                },
            )
        }
    }

    /** Vrai si COROS a révoqué la session (jeton refusé) et que l'athlète ne s'est pas reconnecté. */
    suspend fun wasRevoked(): Boolean = secure.get(SecureStore.COROS_REVOKED) != null && !hasSession()

    private suspend fun disconnectLocally() {
        secure.put(SecureStore.COROS_TOKENS, null)
        _state.value = CorosAuthState.Disconnected
    }

    private suspend fun baseUrl(): String = settings.current().corosRegion.baseUrl

    private var metadataCache: Pair<String, ServerMetadata>? = null

    private suspend fun fetchMetadata(base: String): ServerMetadata {
        metadataCache?.let { (cachedBase, meta) -> if (cachedBase == base) return meta }
        val response = http.get("$base/.well-known/oauth-authorization-server")
        val body = response.bodyAsText()
        check(response.status.isSuccess()) { "Métadonnées OAuth COROS indisponibles (${response.status.value})" }
        val meta = json.decodeFromString(ServerMetadata.serializer(), body)
        checkEndpoints(meta)
        metadataCache = base to meta
        return meta
    }

    private suspend fun ensureClient(base: String, meta: ServerMetadata): RegisteredClient {
        loadClient()
            ?.takeIf { it.baseUrl == base && it.redirectUris == LoopbackReceiver.REDIRECT_URIS }
            ?.let { return it }
        val endpoint = meta.registrationEndpoint
            ?: error("Le serveur COROS n'accepte pas l'enregistrement dynamique de client")
        val payload = buildJsonObject {
            put("client_name", "KINÉTIQ (Android, usage perso)")
            put("redirect_uris", JsonArray(LoopbackReceiver.REDIRECT_URIS.map(::JsonPrimitive)))
            put("grant_types", JsonArray(listOf(JsonPrimitive("authorization_code"), JsonPrimitive("refresh_token"))))
            put("response_types", JsonArray(listOf(JsonPrimitive("code"))))
            put("token_endpoint_auth_method", "none")
            put("scope", SCOPES)
        }
        val response = http.post(endpoint) {
            contentType(ContentType.Application.Json)
            setBody(payload.toString())
        }
        val body = response.bodyAsText()
        check(response.status.isSuccess()) { "Enregistrement du client COROS refusé (${response.status.value}) : ${body.take(300)}" }
        val registered = json.decodeFromString(RegistrationResponse.serializer(), body)
        val client = RegisteredClient(base, registered.clientId, registered.clientSecret, LoopbackReceiver.REDIRECT_URIS)
        secure.put(SecureStore.COROS_CLIENT, json.encodeToString(RegisteredClient.serializer(), client))
        return client
    }

    private suspend fun parseTokens(response: HttpResponse, base: String, previousRefresh: String?): TokenSet {
        val body = response.bodyAsText()
        val parsed = runCatchingCancellable { json.decodeFromString(TokenResponse.serializer(), body) }.getOrNull()
        val accessToken = parsed?.accessToken
        if (!response.status.isSuccess() || accessToken == null) {
            error("Échange de token COROS refusé (${response.status.value}) : ${parsed?.error ?: body.take(300)} ${parsed?.errorDescription.orEmpty()}")
        }
        return TokenSet(
            baseUrl = base,
            accessToken = accessToken,
            refreshToken = parsed.refreshToken ?: previousRefresh,
            expiresAt = System.currentTimeMillis() + (parsed.expiresIn ?: 3600L) * 1000,
        )
    }

    private suspend fun loadClient(): RegisteredClient? =
        secure.get(SecureStore.COROS_CLIENT)?.let {
            runCatchingCancellable { json.decodeFromString(RegisteredClient.serializer(), it) }.getOrNull()
        }

    private suspend fun loadTokens(): TokenSet? =
        secure.get(SecureStore.COROS_TOKENS)?.let {
            runCatchingCancellable { json.decodeFromString(TokenSet.serializer(), it) }.getOrNull()
        }

    private suspend fun saveTokens(tokens: TokenSet) {
        secure.put(SecureStore.COROS_TOKENS, json.encodeToString(TokenSet.serializer(), tokens))
        secure.put(SecureStore.COROS_REVOKED, null)
    }

    companion object {
        private const val LOG_TASK = "Connexion COROS"
        private const val COROS_DOMAIN = "coros.com"

        /**
         * Codes et jetons partent vers ces adresses, lues sur le réseau : https et domaine COROS exigés. Pas l'hôte exact
         * de la région : mcp.coros.com (Global) annonce ceux de mcpeu.coros.com.
         */
        internal fun checkEndpoints(meta: ServerMetadata) {
            listOfNotNull(meta.authorizationEndpoint, meta.tokenEndpoint, meta.registrationEndpoint, meta.revocationEndpoint).forEach { url ->
                val uri = runCatching { java.net.URI(url) }.getOrNull()
                val host = uri?.host?.lowercase().orEmpty()
                check(uri?.scheme.equals("https", ignoreCase = true) && uri?.rawUserInfo == null && (host == COROS_DOMAIN || host.endsWith(".$COROS_DOMAIN"))) {
                    "Adresse de connexion COROS inattendue (${host.ifEmpty { "illisible" }}) : connexion refusée"
                }
            }
        }

        /** Code d'autorisation du retour COROS ; refus, `state` différent (autre requête) ou code absent : erreur. */
        internal fun authorizationCode(params: Map<String, String>, expectedState: String): String {
            check(params["state"] == expectedState) { "Paramètre state invalide" }
            params["error"]?.let { error("COROS a refusé l'autorisation : $it ${params["error_description"].orEmpty()}") }
            return params["code"] ?: error("Code d'autorisation absent")
        }

        /** Expiré (marge d'une minute), ou refusé par COROS et pas encore renouvelé par un autre appel. */
        internal fun needsRefresh(tokens: TokenSet, forceRefresh: Boolean, staleToken: String?, now: Long): Boolean {
            if (tokens.expiresAt - now < 60_000) return true
            if (!forceRefresh) return false
            return staleToken == null || tokens.accessToken == staleToken
        }

        private const val REVOKE_TIMEOUT_MS = 10_000L
        const val SCOPES = "openid mcp.tools offline_access"
        private const val LOGIN_TIMEOUT_MS = 10 * 60_000L
        private const val TOKEN_EXCHANGE_WAIT_MS = 5 * 60_000L
        private const val OFFLINE_WAIT_MS = 60_000L

        private val random = SecureRandom()

        internal fun randomUrlSafe(bytes: Int): String {
            val buffer = ByteArray(bytes)
            random.nextBytes(buffer)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer)
        }

        internal fun codeChallenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
