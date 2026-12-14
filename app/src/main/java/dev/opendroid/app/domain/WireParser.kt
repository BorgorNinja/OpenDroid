package dev.opendroid.app.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tolerant manual parsing of OpenCode v2 wire JSON into domain models.
 * Manual JsonObject reads (instead of rigid @Serializable DTOs) are deliberate:
 * the `/api` surface is experimental upstream, so unknown/added fields and new
 * part types must degrade gracefully instead of failing decode.
 */
object WireParser {

    fun str(el: JsonElement?): String? = (el as? JsonPrimitive)?.contentOrNull
    fun num(el: JsonElement?): Double? = (el as? JsonPrimitive)?.doubleOrNull
    fun bool(el: JsonElement?): Boolean? = (el as? JsonPrimitive)?.booleanOrNull
    fun obj(el: JsonElement?): JsonObject? = (el as? JsonObject)
    fun arr(el: JsonElement?): JsonArray? = (el as? JsonArray)

    /** `{"data": [...]}` envelope or a bare array. */
    fun dataArray(root: JsonElement): List<JsonObject> {
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root["data"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { it as? JsonObject }
    }

    fun dataObject(root: JsonElement): JsonObject? = when (root) {
        is JsonObject -> (root["data"] as? JsonObject) ?: root
        else -> null
    }

    fun modelRefString(el: JsonElement?): String? {
        val o = obj(el) ?: return str(el)?.takeIf { it.contains('/') }
        val provider = str(o["providerID"]) ?: return null
        val id = str(o["id"]) ?: return null
        val variant = str(o["variant"])
        return if (variant.isNullOrBlank()) "$provider/$id" else "$provider/$id#$variant"
    }

    fun parseSession(o: JsonObject): SessionItem? {
        val id = str(o["id"]) ?: return null
        val time = obj(o["time"])
        return SessionItem(
            id = id,
            title = str(o["title"]).orEmpty(),
            agentId = str(o["agent"]),
            modelRef = modelRefString(o["model"]),
            createdAt = num(time?.get("created"))?.toLong() ?: 0L,
            updatedAt = num(time?.get("updated"))?.toLong() ?: 0L,
            archived = time?.containsKey("archived") == true,
            parentId = str(o["parentID"]),
        )
    }

    fun parseModel(o: JsonObject): ModelItem? {
        val id = str(o["id"]) ?: str(o["modelID"]) ?: return null
        val provider = str(o["providerID"]) ?: ""
        return ModelItem(
            id = id,
            providerID = provider,
            name = str(o["name"]) ?: id,
            family = str(o["family"]),
        )
    }

    fun parsePermission(o: JsonObject): PermissionUi? {
        val id = str(o["id"]) ?: return null
        return PermissionUi(
            id = id,
            sessionID = str(o["sessionID"]) ?: "",
            action = str(o["action"]) ?: "permission",
            resources = arr(o["resources"])?.mapNotNull { str(it) } ?: emptyList(),
            message = str(o["message"]),
        )
    }

    /** Human text from a tool `content` array / error object, recursively. */
    fun contentText(el: JsonElement?): String = when (el) {
        null -> ""
        is JsonArray -> el.joinToString("\n") { contentText(it) }.trim()
        is JsonObject -> {
            str(el["text"])
                ?: str(el["content"])?.takeIf { el["type"]?.jsonPrimitive?.contentOrNull == "text" }
                ?: str(el["message"])
                ?: str(el["name"])?.let { n -> str(el["data"])?.let { "$n: $it" } ?: n }
                ?: str(el["data"])
                ?: el.entries.joinToString(", ") { (k, v) -> "$k=${contentText(v)}" }
        }
        else -> str(el) ?: el.jsonPrimitive.content
    }

    private fun toolStatePart(id: String, name: String, state: JsonObject): ToolPart {
        val status = when (str(state["status"])) {
            "streaming" -> ToolStatus.Streaming
            "completed" -> ToolStatus.Completed
            "error" -> ToolStatus.Error
            else -> ToolStatus.Running // "running" and V1 "pending"
        }
        val input = state["input"]
        return ToolPart(
            id = id,
            name = name,
            status = status,
            inputText = if (status == ToolStatus.Streaming) str(state["input"]) ?: "" else "",
            inputPretty = if (status == ToolStatus.Streaming) "" else prettyJson(input),
            output = contentText(state["content"] ?: state["output"]),
            error = if (status == ToolStatus.Error) contentText(state["error"]) else null,
            title = str(state["title"]),
        )
    }

    /** Session.Message.Info -> ChatMessage. Returns null for kinds the UI
     *  doesn't render as bubbles (agent/model/location switches, idle markers). */
    fun parseMessage(o: JsonObject): ChatMessage? {
        val id = str(o["id"]) ?: return null
        val created = num(obj(o["time"])?.get("created"))?.toLong() ?: 0L
        return when (str(o["type"])) {
            "user" -> ChatMessage(
                id = id, kind = MessageKind.User,
                text = str(o["text"]) ?: "",
                timeCreated = created, finished = true,
                parts = arr(o["attachments"]).orEmpty().mapIndexedNotNull { index, el ->
                    val a = obj(el) ?: return@mapIndexedNotNull null
                    val kind = runCatching { AttachmentKind.valueOf(str(a["kind"]).orEmpty()) }.getOrNull()
                        ?: return@mapIndexedNotNull null
                    AttachmentPart(
                        id = str(a["id"]) ?: "attachment-$index",
                        kind = kind,
                        name = str(a["name"]).orEmpty(),
                        path = str(a["path"]).orEmpty(),
                        mime = str(a["mime"]).orEmpty(),
                        byteSize = num(a["byteSize"])?.toLong() ?: 0L,
                        width = num(a["width"])?.toInt() ?: 0,
                        height = num(a["height"])?.toInt() ?: 0,
                        durationMs = num(a["durationMs"])?.toLong() ?: 0L,
                        thumbnailPath = str(a["thumbnailPath"]).orEmpty(),
                        framePaths = arr(a["framePaths"]).orEmpty().mapNotNull { str(it) },
                    )
                },
            )
            "assistant" -> {
                val parts = arr(o["content"]).orEmpty().mapIndexed { index, el ->
                    val part = obj(el) ?: return@mapIndexed UnknownPart("p$index", "unknown")
                    when (str(part["type"])) {
                        "text" -> TextPart(partKey(part, index), str(part["text"]) ?: "")
                        "reasoning" -> ReasoningPart(
                            partKey(part, index), str(part["text"]) ?: "",
                            completed = obj(part["time"])?.containsKey("completed") == true,
                        )
                        "tool" -> {
                            val state = obj(part["state"]) ?: JsonObject(emptyMap())
                            toolStatePart(str(part["id"]) ?: partKey(part, index), str(part["name"]) ?: "tool", state)
                        }
                        else -> UnknownPart(partKey(part, index), str(part["type"]) ?: "unknown", part.toString())
                    }
                }
                ChatMessage(
                    id = id, kind = MessageKind.Assistant, parts = parts,
                    agentId = str(o["agent"]), modelRef = modelRefString(o["model"]),
                    timeCreated = created,
                    finished = o["finish"] != null || num(obj(o["time"])?.get("completed")) != null,
                    isError = o["error"] != null,
                ) // (content list built above)
            }
            "system", "synthetic" -> ChatMessage(
                id = id, kind = MessageKind.System,
                text = str(o["description"]) ?: str(o["text"]) ?: "",
                timeCreated = created, finished = true,
            )
            "compaction" -> ChatMessage(
                id = id, kind = MessageKind.System,
                text = "Compaction (${str(o["status"]) ?: ""})\n${str(o["summary"]) ?: ""}".trim(),
                timeCreated = created, finished = str(o["status"]) == "completed",
            )
            "shell" -> ChatMessage(
                id = id, kind = MessageKind.Shell, timeCreated = created, finished = true,
                parts = listOf(
                    ToolPart(
                        id = "$id-tool", name = "shell",
                        status = if (str(o["status"]) == "failed") ToolStatus.Error else ToolStatus.Completed,
                        inputPretty = str(o["command"]) ?: "",
                        output = contentText(o["output"]),
                        error = if (str(o["status"]) == "failed") "exit ${str(o["exit"]) ?: ""}".trim() else null,
                    )
                ),
            )
            "skill" -> ChatMessage(
                id = id, kind = MessageKind.System,
                text = "Skill: ${str(o["name"]) ?: str(o["skill"]) ?: ""}",
                timeCreated = created, finished = true,
            )
            else -> null // agent-switched / model-switched / location-switched / idle / unknown
        }
    }

    private fun partKey(part: JsonObject, index: Int): String =
        str(part["id"]) ?: "ordinal-$index"

    fun prettyJson(el: JsonElement?): String {
        if (el == null) return ""
        return try {
            kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), el)
                .removePrefix("\"").removeSuffix("\"")
        } catch (_: Exception) {
            el.toString()
        }
    }
}

