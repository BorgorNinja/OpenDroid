package dev.opendroid.app.data.direct

import android.content.Context
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.local.LocalStore
import dev.opendroid.app.data.local.LocalStoreCodec
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.Part
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.Prompts
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.domain.parseModelRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * URL derivation for OpenAI-compatible endpoints (pure, unit-tested):
 *  - Fixed OpenCode-Go base (`https://opencode.ai/inference/go/openai/v1`,
 *    i.e. any base ending in `/openai/v1`) appends `/chat/completions`
 *    and `/models` directly. This check must come before the legacy
 *    `/inference` rule, otherwise the Go base would get a duplicated
 *    `/openai/v1` (chat) or `/v1` (models) segment.
 *  - Legacy OpenCode Console bases (`https://opencode.ai/inference[/go]`)
 *    append `/openai/v1/chat/completions` and `/v1/models`.
 *  - Generic bases (`https://api.openai.com/v1`, `https://openrouter.ai/api/v1`)
 *    append `/chat/completions` and `/models`.
 *  - A base already ending in `/chat/completions` or `/models...` is used as-is
 *    for that call.
 */
object DirectUrls {
    fun chatCompletionsUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        return when {
            b.endsWith("/chat/completions") -> b
            b.endsWith("/openai/v1") -> "$b/chat/completions"
            b.contains("/inference") -> "$b/openai/v1/chat/completions"
            else -> "$b/chat/completions"
        }
    }

    fun modelsUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        return when {
            b.endsWith("/models") -> b
            b.endsWith("/openai/v1") -> "$b/models"
            b.contains("/inference") -> "$b/v1/models"
            else -> "$b/models"
        }
    }
}

/**
 * Standalone backend: the phone talks directly to OpenCode-Go with the user's
 * own key — no computer, no OpenCode server, no pairing.
 *
 * OpenCode-Go ONLY, fixed endpoint: `https://opencode.ai/inference/go/openai/v1`
 * (key `oc_sk_...` from opencode.ai → Go subscription). The settings layer
 * always supplies that base (see `GO_LLM_BASE_URL` in SettingsRepository);
 * this client derives `GET <base>/models` and
 * `POST <base>/chat/completions` (OpenAI-compatible SSE) from it via
 * [DirectUrls]. [listModels] parses the rich Go `/models` payload, falling
 * back to the bundled [GoModelCatalog] when the request fails.
 *
 * Streaming events are emitted in the same `session.*` shapes the shared
 * reducer/UI already render for server mode, and sessions persist on-device
 * (see [LocalStore]). The system prompt is the ported upstream assembly
 * ([Prompts]) with **no tools advertised** — on Android the model is a
 * conversational agent; file/shell tools only exist in Server mode.
 */
