package com.timot.coroscoach.testutil

import com.timot.coroscoach.agent.SnapshotSection
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Faux serveur COROS pour les tests : OAuth (métadonnées, jetons, révocation) et MCP Streamable HTTP (JSON-RPC), plus
 * l'IA (chat/completions au format OpenAI, réponse de [onLlm]). Chaque requête utile est notée dans [log]
 * (« token:refresh_token », « tools/call:querySleepData », « llm »…).
 */
class FakeCoros {
    sealed interface Reply {
        /** Réponse 200 : résultat d'outil MCP ou corps JSON du point d'accès OAuth. */
        data class Text(val text: String, val isError: Boolean = false) : Reply

        /** Erreur JSON-RPC (outil inconnu…). */
        data class RpcError(val code: Int, val message: String) : Reply

        /** Réponse HTTP brute (401, 400, 429…). */
        data class Status(val code: Int, val body: String = "") : Reply

        /** Requête partie sans réponse (délai dépassé, coupure). */
        data class Fail(val error: Throwable) : Reply
    }

    val log = CopyOnWriteArrayList<String>()
    /** Arguments de chaque appel d'outil, dans l'ordre. */
    val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    var tools: List<String> = SnapshotSection.entries.map { it.tool }.distinct()

    /** Paramètres de date (yyyyMMdd) annoncés par outil : les dates demandées se lisent alors dans [calls]. */
    var dates: Map<String, List<String>> = emptyMap()
    var onTool: suspend (name: String, bearer: String?) -> Reply = { _, _ -> Reply.Text("{}") }
    /** Texte de la réponse du coach ; peut ne jamais revenir (IA qui ne répond pas, tâche arrêtée pendant le tour). */
    var onLlm: suspend () -> String = { "Allège la séance du jour." }

    /** `usage` de la réponse du faux modèle (JSON) ; null : non communiqué, comme chez certains fournisseurs. */
    @Volatile
    var llmUsage: String? = """{"prompt_tokens":100,"completion_tokens":20}"""

    var onToken: suspend (form: Parameters) -> Reply = {
        Reply.Text("""{"access_token":"at-new","refresh_token":"rt-new","expires_in":3600}""")
    }

    /** Métadonnées OAuth : redirigées vers cette adresse au lieu d'être servies (l'adresse, elle, les sert). */
    @Volatile
    var metadataRedirect: String? = null

    fun count(entry: String) = log.count { it == entry }

    suspend fun handle(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
        val path = request.url.encodedPath
        when {
            metadataRedirect != null && path.endsWith("/.well-known/oauth-authorization-server") && request.url.toString() != metadataRedirect ->
                respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, metadataRedirect!!))
            path.endsWith("/.well-known/oauth-authorization-server") -> json(METADATA)
            path.endsWith("/oauth/token") -> {
                val form = (request.body as FormDataContent).formData
                log += "token:${form["grant_type"]}"
                reply(onToken(form)) { text, _ -> json(text) }
            }
            path.endsWith("/oauth/revoke") -> {
                log += "revoke:${(request.body as FormDataContent).formData["token_type_hint"]}"
                respond("", HttpStatusCode.OK)
            }
            path.endsWith("/mcp") -> mcp(request)
            path.endsWith("/chat/completions") -> {
                log += "llm"
                json(completion(onLlm()))
            }
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private suspend fun MockRequestHandleScope.mcp(request: HttpRequestData): HttpResponseData {
        // Flux SSE (GET) et fin de session (DELETE) : non proposés, comme le permet la spécification.
        if (request.method != HttpMethod.Post) return respond("", HttpStatusCode.MethodNotAllowed)
        val message = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        val id = message["id"] ?: return respond("", HttpStatusCode.Accepted)
        val params = message["params"]?.jsonObject
        return when (message["method"]?.jsonPrimitive?.content) {
            "initialize" -> rpc(id, session = true) {
                put("protocolVersion", params!!["protocolVersion"]!!)
                putJsonObject("capabilities") { putJsonObject("tools") {} }
                putJsonObject("serverInfo") { put("name", "fake-coros"); put("version", "1") }
            }
            "tools/list" -> log.add("tools/list").let { rpc(id) {
                putJsonArray("tools") {
                    tools.forEach { name ->
                        addJsonObject {
                            put("name", name)
                            putJsonObject("inputSchema") { put("type", "object"); putJsonObject("properties") {
                                dates[name].orEmpty().forEach { putJsonObject(it) { put("type", "string"); put("description", "yyyyMMdd") } }
                            } }
                        }
                    }
                }
            } }
            "tools/call" -> {
                val name = params!!["name"]!!.jsonPrimitive.content
                log += "tools/call:$name"
                calls += name to (params["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
                val bearer = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
                val answer = onTool(name, bearer)
                if (answer is Reply.RpcError) {
                    json(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); putJsonObject("error") { put("code", answer.code); put("message", answer.message) } }.toString())
                } else reply(answer) { text, isError ->
                    rpc(id) {
                        putJsonArray("content") { addJsonObject { put("type", "text"); put("text", text) } }
                        put("isError", isError)
                    }
                }
            }
            else -> rpc(id) {}
        }
    }

    private fun MockRequestHandleScope.reply(
        reply: Reply,
        ok: MockRequestHandleScope.(String, Boolean) -> HttpResponseData,
    ): HttpResponseData = when (reply) {
        is Reply.Text -> ok(reply.text, reply.isError)
        is Reply.Status -> respond(reply.body, HttpStatusCode.fromValue(reply.code), JSON_HEADERS)
        is Reply.Fail -> throw reply.error
        is Reply.RpcError -> error("erreur JSON-RPC hors appel d'outil")
    }

    private fun MockRequestHandleScope.rpc(id: JsonElement, session: Boolean = false, result: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): HttpResponseData {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id.takeUnless { it is JsonNull } ?: JsonNull)
            put("result", buildJsonObject(result))
        }
        val headers = if (session) {
            headersOf(HttpHeaders.ContentType to listOf("application/json"), "mcp-session-id" to listOf("session-1"))
        } else {
            JSON_HEADERS
        }
        return respond(body.toString(), HttpStatusCode.OK, headers)
    }

    private fun MockRequestHandleScope.json(text: String) = respond(text, HttpStatusCode.OK, JSON_HEADERS)

    private fun completion(text: String) = buildJsonObject {
        putJsonArray("choices") {
            addJsonObject {
                put("index", 0)
                putJsonObject("message") { put("role", "assistant"); put("content", text) }
                put("finish_reason", "stop")
            }
        }
        llmUsage?.let { put("usage", Json.parseToJsonElement(it)) }
    }.toString()

    companion object {
        const val BASE = "https://mcpeu.coros.com"
        private val JSON_HEADERS = headersOf(HttpHeaders.ContentType, "application/json")
        private val METADATA = buildJsonObject {
            put("authorization_endpoint", "$BASE/oauth/authorize")
            put("token_endpoint", "$BASE/oauth/token")
            put("registration_endpoint", "$BASE/oauth/register")
            put("revocation_endpoint", "$BASE/oauth/revoke")
        }.toString()
    }
}
