package dev.opendroid.app.domain

import kotlinx.serialization.json.JsonObject

/**
 * Pure event -> UI-state reducer, in the same spirit as upstream's explicit
 * state machines (`enum State` + `step(state, event)` in packages/desktop).
 * Exhaustively JVM-unit-tested; the ViewModels only hold the [ChatUiState].
 *
 * Handles the current v2 events (`session.text.*`, `session.tool.*`,
 * `session.execution.*`, `permission.*`) and, defensively, the legacy V1
 * `message.part.*` shapes so older servers still render.
 */
object Reducer {

    fun applyEvent(state: ChatUiState, event: ServerEvent): ChatUiState = try {
        when (event.type) {
            "server.connected" -> state.copy(
                connection = if (state.connection == ConnectionState.Demo) state.connection else ConnectionState.Connected,
                connectionDetail = null,
                refetchTick = state.refetchTick + 1,
            )
            "session.text.started" -> ensurePart(state, event, "text", event.intField("ordinal") ?: 0)
            "session.text.delta" -> appendText(state, event, reasoning = false)
            "session.text.ended" -> setText(state, event, reasoning = false, final = WireParser.str(event.field("text")))
            "session.reasoning.started" -> ensurePart(state, event, "reasoning", event.intField("ordinal") ?: 0)
            "session.reasoning.delta" -> appendText(state, event, reasoning = true)
            "session.reasoning.ended" -> setText(state, event, reasoning = true, final = WireParser.str(event.field("text")))

            "session.tool.input.started" -> upsertTool(state, event) { tool ->
                tool.copy(name = WireParser.str(event.field("name")) ?: tool.name, status = ToolStatus.Streaming)
            }
            "session.tool.input.delta" -> upsertTool(state, event) { tool ->
                tool.copy(inputText = tool.inputText + (WireParser.str(event.field("delta")) ?: ""))
            }
            "session.tool.input.ended" -> upsertTool(state, event) { tool ->
                // Schema on dev: `text` (raw JSON string). Some builds send the
                // parsed `input` object instead — accept either.
                tool.copy(
                    inputText = WireParser.str(event.field("text")) ?: tool.inputText,
                    inputPretty = event.field("input")?.let { WireParser.prettyJson(it) } ?: tool.inputPretty,
                )
            }
            "session.tool.called" -> upsertTool(state, event) { tool ->
                tool.copy(
                    status = ToolStatus.Running,
                    inputPretty = WireParser.prettyJson(event.field("input")),
                )
            }
            "session.tool.progress" -> state // metadata-only; ignore
            "session.tool.success" -> upsertTool(state, event) { tool ->
                tool.copy(
                    status = ToolStatus.Completed,
                    output = WireParser.contentText(event.field("content")),
                )
            }
            "session.tool.failed" -> upsertTool(state, event) { tool ->
                tool.copy(
                    status = ToolStatus.Error,
                    error = WireParser.contentText(event.field("error")),
                    output = WireParser.contentText(event.field("content")),
                )
            }
            "session.tool.durable" -> state

            "session.execution.started" -> state.copy(busy = true, error = null)
            "session.execution.succeeded", "session.execution.failed",
            "session.execution.interrupted", "session.idle" ->
                state.copy(busy = false, refetchTick = state.refetchTick + 1)

            "permission.asked" -> {
                val request = WireParser.parsePermission(eventPayload(event)) ?: return state
                if (state.permissions.any { it.id == request.id }) state
                else state.copy(permissions = state.permissions + request)
            }
            "permission.replied" -> {
                val requestId = WireParser.str(event.field("requestID")) ?: return state
                state.copy(permissions = state.permissions.filterNot { it.id == requestId })
            }

            // Legacy V1 compatibility (session-message lives under src/v1 upstream).
            "message.updated" -> {
                val info = event.field("info")
                val message = WireParser.obj(info)?.let { WireParser.parseMessage(it) } ?: return state
                upsertMessage(state, message)
            }
            "message.part.updated" -> applyV1Part(state, event)
            "message.part.removed" -> {
                val messageID = WireParser.str(event.field("messageID")) ?: return state
                val partID = WireParser.str(event.field("partID")) ?: return state
                mutateMessage(state, messageID) { msg -> msg.copy(parts = msg.parts.filterNot { it.id == partID }) }
            }
            "session.updated", "session.created", "session.deleted",
            "model.updated", "agent.updated", "installation.updated" -> state

            else -> state // unknown / plugin rpc.* events: ignore, refetch-on-idle covers us
        }
    } catch (_: Exception) {
        state
    }

