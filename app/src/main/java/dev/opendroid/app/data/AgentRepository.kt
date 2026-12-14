package dev.opendroid.app.data

import dev.opendroid.app.domain.AttachmentPart
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import kotlinx.coroutines.flow.Flow

/** What the UI needs from an agent backend. Three implementations:
 *  - [dev.opendroid.app.data.direct.DirectLlmRepository] — standalone: the
 *    phone calls an OpenAI-compatible LLM API directly with the user's API
 *    key (OpenCode Console `oc_sk_...` or any provider key). No computer.
 *  - [dev.opendroid.app.data.remote.RemoteAgentRepository] — a real OpenCode
 *    server over HTTP + SSE (`/api/...`), executing tools on that machine.
 *  - [dev.opendroid.app.data.demo.DemoAgentRepository] — scripted offline
 *    agent with seeded sessions, exercising permissions, tool cards and
 *    diffs with no network.
 */
interface AgentRepository {
    /** Human-readable describe of the active backend, for banners/labels. */
    val label: String

    /** True for on-device backends (standalone/demo): sessions live locally,
     *  the server-refetch reconciliation does not apply, and `sendPrompt`
     *  emits the user message itself instead of relying on an optimistic echo. */
    val isLocal: Boolean get() = false

    suspend fun listSessions(): List<SessionItem>
    suspend fun createSession(title: String?, agentId: String?): SessionItem
    suspend fun fetchMessages(sessionID: String): List<ChatMessage>

    suspend fun sendPrompt(sessionID: String, text: String)

    /** Prompt with image/video attachments. Default ignores attachments so
     *  Demo/Remote compile untouched; Direct overrides with multimodal input. */
    suspend fun promptWithAttachments(sessionID: String, text: String, attachments: List<AttachmentPart>) {
        sendPrompt(sessionID, text)
    }
    suspend fun interrupt(sessionID: String)

    suspend fun fetchPermissions(sessionID: String): List<PermissionUi>
    /** decision: "once" | "always" | "reject" (Permission.Reply). */
    suspend fun replyPermission(sessionID: String, requestID: String, decision: String)

    suspend fun listModels(): List<ModelItem>
    suspend fun defaultModel(): ModelItem?
    suspend fun switchAgent(sessionID: String, agentId: String)
    suspend fun switchModel(sessionID: String, modelRef: String)

    /** Per-file diffs for the newest turn (`GET /api/session/{id}/diff`). */
    suspend fun fetchDiff(sessionID: String): List<DiffFile>

    /** Global event stream (all sessions). Implementations reconnect themselves. */
    fun events(): Flow<ServerEvent>

    /** Probe the backend; returns a short human-readable summary or throws. */
    suspend fun testConnection(): String
}