class DirectLlmRepository(
    private val context: Context,
    private val settings: () -> AppSettings,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val client: OkHttpClient = defaultClient(),
    storeFile: File = File(context.filesDir, "standalone_sessions.json"),
) : AgentRepository {

    private val store = LocalStore(storeFile)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val eventFlow = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 512)
    private val jobs = mutableMapOf<String, Job>()
    private val activeCalls = mutableMapOf<String, Call>()
    private val lock = Any()

    override val isLocal: Boolean = true

    override val label: String get() {
        val s = settings()
        return if (s.llmApiKey.isBlank()) "Standalone — add an API key in Settings"
        else "Standalone · ${s.llmModel}"
    }

    // ---- sessions / messages (local store) --------------------------------

    override suspend fun listSessions(): List<SessionItem> =
        store.load().sessions.sortedByDescending { it.updatedAt }

    override suspend fun createSession(title: String?, agentId: String?): SessionItem {
        val s = settings()
        val session = SessionItem(
            id = "ses_" + UUID.randomUUID().toString().replace("-", "").take(20),
            title = title?.ifBlank { null } ?: "New session",
            agentId = agentId ?: s.agentId,
            modelRef = s.llmModel,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        mutate { data ->
            data.copy(sessions = data.sessions + session, messages = data.messages + (session.id to emptyList()))
        }
        return session
    }

    override suspend fun fetchMessages(sessionID: String): List<ChatMessage> =
        store.load().messages[sessionID].orEmpty()

    override suspend fun fetchPermissions(sessionID: String): List<PermissionUi> = emptyList()

    override suspend fun replyPermission(sessionID: String, requestID: String, decision: String) = Unit

    override suspend fun fetchDiff(sessionID: String): List<DiffFile> = emptyList()

    override fun events(): Flow<ServerEvent> = eventFlow

    // ---- models ------------------------------------------------------------

    override suspend fun listModels(): List<ModelItem> {
        val s = settings()
        if (s.llmApiKey.isBlank()) {
            return fallbackModels(s.llmModel)
        }
        return try {
            val root = getJson(DirectUrls.modelsUrl(s.llmBaseUrl), s.llmApiKey)
            val items = parseGoModels(root)
            if (items.isEmpty()) fallbackModels(s.llmModel) else items
        } catch (_: Exception) {
            fallbackModels(s.llmModel)
        }
    }

    private fun fallbackModels(configuredModel: String): List<ModelItem> {
        val catalog = runCatching { GoModelCatalog.models }.getOrDefault(emptyList())
        if (catalog.isNotEmpty()) return catalog.sortedBy { it.name }
        return listOf(ModelItem(configuredModel, "standalone", configuredModel))
    }

    override suspend fun defaultModel(): ModelItem? {
        val s = settings()
        return runCatching { GoModelCatalog.byId(s.llmModel) }.getOrNull()
            ?: ModelItem(s.llmModel, "standalone", s.llmModel)
    }

    override suspend fun switchAgent(sessionID: String, agentId: String) {
        mutate { data ->
            data.copy(sessions = data.sessions.map {
                if (it.id == sessionID) it.copy(agentId = agentId, updatedAt = System.currentTimeMillis()) else it
            })
        }
        emit(ServerEvent("session.agent.selected", sessionID, data = buildJsonObject {
            put("sessionID", sessionID); put("agent", agentId)
        }))
    }

    override suspend fun switchModel(sessionID: String, modelRef: String) {
        val modelId = parseModelRef(modelRef)?.second ?: modelRef.substringAfterLast('/')
        mutate { data ->
            data.copy(sessions = data.sessions.map {
                if (it.id == sessionID) it.copy(modelRef = modelId, updatedAt = System.currentTimeMillis()) else it
            })
        }
    }

    override suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        val s = settings()
        require(s.llmApiKey.isNotBlank()) { "Add an API key first" }
        val root = getJson(DirectUrls.modelsUrl(s.llmBaseUrl), s.llmApiKey)
        val count = (root["data"] as? JsonArray)?.size ?: 0
        "Connected · ${s.llmBaseUrl} · $count models · using ${s.llmModel}"
    }

    // ---- prompting ----------------------------------------------------------

    override suspend fun sendPrompt(sessionID: String, text: String) {
        val now = System.currentTimeMillis()
        val user = ChatMessage(
            id = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20),
            kind = MessageKind.User, text = text, timeCreated = now, finished = true,
        )
        mutate { data ->
            val sessions = data.sessions.map { session ->
                if (session.id == sessionID) {
                    session.copy(
                        title = if (session.title == "New session") text.lineSequence().firstOrNull()?.take(60).orEmpty().ifBlank { session.title } else session.title,
                        updatedAt = now,
                    )
                } else session
            }
            val messages = data.messages + (sessionID to (data.messages[sessionID].orEmpty() + user))
            data.copy(sessions = sessions, messages = messages)
        }
        emitUserMessage(sessionID, user)
        synchronized(lock) { jobs[sessionID]?.cancel() }
        val job = scope.launch { runTurn(sessionID, user) }
        synchronized(lock) { jobs[sessionID] = job }
    }

    override suspend fun interrupt(sessionID: String) {
        synchronized(lock) {
            activeCalls.remove(sessionID)?.cancel()
            jobs[sessionID]?.cancel()
        }
        emit(ServerEvent("session.execution.interrupted", sessionID, data = sessionData(sessionID)))
        emit(ServerEvent("session.idle", sessionID, data = sessionData(sessionID)))
    }

    private suspend fun runTurn(sessionID: String, user: ChatMessage) {
        val s = settings()
        val session = store.load().sessions.firstOrNull { it.id == sessionID }
        val agentId = session?.agentId ?: s.agentId
        val modelId = session?.modelRef?.takeIf { it.isNotBlank() } ?: s.llmModel
        val assistantID = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20)

        fun data(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
            buildJsonObject { put("sessionID", sessionID); block() }
        fun event(type: String, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
            ServerEvent(type, sessionID, data(block))

        if (s.llmApiKey.isBlank()) {
            persistAssistant(sessionID, assistantID, agentId, modelId, linkedReasoning = "", text = "", errorText = "No API key configured. Open Settings → Standalone and paste your OpenCode Go API key (oc_sk_…).")
            emit(event("session.idle"))
            return
        }

        emit(event("session.execution.started"))
        emit(event("session.step.started") {
            put("assistantMessageID", assistantID); put("agent", agentId)
        })

        val systemPrompt = buildSystemPrompt(agentId, modelId)
        val history = store.load().messages[sessionID].orEmpty()
            .takeLast(40)
            .mapNotNull { msg ->
                when (msg.kind) {
                    MessageKind.User -> "user" to msg.text
                    MessageKind.Assistant -> {
                        val t = msg.parts.filterIsInstance<TextPart>().joinToString("\n") { it.text }
                        if (t.isBlank()) null else "assistant" to t
                    }
                    else -> null
                }
            }
        val payload = buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put("messages", JsonArray(listOf(
                buildJsonObject { put("role", "system"); put("content", systemPrompt) },
                *history.map { (role, content) ->
                    buildJsonObject { put("role", role); put("content", content) }
                }.toTypedArray(),
            )))
        }

        val reasoning = StringBuilder()
        val content = StringBuilder()
        var reasoningStarted = false
        var textStarted = false
        var callRef: Call? = null
        try {
            val request = Request.Builder()
                .url(DirectUrls.chatCompletionsUrl(s.llmBaseUrl))
                .header("Authorization", "Bearer ${s.llmApiKey}")
                .header("x-opencode-session", sessionID)
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = client.newCall(request)
            callRef = call
            synchronized(lock) { activeCalls[sessionID] = call }
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        throw IOException("HTTP ${response.code}: ${body.take(300)}")
                    }
                    val source = response.body?.source() ?: throw IOException("Empty response")
                    val dataLines = StringBuilder()
                    fun flush() {
                        val block = dataLines.toString().trim()
                        dataLines.clear()
                        if (block.isEmpty() || block == "[DONE]") return
                        val obj = try {
                            json.parseToJsonElement(block) as? JsonObject ?: return
                        } catch (_: Exception) { return }
                        val delta = (((obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("delta") as? JsonObject) ?: return
                        val reasoningDelta = (delta["reasoning_content"] as? JsonPrimitive)?.content
                            ?: (delta["reasoning"] as? JsonPrimitive)?.content
                        val textDelta = (delta["content"] as? JsonPrimitive)?.content
                        if (!reasoningDelta.isNullOrEmpty()) {
                            if (!reasoningStarted) {
                                reasoningStarted = true
                                emit(event("session.reasoning.started") {
                                    put("assistantMessageID", assistantID); put("ordinal", 0)
                                })
                            }
                            reasoning.append(reasoningDelta)
                            emit(event("session.reasoning.delta") {
                                put("assistantMessageID", assistantID); put("ordinal", 0); put("delta", reasoningDelta)
                            })
                        }
                        if (!textDelta.isNullOrEmpty()) {
                            if (!textStarted) {
                                textStarted = true
                                emit(event("session.text.started") {
                                    put("assistantMessageID", assistantID); put("ordinal", 1)
                                })
                            }
                            content.append(textDelta)
                            emit(event("session.text.delta") {
                                put("assistantMessageID", assistantID); put("ordinal", 1); put("delta", textDelta)
                            })
                        }
                    }
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isBlank() -> flush()
                            line.startsWith("data:") -> dataLines.append(line.removePrefix("data:").trimStart()).append("\n")
                        }
                    }
                    flush()
                }
            }
        } catch (e: Exception) {
            synchronized(lock) { if (activeCalls[sessionID] === callRef) activeCalls.remove(sessionID) }
            val reason = e.message ?: e.javaClass.simpleName
            persistAssistant(sessionID, assistantID, agentId, modelId, reasoning.toString(), content.toString(), errorText = "Request failed: $reason")
            emit(event("session.execution.failed"))
            emit(event("session.idle"))
            return
        }
        synchronized(lock) { if (activeCalls[sessionID] === callRef) activeCalls.remove(sessionID) }

        if (reasoningStarted) {
            emit(event("session.reasoning.ended") {
                put("assistantMessageID", assistantID); put("ordinal", 0); put("text", reasoning.toString())
            })
        }
        if (textStarted) {
            emit(event("session.text.ended") {
                put("assistantMessageID", assistantID); put("ordinal", 1); put("text", content.toString())
            })
        }
        persistAssistant(sessionID, assistantID, agentId, modelId, reasoning.toString(), content.toString(), errorText = null)
        emit(event("session.step.ended") {
            put("assistantMessageID", assistantID); put("finish", "stop")
        })
        emit(event("session.execution.succeeded"))
        emit(event("session.idle"))
    }

    private fun buildSystemPrompt(agentId: String, modelId: String): String {
        val agentSystem = when (Agent.fromId(agentId)) {
            Agent.Explore -> Prompts.EXPLORE_SYSTEM
            Agent.Plan -> Prompts.planSelected(File(context.filesDir, "plans").absolutePath)
            else -> null
        }
        val base = Prompts.resolve(context, modelId = modelId, tools = emptySet(), agentSystem = agentSystem)
        val env = Prompts.envBlock(
            workingDirectory = "Standalone on this Android device (no computer attached)",
            workspaceRoot = "Android app private storage",
            isGitRepo = false,
            tmpDir = context.cacheDir.absolutePath,
        )
        return base.trimEnd() + "\n\n" + env
    }

    private fun persistAssistant(sessionID: String, id: String, agentId: String, modelId: String, linkedReasoning: String, text: String, errorText: String?) {
        val parts = mutableListOf<Part>()
        if (linkedReasoning.isNotBlank()) parts += ReasoningPart("reasoning-0", linkedReasoning, completed = true)
        if (errorText != null) {
            parts += ToolPart(
                id = "error-0", name = "request", status = ToolStatus.Error, error = errorText,
            )
            if (text.isNotBlank()) parts += TextPart("text-1", text)
        } else {
            // Keep ordinals aligned with the streamed shape (text at index 1
            // when reasoning exists); a lone text part is fine at index 0.
            val textId = if (parts.isEmpty()) "text-0" else "text-1"
            parts += TextPart(textId, text)
        }
        val message = ChatMessage(
            id = id,
            kind = if (errorText != null && text.isBlank() && linkedReasoning.isBlank()) MessageKind.System else MessageKind.Assistant,
            text = if (errorText != null && parts.size == 1) errorText else "",
            parts = if (errorText != null && parts.size == 1) emptyList() else parts,
            agentId = agentId, modelRef = "standalone/$modelId",
            timeCreated = System.currentTimeMillis(), finished = true,
            isError = errorText != null,
        )
        mutate { data ->
            data.copy(
                sessions = data.sessions.map {
                    if (it.id == sessionID) it.copy(updatedAt = System.currentTimeMillis()) else it
                },
                messages = data.messages + (sessionID to (data.messages[sessionID].orEmpty() + message)),
            )
        }
        // Make the persisted message appear in the live timeline too.
        emit(ServerEvent("message.updated", sessionID, data = buildJsonObject {
            put("sessionID", sessionID)
            put("info", buildJsonObject {
                put("id", message.id)
                put("type", if (message.kind == MessageKind.System) "system" else "assistant")
                put("text", message.text)
                put("finish", "stop")
                put("agent", agentId)
                put("time", buildJsonObject { put("created", message.timeCreated) })
                put("content", JsonArray(message.parts.map { part ->
                    when (part) {
                        is TextPart -> buildJsonObject { put("type", "text"); put("text", part.text); put("id", part.id) }
                        is ReasoningPart -> buildJsonObject { put("type", "reasoning"); put("text", part.text); put("id", part.id) }
                        is ToolPart -> buildJsonObject {
                            put("type", "tool"); put("id", part.id); put("name", part.name)
                            put("state", buildJsonObject {
                                put("status", if (part.status == ToolStatus.Error) "error" else "completed")
                                put("input", buildJsonObject { })
                                part.error?.let { put("error", buildJsonObject { put("message", it) }) }
                                put("content", JsonArray(emptyList()))
                            })
                        }
                        else -> buildJsonObject { put("type", "text"); put("text", "") }
                    }
                }))
            })
        }))
    }

    private fun emitUserMessage(sessionID: String, user: ChatMessage) {
        emit(ServerEvent("message.updated", sessionID, data = buildJsonObject {
            put("sessionID", sessionID)
            put("info", buildJsonObject {
                put("id", user.id); put("type", "user"); put("text", user.text)
                put("time", buildJsonObject { put("created", user.timeCreated) })
            })
        }))
    }

    private fun sessionData(sessionID: String): JsonObject =
        buildJsonObject { put("sessionID", sessionID) }

    private fun emit(event: ServerEvent) {
        eventFlow.tryEmit(event)
    }

    private fun mutate(transform: (LocalStoreCodec.Data) -> LocalStoreCodec.Data) {
        synchronized(lock) {
            store.save(transform(store.load()))
        }
    }

    private suspend fun getJson(url: String, apiKey: String): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}: ${body.take(300)}")
            json.parseToJsonElement(body) as? JsonObject ?: throw IOException("Unexpected response")
        }
    }

    companion object {
        fun parseGoModels(root: JsonObject): List<ModelItem> {
            val data = root["data"] as? JsonArray ?: return emptyList()
            fun str(o: JsonObject, key: String): String? =
                ((o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content)?.takeIf { it.isNotBlank() }
            fun obj(o: JsonObject, key: String): JsonObject? = o[key] as? JsonObject
            fun boolValue(o: JsonObject?, key: String): Boolean =
                (o?.get(key) as? JsonPrimitive)?.content.equals("true", ignoreCase = true)
            fun supported(capabilities: JsonObject?, key: String): Boolean {
                val node = capabilities?.get(key) ?: return false
                return when (node) {
                    is JsonObject -> (node["supported"] as? JsonPrimitive)?.content.equals("true", ignoreCase = true)
                    is JsonPrimitive -> node.content.equals("true", ignoreCase = true)
                    else -> false
                }
            }
            fun intValue(o: JsonObject?, key: String): Int? {
                val content = (o?.get(key) as? JsonPrimitive)?.content ?: return null
                return content.toIntOrNull() ?: content.toDoubleOrNull()?.toInt()
            }
            return data.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = str(o, "id") ?: return@mapNotNull null
                val limit = obj(o, "limit")
                val capabilities = obj(o, "capabilities")
                val modalities = obj(o, "modalities")
                val inputModalities = modalities?.get("input") as? JsonArray
                val modalityList = o["modalities"] as? JsonArray
                val vision =
                    inputModalities?.any { m -> (m as? JsonPrimitive)?.content.equals("image", ignoreCase = true) } == true ||
                        modalityList?.any { m -> (m as? JsonPrimitive)?.content.equals("image", ignoreCase = true) } == true ||
                        (modalities?.get("input") as? JsonPrimitive)?.content.equals("image", ignoreCase = true)
                ModelItem(
                    id = id,
                    providerID = "standalone",
                    name = str(o, "name") ?: id,
                    family = str(o, "family"),
                    description = str(o, "description"),
                    contextLimit = intValue(limit, "context")
                        ?: intValue(o, "context")
                        ?: intValue(o, "contextLimit")
                        ?: intValue(o, "context_length"),
                    outputLimit = intValue(limit, "output")
                        ?: intValue(o, "outputLimit")
                        ?: intValue(o, "max_output_tokens"),
                    vision = vision,
                    reasoning = supported(capabilities, "reasoning") ||
                        boolValue(o, "reasoning") ||
                        boolValue(o, "supportsReasoning"),
                    toolCalling = supported(capabilities, "tools") ||
                        boolValue(capabilities, "tool_call") ||
                        boolValue(o, "supportsTools"),
                )
            }.sortedBy { it.name }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        @Suppress("unused")
        private val unusedRef = AtomicReference<Call?>()
    }
}
