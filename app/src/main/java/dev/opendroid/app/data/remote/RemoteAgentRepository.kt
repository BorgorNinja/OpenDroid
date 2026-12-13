package dev.opendroid.app.data.remote

import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.DiffParser
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.WireParser
import dev.opendroid.app.domain.parseModelRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Client for a running OpenCode v2 server (`opencode serve` / the background
 * `service`, bound to LAN/Tailscale, a tunnel relay, or an HTTPS proxy).
 *
 * Routes (packages/protocol/src/groups/ route files on upstream `dev`):
 *   GET  /api/info, GET|POST /api/session, GET /api/session/{id}/message,
 *   POST /api/session/{id}/prompt, POST .../interrupt,
 *   GET /api/model, GET /api/model/default,
 *   POST /api/session/{id}/agent|model, GET .../permission, POST .../permission/{id}/reply,
 *   GET /api/session/{id}/diff, GET /api/event (SSE), GET /auth/connect/{code} (pairing).
 *
 * Auth: HTTP Basic `opencode:<password-or-pairing-token>` preemptive on every
 * request (the server's native scheme; username is always "opencode").
 * All paths live in this one file — the experimental API surface is isolated
 * here precisely so route/shape changes are a one-file edit.
 */
class RemoteAgentRepository(
    private val settings: () -> AppSettings,
    private val client: OkHttpClient = defaultClient(),
) : AgentRepository {

    override val label: String get() = settings().serverUrl.trimEnd('/')

    override val isLocal: Boolean = false

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json".toMediaType()

    private fun base(): String {
        val url = settings().serverUrl.trim().trimEnd('/')
        require(url.isNotBlank()) { "No server URL configured" }
        require(url.startsWith("http://") || url.startsWith("https://")) { "Server URL must start with http:// or https://" }
        return url
    }

    private fun authHeader(): String? {
        val password = settings().password
        if (password.isBlank()) return null
        return "Basic " + base64Encode("opencode:$password".toByteArray(Charsets.UTF_8))
    }

    // Hand-rolled (no android.util.Base64) so this class stays JVM-testable.
    private fun base64Encode(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            out.append(alphabet[b0 shr 2])
            out.append(alphabet[((b0 and 0x3) shl 4) or (b1 shr 4)])
            out.append(if (i + 1 < bytes.size) alphabet[((b1 and 0xF) shl 2) or (b2 shr 6)] else '=')
            out.append(if (i + 2 < bytes.size) alphabet[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    private class HttpException(val code: Int, message: String) : IOException("HTTP $code: $message")

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) { client.newCall(request).execute() }

    private fun errorMessage(code: Int, body: String): String {
        val tag = try {
            json.parseToJsonElement(body).jsonObject["_tag"]?.jsonPrimitive?.content
        } catch (_: Exception) { null }
        val hint = when (code) {
            401 -> "unauthorized — check the server password or re-pair (Settings)"
            404 -> "not found — is this an OpenCode v2 server at the right URL/path?"
            503 -> "server snapshot not ready yet — retry in a few seconds"
            else -> ""
        }
        return listOfNotNull(tag, hint.takeIf { it.isNotBlank() }).joinToString(" · ")
            .ifBlank { body.take(160) }
    }

    private fun authed(url: String): Request.Builder {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        authHeader()?.let { builder.header("Authorization", it) }
        return builder
    }

    private suspend fun get(path: String): JsonObject {
        val response = execute(authed(base() + path).build())
        return response.use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw HttpException(resp.code, errorMessage(resp.code, body))
            if (body.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(body).jsonObject
        }
    }

    private suspend fun send(method: String, path: String, payload: JsonObject?): JsonObject {
        val builder = authed(base() + path)
        val body = payload?.toString()?.toRequestBody(jsonMedia)
        when (method) {
            "POST" -> builder.post(body ?: ByteArray(0).toRequestBody(null))
            "PATCH" -> builder.patch(body ?: ByteArray(0).toRequestBody(null))
            "DELETE" -> builder.delete()
            else -> builder.method(method, body)
        }
        val response = execute(builder.build())
        return response.use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw HttpException(resp.code, errorMessage(resp.code, text))
            if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text).jsonObject
        }
    }

    override suspend fun testConnection(): String {
        val info = get("/api/info")
        val version = WireParser.str(info["version"]) ?: WireParser.str(WireParser.dataObject(info)?.get("version"))
        val sessions = listSessions()
        return buildString {
            append("Connected")
            if (!version.isNullOrBlank()) append(" · OpenCode $version")
            append(" · ${sessions.size} session${if (sessions.size == 1) "" else "s"}")
            if (version != null && !version.startsWith("2.")) append(" · warning: server reports a non-v2 version")
        }
    }

    /**
     * Redeem a pairing code (`opencode pair`) for a session token.
     * Accepts either the full link (`http://host:port/auth/connect/CODE`) or a
     * bare code; the token is then used as the Basic-auth password.
     * Returns Pair(originBaseUrl, token).
     */
    suspend fun redeemPairing(input: String, fallbackBase: String): Pair<String, String> = withContext(Dispatchers.IO) {
        val trimmed = input.trim()
        val origin = Regex("^https?://[^/]+").find(trimmed)?.value?.trimEnd('/')
            ?: fallbackBase.trim().trimEnd('/')
        val code = trimmed.substringAfter("/auth/connect/", trimmed)
            .substringBefore('?').substringBefore('#').trim().trim('/')
        require(code.isNotBlank()) { "Enter a pairing link or code" }
        require(origin.startsWith("http")) { "Enter the server URL first (or paste the full pairing link)" }
        val request = Request.Builder()
            .url("$origin/auth/connect/${URLEncoder.encode(code, "UTF-8")}")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw HttpException(resp.code, "pairing failed (${resp.code}) — code may have expired (5 min); run `opencode pair` again")
            val token = json.parseToJsonElement(body).jsonObject["token"]?.jsonPrimitive?.content
            require(!token.isNullOrBlank()) { "Server did not return a pairing token" }
            origin to token
        }
    }

    override suspend fun listSessions(): List<SessionItem> =
        WireParser.dataArray(get("/api/session?order=desc")).mapNotNull { WireParser.parseSession(it) }

    override suspend fun createSession(title: String?, agentId: String?): SessionItem {
        val payload = buildJsonObject {
            title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
            agentId?.takeIf { it.isNotBlank() }?.let { put("agent", it) }
        }
        val created = send("POST", "/api/session", payload)
        val info = WireParser.dataObject(created) ?: created
        return WireParser.parseSession(info) ?: error("Server returned no session id")
    }

    override suspend fun fetchMessages(sessionID: String): List<ChatMessage> {
        val root = get("/api/session/${enc(sessionID)}/message?order=asc&limit=200")
        return WireParser.dataArray(root).mapNotNull { WireParser.parseMessage(it) }
    }

    override suspend fun sendPrompt(sessionID: String, text: String) {
        // Returns once queued; the reply streams over /api/event + refetch.
        send("POST", "/api/session/${enc(sessionID)}/prompt", buildJsonObject { put("text", text) })
    }

    override suspend fun interrupt(sessionID: String) {
        send("POST", "/api/session/${enc(sessionID)}/interrupt", null)
    }

    override suspend fun fetchPermissions(sessionID: String): List<PermissionUi> =
        WireParser.dataArray(get("/api/session/${enc(sessionID)}/permission")).mapNotNull { WireParser.parsePermission(it) }

    override suspend fun replyPermission(sessionID: String, requestID: String, decision: String) {
        send(
            "POST",
            "/api/session/${enc(sessionID)}/permission/${enc(requestID)}/reply",
            buildJsonObject { put("decision", decision) },
        )
    }

    override suspend fun listModels(): List<ModelItem> =
        WireParser.dataArray(get("/api/model")).mapNotNull { WireParser.parseModel(it) }

    override suspend fun defaultModel(): ModelItem? {
        val root = get("/api/model/default")
        val data = WireParser.dataObject(root) ?: return null
        if (data.isEmpty()) return null
        return WireParser.parseModel(data)
    }

    override suspend fun switchAgent(sessionID: String, agentId: String) {
        send("POST", "/api/session/${enc(sessionID)}/agent", buildJsonObject { put("agent", agentId) })
    }

    override suspend fun switchModel(sessionID: String, modelRef: String) {
        val (provider, id) = parseModelRef(modelRef) ?: error("Bad model ref: $modelRef")
        send("POST", "/api/session/${enc(sessionID)}/model", buildJsonObject {
            put("model", buildJsonObject { put("id", id); put("providerID", provider) })
        })
    }

    override suspend fun fetchDiff(sessionID: String): List<DiffFile> =
        DiffParser.parse(get("/api/session/${enc(sessionID)}/diff"))

    /**
     * SSE subscription mirroring the official TS client's parser: consume the
     * body line-by-line, keep `data:` lines, join continuation lines, parse
     * each block as JSON. Reconnects with backoff; `server.connected` is
     * re-emitted on every (re)connect so callers resync (events are live-only).
     */
    override fun events(): Flow<ServerEvent> = callbackFlow {
        var cancelled = false
        val job = launch(kotlinx.coroutines.Dispatchers.IO) {
            var attempt = 0
            while (!cancelled) {
                try {
                    val request = authed(base() + "/api/event")
                        .header("Accept", "text/event-stream")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw HttpException(response.code, "event stream: HTTP ${response.code}")
                        }
                        attempt = 0
                        val source = response.body?.source() ?: throw IOException("empty event stream")
                        val dataLines = StringBuilder()
                        fun flush() {
                            if (dataLines.isNotBlank()) {
                                try {
                                    val raw = json.parseToJsonElement(dataLines.toString().trim()).jsonObject
                                    val type = WireParser.str(raw["type"]).orEmpty()
                                    val data = raw["data"] as? JsonObject ?: JsonObject(emptyMap())
                                    val sessionID = WireParser.str(data["sessionID"]) ?: WireParser.str(raw["sessionID"])
                                    trySend(ServerEvent(type = type, sessionID = sessionID, data = data, raw = raw))
                                } catch (_: Exception) { /* malformed block: skip */ }
                                dataLines.clear()
                            }
                        }
                        while (!cancelled && !source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            when {
                                line.isBlank() -> flush()
                                line.startsWith("data:") -> dataLines.append(line.removePrefix("data:").trimStart()).append("\n")
                                else -> Unit // event:/id:/retry: lines ignored, like the TS client
                            }
                        }
                        flush()
                    }
                } catch (e: Exception) {
                    if (cancelled) break
                    attempt++
                    val waitMs = minOf(30_000L, 1_000L shl minOf(attempt, 5))
                    delay(waitMs)
                }
            }
        }
        awaitClose { cancelled = true; job.cancel() }
    }.flowOn(Dispatchers.IO)

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // SSE streams are long-lived
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