    fun upsertMessage(state: ChatUiState, message: ChatMessage): ChatUiState {
        val index = state.messages.indexOfFirst { it.id == message.id }
        val messages = if (index == -1) state.messages + message
        else state.messages.toMutableList().also { it[index] = message }
        return state.copy(
            messages = messages,
            busy = if (message.kind == MessageKind.Assistant && !message.finished) true else state.busy,
        )
    }

    fun applyMessages(state: ChatUiState, messages: List<ChatMessage>): ChatUiState =
        state.copy(messages = messages)

    fun addPermission(state: ChatUiState, permission: PermissionUi): ChatUiState =
        if (state.permissions.any { it.id == permission.id }) state
        else state.copy(permissions = state.permissions + permission)

    fun removePermission(state: ChatUiState, requestID: String): ChatUiState =
        state.copy(permissions = state.permissions.filterNot { it.id == requestID })

    // ---- helpers -----------------------------------------------------------

    private fun eventPayload(event: ServerEvent): JsonObject {
        // v2: fields live under `data` (permission.asked data == Request.fields,
        // including its id); fall back to the flattened envelope for V1 shapes.
        val parsed = WireParser.parsePermission(event.data) ?: WireParser.parsePermission(event.raw)
        val source = if (parsed != null && event.data.isNotEmpty()) event.data else event.raw
        return if (parsed != null && WireParser.str(source["id"]) == null && parsed.id.isNotBlank()) {
            JsonObject(source + ("id" to kotlinx.serialization.json.JsonPrimitive(parsed.id)))
        } else {
            source
        }
    }

    private fun ServerEvent.intField(key: String): Int? =
        WireParser.num(field(key))?.toInt()

    private fun assistantId(event: ServerEvent): String =
        WireParser.str(event.field("assistantMessageID"))
            ?: WireParser.str(event.field("messageID")) ?: "assistant-live"

    private fun mutateMessage(state: ChatUiState, messageId: String, transform: (ChatMessage) -> ChatMessage): ChatUiState {
        val index = state.messages.indexOfFirst { it.id == messageId }
        if (index == -1) return state
        val messages = state.messages.toMutableList()
        messages[index] = transform(messages[index])
        return state.copy(messages = messages)
    }

    private fun ensureAssistant(state: ChatUiState, event: ServerEvent): ChatUiState {
        val id = assistantId(event)
        if (state.messages.any { it.id == id }) return state
        val placeholder = ChatMessage(
            id = id, kind = MessageKind.Assistant,
            agentId = WireParser.str(event.field("agent")),
        )
        return state.copy(messages = state.messages + placeholder, busy = true)
    }

    private fun ensurePart(state: ChatUiState, event: ServerEvent, kind: String, ordinal: Int): ChatUiState {
        val withAssistant = ensureAssistant(state, event)
        return mutateMessage(withAssistant, assistantId(event)) { msg ->
            if (ordinal < msg.parts.size) msg else {
                val parts = msg.parts.toMutableList()
                while (parts.size <= ordinal) {
                    val index = parts.size
                    parts += if (index == ordinal) {
                        if (kind == "reasoning") ReasoningPart("ordinal-$index", "") else TextPart("ordinal-$index", "")
                    } else {
                        TextPart("ordinal-$index", "")
                    }
                }
                msg.copy(parts = parts)
            }
        }
    }

