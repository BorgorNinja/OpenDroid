package dev.opendroid.app.data.local

import dev.opendroid.app.domain.AttachmentKind
import dev.opendroid.app.domain.AttachmentPart
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.Part
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.domain.UnknownPart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * On-device persistence for standalone sessions: one JSON file in the app's
 * private storage (`filesDir/standalone_sessions.json`). Encode/decode are
 * pure functions (unit-tested on the JVM); the file wrapper is a thin shell.
 *
 * Shape:
 * ```
 * { "sessions": [ SessionItem... ],
 *   "messages": { "<sessionId>": [ ChatMessage... ] } }
 * ```
 * Parts persist text/reasoning/tool fields needed by the timeline; unknown
 * parts round-trip as their raw JSON text.
 */
object LocalStoreCodec {

    private val json = Json { ignoreUnknownKeys = true }

    data class Data(
        val sessions: List<SessionItem> = emptyList(),
        val messages: Map<String, List<ChatMessage>> = emptyMap(),
    )

    fun encode(data: Data): String {
        val root = buildJsonObject {
            put("sessions", JsonArray(data.sessions.map { s ->
                buildJsonObject {
                    put("id", s.id); put("title", s.title)
                    s.agentId?.let { put("agentId", it) }
                    s.modelRef?.let { put("modelRef", it) }
                    put("createdAt", s.createdAt); put("updatedAt", s.updatedAt)
                    put("archived", s.archived)
                    s.parentId?.let { put("parentId", it) }
                }
            }))
            put("messages", buildJsonObject {
                data.messages.forEach { (sessionId, messages) ->
                    put(sessionId, JsonArray(messages.map { encodeMessage(it) }))
                }
            })
        }
        return json.encodeToString(JsonElement.serializer(), root)
    }

    fun decode(text: String): Data {
        if (text.isBlank()) return Data()
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (_: Exception) {
            return Data()
        }
        val sessions = (root["sessions"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            SessionItem(
                id = id,
                title = o.str("title").orEmpty(),
                agentId = o.str("agentId"),
                modelRef = o.str("modelRef"),
                createdAt = o.long("createdAt"),
                updatedAt = o.long("updatedAt"),
                archived = o.bool("archived"),
                parentId = o.str("parentId"),
            )
        }
        val messages = mutableMapOf<String, List<ChatMessage>>()
        (root["messages"] as? JsonObject)?.forEach { (sessionId, el) ->
            messages[sessionId] = (el as? JsonArray).orEmpty().mapNotNull { decodeMessage(it) }
        }
        return Data(sessions, messages)
    }

    private fun encodeMessage(m: ChatMessage): JsonObject = buildJsonObject {
        put("id", m.id); put("kind", m.kind.name); put("text", m.text)
        m.agentId?.let { put("agentId", it) }
        m.modelRef?.let { put("modelRef", it) }
        put("timeCreated", m.timeCreated); put("finished", m.finished); put("isError", m.isError)
        put("parts", JsonArray(m.parts.map { encodePart(it) }))
    }

    private fun decodeMessage(el: JsonElement): ChatMessage? {
        val o = el as? JsonObject ?: return null
        val id = o.str("id") ?: return null
        val kind = runCatching { MessageKind.valueOf(o.str("kind").orEmpty()) }.getOrNull() ?: return null
        return ChatMessage(
            id = id, kind = kind, text = o.str("text").orEmpty(),
            parts = (o["parts"] as? JsonArray).orEmpty().mapNotNull { decodePart(it) },
            agentId = o.str("agentId"), modelRef = o.str("modelRef"),
            timeCreated = o.long("timeCreated"),
            finished = o.bool("finished"), isError = o.bool("isError"),
        )
    }

    private fun encodePart(p: Part): JsonObject = buildJsonObject {
        put("id", p.id)
        when (p) {
            is TextPart -> { put("type", "text"); put("text", p.text) }
            is ReasoningPart -> {
                put("type", "reasoning"); put("text", p.text); put("completed", p.completed)
            }
            is ToolPart -> {
                put("type", "tool"); put("name", p.name); put("status", p.status.name)
                put("inputText", p.inputText); put("inputPretty", p.inputPretty)
                put("output", p.output); p.error?.let { put("error", it) }
                p.title?.let { put("title", it) }
            }
            is AttachmentPart -> {
                put("type", "attachment"); put("kind", p.kind.name)
                put("name", p.name); put("path", p.path); put("mime", p.mime)
                put("byteSize", p.byteSize); put("width", p.width); put("height", p.height)
                put("durationMs", p.durationMs); put("thumbnailPath", p.thumbnailPath)
                put("framePaths", JsonArray(p.framePaths.map { JsonPrimitive(it) }))
            }
            is UnknownPart -> { put("type", "unknown"); put("kind", p.kind); put("raw", p.raw) }
        }
    }

    private fun decodePart(el: JsonElement): Part? {
        val o = el as? JsonObject ?: return null
        val id = o.str("id") ?: return null
        return when (o.str("type")) {
            "text" -> TextPart(id, o.str("text").orEmpty())
            "reasoning" -> ReasoningPart(id, o.str("text").orEmpty(), o.bool("completed"))
            "tool" -> ToolPart(
                id = id, name = o.str("name") ?: "tool",
                status = runCatching { ToolStatus.valueOf(o.str("status").orEmpty()) }.getOrNull() ?: ToolStatus.Completed,
                inputText = o.str("inputText").orEmpty(),
                inputPretty = o.str("inputPretty").orEmpty(),
                output = o.str("output").orEmpty(),
                error = o.str("error"),
                title = o.str("title"),
            )
            "attachment" -> {
                val kind = runCatching { AttachmentKind.valueOf(o.str("kind").orEmpty()) }
                    .getOrNull() ?: return null
                AttachmentPart(
                    id = id, kind = kind,
                    name = o.str("name").orEmpty(),
                    path = o.str("path").orEmpty(),
                    mime = o.str("mime").orEmpty(),
                    byteSize = o.long("byteSize"),
                    width = o.int("width"),
                    height = o.int("height"),
                    durationMs = o.long("durationMs"),
                    thumbnailPath = o.str("thumbnailPath").orEmpty(),
                    framePaths = (o["framePaths"] as? JsonArray).orEmpty().mapNotNull { el ->
                        (el as? JsonPrimitive)?.content
                    },
                )
            }
            else -> UnknownPart(id, o.str("kind") ?: o.str("type") ?: "unknown", o.str("raw").orEmpty())
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    private fun JsonObject.long(key: String): Long =
        (this[key] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L

    private fun JsonObject.int(key: String): Int =
        (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

    private fun JsonObject.bool(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
}

/** File-backed [LocalStoreCodec.Data] holder with synchronized access. */
class LocalStore(private val file: File) {
    private var cache: LocalStoreCodec.Data? = null

    @Synchronized
    fun load(): LocalStoreCodec.Data {
        cache?.let { return it }
        val data = try {
            if (file.exists()) LocalStoreCodec.decode(file.readText()) else LocalStoreCodec.Data()
        } catch (_: Exception) {
            LocalStoreCodec.Data()
        }
        cache = data
        return data
    }

    @Synchronized
    fun save(data: LocalStoreCodec.Data) {
        cache = data
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(LocalStoreCodec.encode(data))
            if (!tmp.renameTo(file)) {
                file.writeText(LocalStoreCodec.encode(data))
            }
        } catch (_: Exception) { /* cache still holds state for this process */ }
    }
}