/** A file entry from `GET /api/session/{id}/diff` (tolerant shape). */
data class DiffFile(
    val path: String,
    val before: String? = null,
    val after: String? = null,
    val patch: String? = null,
    val additions: Int = 0,
    val deletions: Int = 0,
)

object DiffParser {
    fun parse(root: kotlinx.serialization.json.JsonElement): List<DiffFile> {
        val files = WireParser.dataArray(root)
        if (files.isNotEmpty()) {
            return files.map { o ->
                DiffFile(
                    path = WireParser.str(o["path"]) ?: WireParser.str(o["file"]) ?: WireParser.str(o["name"]) ?: "file",
                    before = WireParser.str(o["before"]),
                    after = WireParser.str(o["after"]),
                    patch = WireParser.str(o["patch"]),
                    additions = WireParser.num(o["additions"])?.toInt() ?: 0,
                    deletions = WireParser.num(o["deletions"])?.toInt() ?: 0,
                )
            }
        }
        val single = WireParser.dataObject(root) ?: return emptyList()
        val patch = WireParser.str(single["patch"]) ?: return emptyList()
        return listOf(DiffFile(path = "changes.patch", patch = patch))
    }

    /** Unified-diff lines for [file], generated from before/after when no patch is sent. */
    fun unifiedLines(file: DiffFile): List<String> {
        file.patch?.let { return it.lines() }
        val before = file.before?.lines().orEmpty()
        val after = file.after?.lines().orEmpty()
        if (before.isEmpty() && after.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        // Simple LCS-free fallback: show removals then additions (correct for small demo files;
        // servers that send `patch` get a real unified diff).
        val commonPrefix = before.zip(after).takeWhile { it.first == it.second }.size
        var commonSuffix = 0
        while (commonSuffix < before.size - commonPrefix &&
            commonSuffix < after.size - commonPrefix &&
            before[before.size - 1 - commonSuffix] == after[after.size - 1 - commonSuffix]
        ) commonSuffix++
        for (i in 0 until commonPrefix) out += " ${before[i]}"
        if (commonPrefix > 0 || commonSuffix > 0) out += "@@ changed @@"
        for (i in commonPrefix until before.size - commonSuffix) out += "-${before[i]}"
        for (i in commonPrefix until after.size - commonSuffix) out += "+${after[i]}"
        for (i in before.size - commonSuffix until before.size) out += " ${before[i]}"
        return out
    }
}
