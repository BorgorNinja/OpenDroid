package dev.opendroid.app.data.demo

import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Standalone scripted backend: seed sessions + a deterministic "agent run"
 * (reasoning stream -> tool call -> permission prompt that pauses the run
 * until the user replies -> tool result with a diff -> final text -> idle).
 * This makes OpenDroid fully usable, screenshot-able and testable with no
 * server, and it exercises the exact same reducer/ViewModel paths as remote
 * mode (events are emitted in the real v2 `session.*` shapes).
 *
 * It never touches the real filesystem or network.
 */
class DemoAgentRepository(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
) : AgentRepository {

    override val label: String = "Demo mode (no server)"

    override val isLocal: Boolean = true

    private val eventFlow = kotlinx.coroutines.flow.MutableSharedFlow<ServerEvent>(extraBufferCapacity = 256)
    private val counter = AtomicLong(1000)
    private val jobs = ConcurrentHashMap<String, Job>()

    // Permission reply rendezvous: requestID -> decision from the UI.
    private val permissionReplies = ConcurrentHashMap<String, Channel<String>>()

    private val sessions = mutableListOf(
        SessionItem(
            id = "demo-1", title = "Fix the login redirect bug",
            agentId = "build", modelRef = "anthropic/claude-sonnet-5-5",
            createdAt = now() - 3_600_000, updatedAt = now() - 300_000,
        ),
        SessionItem(
            id = "demo-2", title = "Explain the theme tokens",
            agentId = "explore", modelRef = "openai/gpt-5",
            createdAt = now() - 86_400_000, updatedAt = now() - 7_200_000,
        ),
        SessionItem(
            id = "demo-3", title = "Plan the Android port",
            agentId = "plan", modelRef = "anthropic/claude-sonnet-5-5",
            createdAt = now() - 172_800_000, updatedAt = now() - 86_400_000,
        ),
    )

    private val messagesBySession: MutableMap<String, MutableList<ChatMessage>> = mutableMapOf(
        "demo-1" to mutableListOf(
            ChatMessage(
                id = "demo-msg-1", kind = MessageKind.User,
                text = "The login redirect loops on mobile. Find the cause and fix it.",
                timeCreated = now() - 600_000, finished = true,
            ),
            ChatMessage(
                id = "demo-msg-2", kind = MessageKind.Assistant, agentId = "build",
                modelRef = "anthropic/claude-sonnet-5-5",
                timeCreated = now() - 540_000, finished = true,
                parts = listOf(
                    ReasoningPart(
                        "demo-r1",
                        "The loop correlates with the `next` parameter being dropped when the session cookie is refreshed. Checking the auth callback first.",
                        completed = true,
                    ),
                    ToolPart(
                        id = "demo-tool-1", name = "read",
                        status = ToolStatus.Completed,
                        inputPretty = "{\n  \"path\": \"src/auth/callback.ts\"\n}",
                        output = "export async function onLogin(req) {\n  const next = req.query.next ?? \"/\";\n  return redirect(next);\n}",
                    ),
                    TextPart(
                        "demo-t1",
                        "Found it — `onLogin` reads `next`, but the refresh handler strips the query string before redirecting, so users always land on `/` and the guard sends them back to login.\n\nFix: preserve `next` across the refresh. I'll apply that now.",
                    ),
                ),
            ),
        ),
        "demo-2" to mutableListOf(
            ChatMessage(
                id = "demo-msg-3", kind = MessageKind.User,
                text = "Where do the desktop colours come from?",
                timeCreated = now() - 7_200_000, finished = true,
            ),
            ChatMessage(
                id = "demo-msg-4", kind = MessageKind.Assistant, agentId = "explore",
                modelRef = "openai/gpt-5",
                timeCreated = now() - 7_100_000, finished = true,
                parts = listOf(
                    TextPart(
                        "demo-t2",
                        "Desktop colours are resolved from `theme.json` (generated from `@opencode/ui`) by `palette.rs` in the Rune desktop. Key dark tokens:\n\n- `background-bg-base` = `grey-1100` (#161616)\n- `text-text-base` = `grey-100` (#fafafa)\n- `background-bg-accent` = `blue-600` (#3b5cf6)\n\nOpenDroid uses the same tokens — see `ui/theme/Theme.kt`.",
                    ),
                ),
            ),
        ),
        "demo-3" to mutableListOf(
            ChatMessage(
                id = "demo-msg-5", kind = MessageKind.User,
                text = "Sketch a plan for the Android client.",
                timeCreated = now() - 86_400_000, finished = true,
            ),
            ChatMessage(
                id = "demo-msg-6", kind = MessageKind.Assistant, agentId = "plan",
                modelRef = "anthropic/claude-sonnet-5-5",
                timeCreated = now() - 86_300_000, finished = true,
                parts = listOf(
                    TextPart(
                        "demo-t3",
                        "Plan (Plan mode is read-only):\n\n1. Single-activity Compose app, Material 3, OC-2 tokens.\n2. `AgentRepository` interface with remote (HTTP+SSE) and demo implementations.\n3. Pure reducer for `session.*` events; refetch on `server.connected`/idle.\n4. Permission dock above the composer: **Allow once / Always / Reject**.\n\nSay the word and switch to the Build agent to implement it.",
                    ),
                ),
            ),
        ),
    )

    override suspend fun listSessions(): List<SessionItem> = sessions.toList()

    override suspend fun createSession(title: String?, agentId: String?): SessionItem {
        val id = "demo-${counter.incrementAndGet()}"
        val session = SessionItem(
            id = id,
            title = title?.ifBlank { null } ?: "New session",
            agentId = agentId ?: "build",
            modelRef = "anthropic/claude-sonnet-5-5",
            createdAt = now(), updatedAt = now(),
        )
        sessions.add(0, session)
        messagesBySession[id] = mutableListOf()
        return session
    }

    override suspend fun fetchMessages(sessionID: String): List<ChatMessage> =
        messagesBySession[sessionID].orEmpty().toList()

    override suspend fun fetchPermissions(sessionID: String): List<PermissionUi> = emptyList()

    override suspend fun sendPrompt(sessionID: String, text: String) {
        val user = ChatMessage(
            id = "demo-user-${counter.incrementAndGet()}", kind = MessageKind.User,
            text = text, timeCreated = now(), finished = true,
        )
        messagesBySession.getOrPut(sessionID) { mutableListOf() }.add(user)
        // Echo the stored user message so the timeline shows it live (the VM
        // does not add an optimistic copy for local backends).
        emit(ServerEvent("message.updated", sessionID, data = buildJsonObject {
            put("sessionID", sessionID)
            put("info", buildJsonObject {
                put("id", user.id); put("type", "user"); put("text", user.text)
                put("time", buildJsonObject { put("created", user.timeCreated) })
            })
        }))
        jobs[sessionID]?.cancel()
        jobs[sessionID] = scope.launch { runScriptedTurn(sessionID, text) }
    }

    override suspend fun interrupt(sessionID: String) {
        jobs[sessionID]?.cancel()
        emit(ServerEvent("session.execution.interrupted", sessionID, data = sessionData(sessionID)))
        emit(ServerEvent("session.idle", sessionID, data = sessionData(sessionID)))
    }

    override suspend fun replyPermission(sessionID: String, requestID: String, decision: String) {
        permissionReplies[requestID]?.trySend(decision)
        emit(ServerEvent("permission.replied", sessionID, data = buildJsonObject {
            put("sessionID", sessionID); put("requestID", requestID); put("reply", decision)
        }))
    }

    override suspend fun listModels(): List<ModelItem> = demoModels

    override suspend fun defaultModel(): ModelItem? = demoModels.first()

    override suspend fun switchAgent(sessionID: String, agentId: String) {
        val index = sessions.indexOfFirst { it.id == sessionID }
        if (index >= 0) sessions[index] = sessions[index].copy(agentId = agentId)
        emit(ServerEvent("session.agent.selected", sessionID, data = buildJsonObject {
            put("sessionID", sessionID); put("agent", agentId)
        }))
    }

    override suspend fun switchModel(sessionID: String, modelRef: String) {
        val index = sessions.indexOfFirst { it.id == sessionID }
        if (index >= 0) sessions[index] = sessions[index].copy(modelRef = modelRef)
    }

    override suspend fun fetchDiff(sessionID: String): List<DiffFile> = listOf(
        DiffFile(
            path = "src/auth/callback.ts",
            additions = 2, deletions = 1,
            patch = """
                --- a/src/auth/callback.ts
                +++ b/src/auth/callback.ts
                @@ -1,4 +1,5 @@
                 export async function onLogin(req) {
                -  const next = req.query.next ?? "/";
                +  const next = storedNext(req) ?? req.query.next ?? "/";
                +  // preserve `next` across the session refresh
                   return redirect(next);
                 }
            """.trimIndent(),
        )
    )

    override fun events(): Flow<ServerEvent> = eventFlow

    override suspend fun testConnection(): String = "Demo mode — no server needed"

    // ---- scripted turn ------------------------------------------------------

    private suspend fun runScriptedTurn(sessionID: String, userText: String) {
        val assistantID = "demo-asst-${counter.incrementAndGet()}"
        val toolID = "demo-tool-${counter.incrementAndGet()}"
        val requestID = "per_demo_${counter.incrementAndGet()}"
        fun data(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
            buildJsonObject { put("sessionID", sessionID); block() }
        fun event(type: String, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
            ServerEvent(type, sessionID, data(block))

        emit(event("session.execution.started"))
        delay(250)
        emit(event("session.step.started") {
            put("assistantMessageID", assistantID); put("agent", "build")
        })
        // Reasoning stream (ordinal 0)
        emit(event("session.reasoning.started") {
            put("assistantMessageID", assistantID); put("ordinal", 0)
        })
        val thought = "You asked: \"$userText\". I'll inspect the auth callback, " +
            "make the smallest fix, and show the diff for review."
        thought.split(" ").forEach { word ->
            delay(45)
            emit(event("session.reasoning.delta") {
                put("assistantMessageID", assistantID); put("ordinal", 0); put("delta", "$word ")
            })
        }
        emit(event("session.reasoning.ended") {
            put("assistantMessageID", assistantID); put("ordinal", 0); put("text", thought)
        })
        // Tool call (streams input, then permission gate pauses the run)
        emit(event("session.tool.input.started") {
            put("assistantMessageID", assistantID); put("id", toolID); put("name", "edit")
        })
        val inputJson = "{\"path\":\"src/auth/callback.ts\",\"oldString\":\"const next = req.query.next\"}"
        inputJson.chunked(12).forEach { chunk ->
            delay(40)
            emit(event("session.tool.input.delta") {
                put("assistantMessageID", assistantID); put("id", toolID); put("delta", chunk)
            })
        }
        delay(150)
        val replyChannel = Channel<String>(Channel.BUFFERED)
        permissionReplies[requestID] = replyChannel
        emit(
            event("permission.asked") {
                put("id", requestID)
                put("action", "edit")
                put("resources", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("src/auth/callback.ts"))))
                put("message", "Edit src/auth/callback.ts (demo permission prompt)")
            }
        )
        val decision = replyChannel.receive()
        permissionReplies.remove(requestID)
        if (decision == "reject") {
            emit(event("session.tool.failed") {
                put("assistantMessageID", assistantID); put("id", toolID)
                put("error", buildJsonObject { put("message", "Permission rejected by user"); put("name", "PermissionRejected") })
            })
            emit(event("session.text.started") {
                put("assistantMessageID", assistantID); put("ordinal", 1)
            })
            val rejectedText = "Edit rejected — no changes made. Tell me how you'd like to proceed instead."
            rejectedText.split(" ").forEach { word ->
                delay(35)
                emit(event("session.text.delta") {
                    put("assistantMessageID", assistantID); put("ordinal", 1); put("delta", "$word ")
                })
            }
            emit(event("session.text.ended") {
                put("assistantMessageID", assistantID); put("ordinal", 1); put("text", rejectedText)
            })
        } else {
            emit(event("session.tool.called") {
                put("assistantMessageID", assistantID); put("id", toolID)
                put("input", buildJsonObject {
                    put("path", "src/auth/callback.ts")
                    put("oldString", "const next = req.query.next ?? \"/\";")
                    put("newString", "const next = storedNext(req) ?? req.query.next ?? \"/\";")
                })
                put("executed", true)
            })
            delay(500)
            emit(event("session.tool.success") {
                put("assistantMessageID", assistantID); put("id", toolID)
                put("content", kotlinx.serialization.json.JsonArray(listOf(
                    buildJsonObject { put("type", "text"); put("text", "Edited src/auth/callback.ts (+2 -1)") }
                )))
                put("executed", true)
            })
            emit(event("session.text.started") {
                put("assistantMessageID", assistantID); put("ordinal", 1)
            })
            val finalText = "Done (${decision}). `src/auth/callback.ts` now preserves `next` across the refresh — " +
                "open **Review changes** (diff icon, top right) to see the patch. This was Demo mode: " +
                "no real files were touched. Connect a server in Settings to run real edits."
            finalText.split(" ").forEach { word ->
                delay(28)
                emit(event("session.text.delta") {
                    put("assistantMessageID", assistantID); put("ordinal", 1); put("delta", "$word ")
                })
            }
            emit(event("session.text.ended") {
                put("assistantMessageID", assistantID); put("ordinal", 1); put("text", finalText)
            })
        }
        // Persist the finished assistant message so refetch-on-idle (remote
        // semantics) also works in demo mode.
        val finalParts = mutableListOf<dev.opendroid.app.domain.Part>(
            ReasoningPart("demo-r-$assistantID", thought, completed = true),
            if (decision == "reject") {
                ToolPart(
                    id = toolID, name = "edit", status = ToolStatus.Error,
                    inputPretty = inputJson, error = "Permission rejected by user",
                )
            } else {
                ToolPart(
                    id = toolID, name = "edit", status = ToolStatus.Completed,
                    inputPretty = "{\n  \"path\": \"src/auth/callback.ts\",\n  \"oldString\": \"const next = req.query.next ?? \\\"/\\\";\",\n  \"newString\": \"const next = storedNext(req) ?? req.query.next ?? \\\"/\\\";\"\n}",
                    output = "Edited src/auth/callback.ts (+2 -1)",
                )
            },
        )
        messagesBySession[sessionID]?.add(
            ChatMessage(
                id = assistantID, kind = MessageKind.Assistant, agentId = "build",
                modelRef = "anthropic/claude-sonnet-5-5", timeCreated = now(), finished = true,
                parts = finalParts + TextPart(
                    "demo-t-$assistantID",
                    if (decision == "reject") {
                        "Edit rejected — no changes made. Tell me how you'd like to proceed instead."
                    } else {
                        "Done (${decision}). `src/auth/callback.ts` now preserves `next` across the refresh — " +
                            "open **Review changes** (diff icon, top right) to see the patch. This was Demo mode: " +
                            "no real files were touched. Connect a server in Settings to run real edits."
                    },
                ),
            )
        )
        emit(event("session.step.ended") {
            put("assistantMessageID", assistantID); put("finish", "stop")
        })
        emit(event("session.execution.succeeded"))
        emit(event("session.idle"))
    }

    private fun emit(event: ServerEvent) {
        eventFlow.tryEmit(event)
    }

    private fun sessionData(sessionID: String): JsonObject =
        buildJsonObject { put("sessionID", sessionID) }

    companion object {
        val demoModels = listOf(
            ModelItem("claude-sonnet-5-5", "anthropic", "Claude Sonnet 5.5", family = "claude"),
            ModelItem("gpt-5", "openai", "GPT-5", family = "gpt"),
            ModelItem("gpt-astra-latest", "openai", "GPT Astra (latest)", family = "gpt"),
            ModelItem("gemini-2.5-pro", "google", "Gemini 2.5 Pro", family = "gemini"),
            ModelItem("kimi-k2", "moonshot", "Kimi K2", family = "kimi"),
        )

        private fun now(): Long = System.currentTimeMillis()
    }
}
