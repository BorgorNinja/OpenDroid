package dev.opendroid.app.data.direct

import android.content.Context
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.attachments.AttachmentStore
import dev.opendroid.app.data.local.LocalStore
import dev.opendroid.app.data.local.LocalStoreCodec
import dev.opendroid.app.data.reporting.DiagLog
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.tools.DefaultToolExecutor
import dev.opendroid.app.data.tools.ToolApprovalGate
import dev.opendroid.app.data.tools.ToolContracts
import dev.opendroid.app.data.tools.ToolExecutor
import dev.opendroid.app.data.tools.ToolInvocation
import dev.opendroid.app.data.tools.ToolOutcome
import dev.opendroid.app.data.tools.UserQuestionGate
import dev.opendroid.app.data.tools.Workspace
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.AttachmentKind
import dev.opendroid.app.domain.AttachmentPart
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
import dev.opendroid.app.domain.WireParser
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.domain.parseModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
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
 * ([Prompts]); when `settings.toolsEnabled`, OpenAI `tools` are advertised
 * and streamed `tool_calls` are executed on-device via [DefaultToolExecutor]
 * (write tools gated by [approvalGate] unless auto-approved), looping
 * until the model stops emitting tool calls.
 */
class DirectLlmRepository(
    private val context: Context,
    private val settings: () -> AppSettings,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val client: OkHttpClient = defaultClient(),
    storeFile: File = File(context.filesDir, "standalone_sessions.json"),
    private val approvalGate: ToolApprovalGate? = null,
    private val questionGate: UserQuestionGate? = null,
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

    override suspend fun sendPrompt(sessionID: String, text: String) =
        sendPromptInternal(sessionID, text, emptyList())

    override suspend fun promptWithAttachments(sessionID: String, text: String, attachments: List<AttachmentPart>) =
        sendPromptInternal(sessionID, text, attachments)

    private suspend fun sendPromptInternal(sessionID: String, text: String, attachments: List<AttachmentPart>) {
        val now = System.currentTimeMillis()
        val user = ChatMessage(
            id = "msg_" + UUID.randomUUID().toString().replace("-", "").take(20),
            kind = MessageKind.User, text = text, timeCreated = now, finished = true,
            parts = attachments,
        )
        mutate { data ->
            val sessions = data.sessions.map { session ->
                if (session.id == sessionID) {
                    val titleText = text.lineSequence().firstOrNull()?.take(60).orEmpty()
                        .ifBlank { attachments.firstOrNull()?.name.orEmpty() }
                    session.copy(
                        title = if (session.title == "New session") titleText.ifBlank { session.title } else session.title,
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
        val caps = runCatching { GoModelCatalog.byId(modelId) }.getOrNull()
        val toolsAdvertised = s.toolsEnabled && (caps?.toolCalling != false)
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
        val history: List<JsonObject> = store.load().messages[sessionID].orEmpty()
            .takeLast(40)
            .flatMap { msg -> historyMessages(msg, caps) }
        val payloadMessages = mutableListOf<JsonObject>().apply {
            add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
            addAll(history)
        }
        val executor: ToolExecutor? = if (toolsAdvertised) DefaultToolExecutor(context, questionGate = questionGate, sharedFolderUri = s.sharedFolderUri) else null

        val reasoning = StringBuilder()
        val content = StringBuilder()
        val toolParts = mutableListOf<ToolPart>()
        // Reducer addresses text/reasoning positionally by ordinal and appends
        // tool parts at the end, so assign ordinals in live append order:
        // text first seen after tool cards must not reuse ordinal 1 and
        // clobber a tool part.
        var reasoningOrdinal = -1
        var textOrdinal = -1
        var livePartCount = 0
        var failure: Exception? = null
        var round = 0
        var roundAttempt = 0
        var toolsDisabledByFallback = false

        while (true) {
            val roundToolsAdvertised = toolsAdvertised && !toolsDisabledByFallback
            val payload = buildRequestPayload(modelId, payloadMessages, roundToolsAdvertised, agentId)
            val roundCalls = sortedMapOf<Int, AccCall>()
            val roundTextStart = content.length
            val roundReasoningStart = reasoning.length
            val roundReasoningOrdinalStart = reasoningOrdinal
            val roundTextOrdinalStart = textOrdinal
            val roundLivePartCountStart = livePartCount
            var roundReceivedAnyDelta = false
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
                            DiagLog.record("http", "round=$round HTTP ${response.code} model=$modelId")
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
                            val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
                            val delta = (choice["delta"] ?: choice["message"]) as? JsonObject ?: return
                            val reasoningDelta = (delta["reasoning_content"] as? JsonPrimitive)?.content
                                ?: (delta["reasoning"] as? JsonPrimitive)?.content
                            val textDelta = (delta["content"] as? JsonPrimitive)?.content
                            if (!reasoningDelta.isNullOrEmpty() || !textDelta.isNullOrEmpty()) {
                                roundReceivedAnyDelta = true
                            }
                            if (!reasoningDelta.isNullOrEmpty()) {
                                if (reasoningOrdinal < 0) {
                                    reasoningOrdinal = livePartCount++
                                    emit(event("session.reasoning.started") {
                                        put("assistantMessageID", assistantID); put("ordinal", reasoningOrdinal)
                                    })
                                }
                                reasoning.append(reasoningDelta)
                                emit(event("session.reasoning.delta") {
                                    put("assistantMessageID", assistantID); put("ordinal", reasoningOrdinal); put("delta", reasoningDelta)
                                })
                            }
                            if (!textDelta.isNullOrEmpty()) {
                                if (textOrdinal < 0) {
                                    textOrdinal = livePartCount++
                                    emit(event("session.text.started") {
                                        put("assistantMessageID", assistantID); put("ordinal", textOrdinal)
                                    })
                                }
                                content.append(textDelta)
                                emit(event("session.text.delta") {
                                    put("assistantMessageID", assistantID); put("ordinal", textOrdinal); put("delta", textDelta)
                                })
                            }
                            val toolCallChunks: List<JsonObject> = when (val el = delta["tool_calls"]) {
                                is JsonArray -> el.mapNotNull { it as? JsonObject }
                                is JsonObject -> listOf(el)
                                else -> emptyList()
                            }
                            if (toolCallChunks.isNotEmpty()) {
                                roundReceivedAnyDelta = true
                            }
                            for (chunk in toolCallChunks) {
                                val chunkId = (chunk["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                                val index = (chunk["index"] as? JsonPrimitive)?.content?.toIntOrNull()
                                    ?: chunkId?.let { id -> roundCalls.entries.firstOrNull { it.value.id == id }?.key }
                                    ?: roundCalls.size
                                val acc = roundCalls.getOrPut(index) { AccCall() }
                                if (chunkId != null && acc.id.isBlank()) acc.id = chunkId
                                if (acc.id.isBlank()) acc.id = "call_${round}_$index"
                                val fn = chunk["function"] as? JsonObject
                                val chunkName = (fn?.get("name") as? JsonPrimitive)?.content
                                if (!chunkName.isNullOrEmpty()) {
                                    acc.name = when {
                                        acc.name.isEmpty() || chunkName == acc.name -> chunkName
                                        chunkName.startsWith(acc.name) -> chunkName
                                        acc.name.endsWith(chunkName) -> acc.name
                                        else -> acc.name + chunkName
                                    }
                                }
                                val argsEl = fn?.get("arguments")
                                val argsDelta = when (argsEl) {
                                    is JsonPrimitive -> argsEl.content
                                    is JsonObject, is JsonArray -> argsEl.toString()
                                    else -> ""
                                }
                                if (argsEl is JsonObject || argsEl is JsonArray) acc.args.setLength(0)
                                if (!acc.started) {
                                    acc.started = true
                                    livePartCount++
                                    emit(event("session.tool.input.started") {
                                        put("assistantMessageID", assistantID); put("id", acc.id)
                                        put("name", acc.name.ifBlank { "tool" })
                                    })
                                }
                                if (argsDelta.isNotEmpty()) {
                                    acc.args.append(argsDelta)
                                    emit(event("session.tool.input.delta") {
                                        put("assistantMessageID", assistantID); put("id", acc.id); put("delta", argsDelta)
                                    })
                                }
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
            } catch (e: CancellationException) {
                synchronized(lock) { if (activeCalls[sessionID] === callRef) activeCalls.remove(sessionID) }
                throw e
            } catch (e: Exception) {
                failure = e
            }
            synchronized(lock) { if (activeCalls[sessionID] === callRef) activeCalls.remove(sessionID) }
            if (failure != null) {
                val isHttp400 = failure.message?.startsWith("HTTP 400") == true
                if (isHttp400 && roundToolsAdvertised && !toolsDisabledByFallback) {
                    toolsDisabledByFallback = true
                    failure = null
                    roundAttempt = 0
                    continue
                }
                val isHttpError = failure.message?.startsWith("HTTP ") == true
                if (failure is IOException && !isHttpError && failure.message != "Canceled" &&
                    !roundReceivedAnyDelta && roundAttempt < 1
                ) {
                    val reason = failure.message ?: failure.javaClass.simpleName
                    reasoning.setLength(roundReasoningStart)
                    content.setLength(roundTextStart)
                    reasoningOrdinal = roundReasoningOrdinalStart
                    textOrdinal = roundTextOrdinalStart
                    livePartCount = roundLivePartCountStart
                    roundAttempt++
                    failure = null
                    DiagLog.record("network", "round=$round attempt=$roundAttempt retry after: $reason model=$modelId")
                    continue
                }
                break
            }
            roundAttempt = 0

            for ((_, acc) in roundCalls) {
                emit(event("session.tool.input.ended") {
                    put("assistantMessageID", assistantID); put("id", acc.id)
                    put("name", acc.name.ifBlank { "tool" }); put("text", acc.args.toString())
                    parseArgsObject(acc.args.toString())?.let { put("input", it) }
                })
            }

            if (roundCalls.isEmpty()) break
            if (executor == null) break
            if (toolsDisabledByFallback) break
            val exec = executor

            val roundResults = mutableListOf<Pair<AccCall, String>>()
            for ((_, acc) in roundCalls) {
                val argString = acc.args.toString()
                val parsedArgs = parseArgsObject(argString)
                val prettyArgs = parsedArgs?.let { WireParser.prettyJson(it) } ?: ""
                val toolName = acc.name.ifBlank { "tool" }
                var resultText = ""
                if (parsedArgs == null) {
                    resultText = "Invalid tool arguments JSON: $argString"
                    emit(event("session.tool.failed") {
                        put("assistantMessageID", assistantID); put("id", acc.id)
                        put("error", buildJsonObject { put("message", resultText); put("name", "InvalidArguments") })
                        put("content", JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", resultText) })))
                    })
                    toolParts += ToolPart(
                        id = acc.id, name = toolName, status = ToolStatus.Error,
                        inputText = argString, error = resultText,
                    )
                } else {
                    val needsApproval = !s.toolsAutoApprove && toolName !in ToolContracts.readOnlyNames
                    val approved = if (!needsApproval) true else try {
                        approvalGate?.approve(toolName, argString.take(500)) ?: false
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
                    if (!approved) {
                        resultText = "User denied this tool call."
                        emit(event("session.tool.failed") {
                            put("assistantMessageID", assistantID); put("id", acc.id)
                            put("error", buildJsonObject { put("message", resultText); put("name", "PermissionDenied") })
                        })
                        toolParts += ToolPart(
                            id = acc.id, name = toolName, status = ToolStatus.Error,
                            inputText = argString, inputPretty = prettyArgs, error = resultText,
                        )
                    } else {
                        emit(event("session.tool.called") {
                            put("assistantMessageID", assistantID); put("id", acc.id)
                            put("input", parsedArgs); put("executed", true)
                        })
                        val outcome = try {
                            exec.execute(ToolInvocation(id = acc.id, name = toolName, arguments = parsedArgs))
                        } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            ToolOutcome.Err(e.message ?: e.javaClass.simpleName)
                        }
                        when (outcome) {
                            is ToolOutcome.Ok -> {
                                resultText = outcome.text
                                emit(event("session.tool.success") {
                                    put("assistantMessageID", assistantID); put("id", acc.id)
                                    put("content", JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", outcome.text) })))
                                    put("executed", true)
                                })
                                toolParts += ToolPart(
                                    id = acc.id, name = toolName, status = ToolStatus.Completed,
                                    inputText = argString, inputPretty = prettyArgs, output = outcome.text,
                                )
                            }
                            is ToolOutcome.Err -> {
                                resultText = outcome.message
                                emit(event("session.tool.failed") {
                                    put("assistantMessageID", assistantID); put("id", acc.id)
                                    put("error", buildJsonObject { put("message", outcome.message); put("name", "ToolError") })
                                    put("content", JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", outcome.message) })))
                                })
                                toolParts += ToolPart(
                                    id = acc.id, name = toolName, status = ToolStatus.Error,
                                    inputText = argString, inputPretty = prettyArgs, error = outcome.message,
                                )
                            }
                        }
                    }
                }
                roundResults += acc to resultText
            }

            val roundText = content.substring(roundTextStart).toString()
            payloadMessages += buildJsonObject {
                put("role", "assistant")
                put("content", roundText)
                if (reasoning.isNotBlank()) put("reasoning_content", reasoning.toString())
                put("tool_calls", JsonArray(roundCalls.values.map { acc ->
                    buildJsonObject {
                        put("id", acc.id); put("type", "function")
                        put("function", buildJsonObject {
                            put("name", acc.name.ifBlank { "tool" })
                            put("arguments", acc.args.toString().ifBlank { "{}" })
                        })
                    }
                }))
            }
            for ((acc, resultText) in roundResults) {
                payloadMessages += buildJsonObject {
                    put("role", "tool"); put("tool_call_id", acc.id); put("content", resultText)
                }
            }
            round++
        }

        val failed = failure
        if (failed != null) {
            val reason = failed.message ?: failed.javaClass.simpleName
            val connectionReset = !reason.startsWith("HTTP ") && listOf(
                "Software caused connection abort",
                "Connection reset",
                "Broken pipe",
            ).any { reason.contains(it, ignoreCase = true) }
            val errorText = if (connectionReset) {
                DiagLog.record("network", "round=$round failed after: $reason model=$modelId")
                "Connection to OpenCode Go was reset mid-response (the server or network closed the stream). Your message was saved — send again to retry. If this keeps happening, open Report a problem in Settings."
            } else {
                "Request failed: $reason"
            }
            persistAssistant(sessionID, assistantID, agentId, modelId, reasoning.toString(), content.toString(), errorText = errorText, toolParts = toolParts)
            emit(event("session.execution.failed"))
            emit(event("session.idle"))
            return
        }

        if (reasoningOrdinal >= 0) {
            emit(event("session.reasoning.ended") {
                put("assistantMessageID", assistantID); put("ordinal", reasoningOrdinal); put("text", reasoning.toString())
            })
        }
        if (textOrdinal >= 0) {
            emit(event("session.text.ended") {
                put("assistantMessageID", assistantID); put("ordinal", textOrdinal); put("text", content.toString())
            })
        }
        persistAssistant(sessionID, assistantID, agentId, modelId, reasoning.toString(), content.toString(), errorText = null, toolParts = toolParts)
        emit(event("session.step.ended") {
            put("assistantMessageID", assistantID); put("finish", "stop")
        })
        emit(event("session.execution.succeeded"))
        emit(event("session.idle"))
    }

    private class AccCall(var id: String = "", var name: String = "") {
        val args = StringBuilder()
        var started = false
    }

    private fun parseArgsObject(raw: String): JsonObject? {
        val text = raw.trim().ifBlank { "{}" }
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) { null }
    }

    private fun buildRequestPayload(modelId: String, messages: List<JsonObject>, toolsEnabled: Boolean, agentId: String): JsonObject =
        buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put("messages", JsonArray(messages))
            if (toolsEnabled) {
                val specsToAdvertise = if (agentId == "plan" || agentId == "explore") {
                    ToolContracts.specs.filter { it.name in ToolContracts.readOnlyNames }
                } else {
                    ToolContracts.specs
                }
                put("tools", JsonArray(specsToAdvertise.map { spec ->
                    buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", spec.name)
                            put("description", spec.description)
                            put("parameters", spec.parameters)
                        })
                    }
                }))
                put("tool_choice", "auto")
            }
        }

    private fun textJson(text: String): JsonObject = buildJsonObject {
        put("type", "text"); put("text", text)
    }

    private fun imageJson(dataUri: String): JsonObject = buildJsonObject {
        put("type", "image_url")
        put("image_url", buildJsonObject { put("url", dataUri) })
    }

    private fun userContent(msg: ChatMessage, caps: ModelItem?): JsonElement {
        val attachments = msg.parts.filterIsInstance<AttachmentPart>()
        if (attachments.isEmpty()) return JsonPrimitive(msg.text)
        val content = mutableListOf<JsonElement>()
        if (msg.text.isNotBlank()) content += textJson(msg.text)
        val notes = mutableListOf<String>()
        for (att in attachments) {
            when (att.kind) {
                AttachmentKind.IMAGE -> {
                    if (caps != null && !caps.vision) {
                        content += textJson("[image attached: ${att.name} — current model does not accept images]")
                    } else {
                        val uri = runCatching { AttachmentStore.imageDataUri(att) }
                            .getOrDefault("").takeIf { it.isNotEmpty() }
                        if (uri != null) content += imageJson(uri)
                        else notes += "[Image attachment unavailable: ${att.name}]"
                    }
                }
                AttachmentKind.VIDEO -> {
                    if (caps != null && !caps.vision) {
                        val dims = if (att.width > 0 && att.height > 0) "${att.width}x${att.height}, " else ""
                        val dur = if (att.durationMs > 0) "duration ${att.durationMs}ms, " else ""
                        content += textJson(
                            "[Video attachment: ${att.name} (${att.mime}), $dims$dur" +
                                "current model does not accept images; no frames included.]",
                        )
                    } else {
                        val frames = runCatching { AttachmentStore.frameDataUris(att) }
                            .getOrDefault(emptyList()).filter { it.isNotEmpty() }
                        val dims = if (att.width > 0 && att.height > 0) "${att.width}x${att.height}, " else ""
                        val dur = if (att.durationMs > 0) "duration ${att.durationMs}ms, " else ""
                        content += textJson(
                            "[Video attachment: ${att.name} (${att.mime}), $dims$dur" +
                                "${frames.size} extracted frame(s) follow as images.]",
                        )
                        frames.forEach { content += imageJson(it) }
                        if (frames.isEmpty()) notes += "[Video frames unavailable for: ${att.name}]"
                    }
                }
            }
        }
        notes.forEach { content += textJson(it) }
        if (content.none { (it as? JsonObject)?.get("type") == JsonPrimitive("text") }) {
            content.add(0, textJson(msg.text.ifBlank { "[attachment]" }))
        }
        return JsonArray(content)
    }

    private fun historyMessages(msg: ChatMessage, caps: ModelItem?): List<JsonObject> = when (msg.kind) {
        MessageKind.User -> listOf(buildJsonObject {
            put("role", "user"); put("content", userContent(msg, caps))
        })
        MessageKind.Assistant -> {
            val text = msg.parts.filterIsInstance<TextPart>().joinToString("\n") { it.text }
            val reasoningText = msg.parts.filterIsInstance<ReasoningPart>().joinToString("\n") { it.text }
            val tools = msg.parts.filterIsInstance<ToolPart>().filter { it.id != "error-0" }
            if (text.isBlank() && tools.isEmpty()) emptyList()
            else buildList {
                add(buildJsonObject {
                    put("role", "assistant"); put("content", text)
                    if (tools.isNotEmpty()) {
                        if (reasoningText.isNotBlank()) put("reasoning_content", reasoningText)
                        put("tool_calls", JsonArray(tools.map { part ->
                            buildJsonObject {
                                put("id", part.id); put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", part.name)
                                    put("arguments", part.inputText.ifBlank { part.inputPretty }.ifBlank { "{}" })
                                })
                            }
                        }))
                    }
                })
                tools.forEach { part ->
                    add(buildJsonObject {
                        put("role", "tool"); put("tool_call_id", part.id)
                        put("content", part.output.ifBlank { part.error.orEmpty() })
                    })
                }
            }
        }
        else -> emptyList()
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
        val guidance = if (settings().toolsEnabled) {
            runCatching { Prompts.toolGuidance(Workspace.dir(context).absolutePath) }
                .getOrDefault("").trim()
        } else ""
        return listOf(base.trimEnd(), env, guidance).filter { it.isNotBlank() }
            .joinToString("\n\n")
    }

    private fun persistAssistant(sessionID: String, id: String, agentId: String, modelId: String, linkedReasoning: String, text: String, errorText: String?, toolParts: List<ToolPart> = emptyList()) {
        val parts = mutableListOf<Part>()
        if (linkedReasoning.isNotBlank()) parts += ReasoningPart("reasoning-0", linkedReasoning, completed = true)
        parts += toolParts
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
                                put("status", when (part.status) {
                                    ToolStatus.Completed -> "completed"
                                    ToolStatus.Error -> "error"
                                    ToolStatus.Running -> "running"
                                    ToolStatus.Streaming -> "streaming"
                                })
                                put("input", parseArgsObject(part.inputPretty.ifBlank { part.inputText }) ?: buildJsonObject { })
                                part.error?.let { put("error", buildJsonObject { put("message", it) }) }
                                put("content", JsonArray(
                                    if (part.output.isNotBlank()) listOf(buildJsonObject {
                                        put("type", "text"); put("text", part.output)
                                    }) else emptyList(),
                                ))
                                part.title?.let { put("title", it) }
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
                val attachments = user.parts.filterIsInstance<AttachmentPart>()
                if (attachments.isNotEmpty()) {
                    put("attachments", JsonArray(attachments.map { att ->
                        buildJsonObject {
                            put("id", att.id); put("type", "attachment"); put("kind", att.kind.name)
                            put("name", att.name); put("path", att.path); put("mime", att.mime)
                            put("byteSize", att.byteSize); put("width", att.width); put("height", att.height)
                            put("durationMs", att.durationMs); put("thumbnailPath", att.thumbnailPath)
                            put("framePaths", JsonArray(att.framePaths.map { JsonPrimitive(it) }))
                        }
                    }))
                }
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
            .connectionPool(ConnectionPool(5, 0, TimeUnit.SECONDS))
            .build()

        @Suppress("unused")
        private val unusedRef = AtomicReference<Call?>()
    }
}
