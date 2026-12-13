package dev.opendroid.app.data

import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import kotlinx.coroutines.flow.Flow

/** What the UI needs from an agent backend. Two implementations:
 *  - [dev.opendroid.app.data.remote.RemoteAgentRepository] — a real OpenCode
 *    server over HTTP + SSE (`/api/...`).
 *  - [dev.opendroid.app.data.demo.DemoAgentRepository] — standalone scripted
 *    agent (default until a server is configured), exercising permissions,
 *    tool cards and diffs with no network.
 */
interface AgentRepository {
    /** Human-readable describe of the active backend, for banners/labels. */
    val label: String

    suspend fun listSessions(): List<SessionItem>
    suspend fun createSession(title: String?, agentId: String?): SessionItem
    suspend fun fetchMessages(sessionID: String): List<ChatMessage>

    suspend fun sendPrompt(sessionID: String, text: String)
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
