package dev.opendroid.app.domain

import kotlinx.serialization.json.JsonObject

/** Wire/domain models for the OpenCode v2 (`/api/...`) protocol.
 *
 * Source of truth (upstream `dev` @ 1a4312a, MIT):
 *  - `packages/schema/src/session.ts`        -> Session.Info
 *  - `packages/schema/src/session-message.ts`-> Session.Message.* (assistant.content[])
 *  - `packages/schema/src/session-event.ts`  -> session.text.* / session.tool.* events
 *  - `packages/schema/src/model.ts`          -> Model.Info / Model.Ref{id,providerID,variant}
 *  - `packages/schema/src/permission.ts`     -> Permission.Request / Reply once|always|reject
 *  - `packages/protocol/src/groups/` (route files) -> HTTP routes under `/api/...`
 *
 * Parsing is deliberately tolerant (manual JsonObject reads, unknown fields and
 * unknown part/event types never crash the client) because the server API is
 * still marked experimental upstream and evolves between releases.
 */

data class SessionItem(
    val id: String,
    val title: String,
    val agentId: String? = null,
    /** "provider/model" form (`Model.Ref` suffix), null when unset. */
    val modelRef: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val archived: Boolean = false,
    val parentId: String? = null,
)

data class ModelItem(
    val id: String,
    val providerID: String,
    val name: String,
    val family: String? = null,
    /** Human-readable description (e.g. from the OpenCode-Go `/models` payload); null when unknown. */
    val description: String? = null,
    /** Max context window in tokens (`limit.context`); null when unknown. */
    val contextLimit: Int? = null,
    /** Max output tokens (`limit.output`); null when unknown. */
    val outputLimit: Int? = null,
    /** True when the model accepts image input (`modalities.input` contains "image"). */
    val vision: Boolean = false,
    /** True when the model supports reasoning (`capabilities.reasoning.supported`). */
    val reasoning: Boolean = false,
    /** True when the model supports tool calling (`capabilities.tools.supported`). */
    val toolCalling: Boolean = false,
) {
    /** `provider/model` string form of a `Model.Ref`. */
    val ref: String get() = "$providerID/$id"
    val label: String get() = name.ifBlank { id }
}

fun parseModelRef(value: String?): Pair<String, String>? {
    if (value.isNullOrBlank()) return null
    val slash = value.indexOf('/')
    if (slash <= 0 || slash == value.lastIndex) return null
    val variant = value.indexOf('#', slash)
    val id = value.substring(slash + 1, if (variant == -1) value.length else variant)
    if (id.isBlank()) return null
    return value.substring(0, slash) to id
}

data class PermissionUi(
    val id: String,
    val sessionID: String,
    /** e.g. "edit", "shell", "external_directory" — the action being approved. */
    val action: String,
    val resources: List<String> = emptyList(),
    val message: String? = null,
) {
    val title: String get() = action.replace('_', ' ').replaceFirstChar { it.uppercase() }
    val subtitle: String get() = resources.firstOrNull() ?: message ?: ""
}

/**
 * Which backend drives the app:
 *  - [Standalone] — the phone calls an OpenAI-compatible LLM API directly with
 *    the user's API key (OpenCode Console/Zen key or any provider key). No
 *    computer, no pairing. This is the default path.
 *  - [Server] — talk to a running OpenCode server (`opencode serve`/`service`)
 *    on a LAN/Tailscale/tunnel, which executes tools on that machine.
 *  - [Demo] — scripted offline agent with seeded sessions.
 */
enum class AppMode(val label: String) {
    Standalone("Standalone"),
    Server("My computer"),
    Demo("Demo"),
}

/** Built-in agents. Colours come from theme.json `agent-*-solid`. */
enum class Agent(val id: String, val label: String, val description: String) {
    Build("build", "Build", "Default agent — edits, runs tools, asks permission"),
    Plan("plan", "Plan", "Read-only planning agent"),
    Explore("explore", "Explore", "File-search specialist (read-only)"),
    General("general", "General", "General-purpose subagent");

    companion object {
        fun fromId(id: String?): Agent = entries.firstOrNull { it.id == id } ?: Build
    }
}

enum class ToolStatus { Streaming, Running, Completed, Error }

sealed interface Part {
    val id: String
}

data class TextPart(override val id: String, val text: String) : Part

data class ReasoningPart(
    override val id: String,
    val text: String,
    val completed: Boolean = false,
) : Part

data class ToolPart(
    override val id: String,
    val name: String,
    val status: ToolStatus = ToolStatus.Running,
    /** Raw streamed JSON input while the model emits tool args (session.tool.input.*). */
    val inputText: String = "",
    /** Parsed input object, pretty-printed, once the call is made. */
    val inputPretty: String = "",
    val output: String = "",
    val error: String? = null,
    /** V1 compat: a display title from the tool state, when the server sends one. */
    val title: String? = null,
) : Part {
    val displayTitle: String get() = title?.ifBlank { null } ?: name
}

data class UnknownPart(
    override val id: String,
    val kind: String,
    val raw: String = "",
) : Part

enum class MessageKind { User, Assistant, System, Shell }

data class ChatMessage(
    val id: String,
    val kind: MessageKind,
    /** User/system/synthetic text (assistant text lives in [parts]). */
    val text: String = "",
    val parts: List<Part> = emptyList(),
    val agentId: String? = null,
    val modelRef: String? = null,
    val timeCreated: Long = 0L,
    val finished: Boolean = false,
    val isError: Boolean = false,
)

/** One streamed server event (`GET /api/event`, SSE `data: {...}`). */
data class ServerEvent(
    val type: String,
    val sessionID: String? = null,
    val data: JsonObject = JsonObject(emptyMap()),
    val raw: JsonObject = JsonObject(emptyMap()),
) {
    /** Field lookup across `data` then the event envelope (upstream puts some
     *  fields in `data`, older/V1 events flatten them at the top level). */
    fun field(key: String) = data[key] ?: raw[key]
}

enum class ConnectionState { Demo, Connecting, Connected, Disconnected }

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val busy: Boolean = false,
    val permissions: List<PermissionUi> = emptyList(),
    val connection: ConnectionState = ConnectionState.Demo,
    val connectionDetail: String? = null,
    val error: String? = null,
    val agentId: String = "build",
    /** "provider/model" or null = server default model. */
    val modelRef: String? = null,
    /** Incremented whenever the UI should refetch messages from the server
     *  (on `server.connected`, idle, reconnect). The server is authoritative. */
    val refetchTick: Int = 0,
)