    private fun appendText(state: ChatUiState, event: ServerEvent, reasoning: Boolean): ChatUiState {
        val ordinal = event.intField("ordinal") ?: 0
        val delta = WireParser.str(event.field("delta")) ?: return state
        val withPart = ensurePart(state, event, if (reasoning) "reasoning" else "text", ordinal)
        return mutateMessage(withPart, assistantId(event)) { msg ->
            val parts = msg.parts.toMutableList()
            val current = parts.getOrNull(ordinal)
            parts[ordinal] = when {
                reasoning -> ReasoningPart(current?.id ?: "ordinal-$ordinal", (current as? ReasoningPart)?.text.orEmpty() + delta)
                else -> TextPart(current?.id ?: "ordinal-$ordinal", (current as? TextPart)?.text.orEmpty() + delta)
            }
            msg.copy(parts = parts)
        }
    }

    private fun setText(state: ChatUiState, event: ServerEvent, reasoning: Boolean, final: String?): ChatUiState {
        if (final == null) return state
        val ordinal = event.intField("ordinal") ?: 0
        val withPart = ensurePart(state, event, if (reasoning) "reasoning" else "text", ordinal)
        return mutateMessage(withPart, assistantId(event)) { msg ->
            val parts = msg.parts.toMutableList()
            parts[ordinal] = if (reasoning) {
                ReasoningPart("ordinal-$ordinal", final, completed = true)
            } else {
                TextPart("ordinal-$ordinal", final)
            }
            msg.copy(parts = parts)
        }
    }

    private fun upsertTool(state: ChatUiState, event: ServerEvent, transform: (ToolPart) -> ToolPart): ChatUiState {
        val toolId = WireParser.str(event.field("id")) ?: WireParser.str(event.field("toolCallID")) ?: return state
        val withAssistant = ensureAssistant(state, event)
        return mutateMessage(withAssistant, assistantId(event)) { msg ->
            val parts = msg.parts.toMutableList()
            val index = parts.indexOfFirst { it.id == toolId }
            val name = WireParser.str(event.field("name")) ?: "tool"
            if (index == -1) {
                parts += transform(ToolPart(id = toolId, name = name))
            } else {
                val current = parts[index] as? ToolPart ?: ToolPart(id = toolId, name = name)
                parts[index] = transform(current)
            }
            msg.copy(parts = parts)
        }
    }

    private fun applyV1Part(state: ChatUiState, event: ServerEvent): ChatUiState {
        val part = event.field("part")?.let { WireParser.obj(it) } ?: return state
        val messageID = WireParser.str(event.field("messageID")) ?: WireParser.str(part["messageID"]) ?: return state
        val partID = WireParser.str(part["id"]) ?: return state
        val converted: Part = when (WireParser.str(part["type"])) {
            "text" -> TextPart(partID, WireParser.str(part["text"]) ?: "")
            "reasoning" -> ReasoningPart(partID, WireParser.str(part["text"]) ?: "")
            "tool" -> {
                val toolState = part["state"]?.let { WireParser.obj(it) } ?: JsonObject(emptyMap())
                ToolPart(
                    id = partID,
                    name = WireParser.str(part["tool"]) ?: "tool",
                    status = when (WireParser.str(toolState["status"])) {
                        "completed" -> ToolStatus.Completed
                        "error" -> ToolStatus.Error
                        "running" -> ToolStatus.Running
                        else -> ToolStatus.Streaming
                    },
                    inputPretty = WireParser.prettyJson(toolState["input"]),
                    output = WireParser.contentText(toolState["output"] ?: toolState["content"]),
                    error = WireParser.contentText(toolState["error"]).ifBlank { null },
                    title = WireParser.str(toolState["title"]),
                )
            }
            else -> UnknownPart(partID, WireParser.str(part["type"]) ?: "unknown", part.toString())
        }
        val withAssistant = if (state.messages.any { it.id == messageID }) state else ensureAssistant(
            state,
            ServerEvent(type = event.type, sessionID = event.sessionID, data = JsonObject(mapOf("assistantMessageID" to kotlinx.serialization.json.JsonPrimitive(messageID)))),
        )
        return mutateMessage(withAssistant, messageID) { msg ->
            val parts = msg.parts.toMutableList()
            val index = parts.indexOfFirst { it.id == partID }
            if (index == -1) parts += converted else parts[index] = converted
            msg.copy(parts = parts)
        }
    }
}
