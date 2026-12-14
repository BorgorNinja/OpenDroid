package dev.opendroid.app.data.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

data class ToolInvocation(
    val id: String,
    val name: String,
    val arguments: JsonObject,
)

sealed interface ToolOutcome {
    data class Ok(val text: String) : ToolOutcome
    data class Err(val message: String) : ToolOutcome
}

interface ToolExecutor {
    suspend fun execute(invocation: ToolInvocation): ToolOutcome
}

interface ToolApprovalGate {
    suspend fun approve(toolName: String, argsPreview: String): Boolean
}

interface UserQuestionGate {
    suspend fun ask(question: String, options: List<String>): String?
}

object ToolContracts {
    const val MAX_TOOL_ROUNDS = 6

    private const val WORKSPACE = "/sdcard/Android/data/<pkg>/files/workspace"
    private val PATH_NOTE =
        "Paths are relative to the workspace ($WORKSPACE), the app-private sandbox; " +
            "absolute paths outside the workspace and `..` traversal out of it are rejected."

    private const val SHARED_NOTE =
        "Paths are relative to the workspace, or prefixed with shared/ to use the user's shared folder (e.g. shared/notes.txt) if one is configured."

    val readOnlyNames: Set<String> = setOf(
        "list_files",
        "read_file",
        "search_files",
        "glob_files",
        "web_search",
        "web_fetch",
        "device_info",
        "debian_status",
        "ask_user_question",
    )

    val writeNames: Set<String> = setOf(
        "write_file",
        "edit_file",
        "execute_command",
        "debian_install",
        "debian_exec",
        "debian_remove",
    )

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            name = "list_files",
            description = "List immediate files and directories in the workspace. $PATH_NOTE $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put(
                        "path",
                        stringProp("Directory relative to the workspace; omit or empty for the workspace root."),
                    )
                },
            ),
        ),
        ToolSpec(
            name = "read_file",
            description = "Read a text file from the workspace and return it with line numbers. $PATH_NOTE " +
                "Use offset/limit to page through large files; output is capped at 64 KB (default 200 lines). Binary files are rejected. $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("path", stringProp("File path relative to the workspace."))
                    put("offset", integerProp("1-based first line to return; default 1."))
                    put("limit", integerProp("Maximum number of lines to return; default 200."))
                },
                required = listOf("path"),
            ),
        ),
        ToolSpec(
            name = "search_files",
            description = "Search text files in the workspace for a regular expression (regex grep) and return matching lines with file paths and line numbers. $PATH_NOTE " +
                "Results are capped at 100 matches; binary files are skipped. $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("pattern", stringProp("Regular expression to search for."))
                    put(
                        "path",
                        stringProp("File or directory relative to the workspace to search in; omit or empty for the workspace root."),
                    )
                },
                required = listOf("pattern"),
            ),
        ),
        ToolSpec(
            name = "glob_files",
            description = "Find workspace files matching a glob pattern (for example `**/*.kt`). $PATH_NOTE " +
                "Results are capped at 200 entries. $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("pattern", stringProp("Glob pattern, for example `**/*.kt` or `src/**`."))
                    put(
                        "path",
                        stringProp("Base directory relative to the workspace; omit or empty for the workspace root."),
                    )
                },
                required = listOf("pattern"),
            ),
        ),
        ToolSpec(
            name = "web_search",
            description = "Search the web and return a short list of results (titles, URLs and snippets). " +
                "Does not access workspace files. Result count is capped at 20.",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("query", stringProp("Search query."))
                    put("count", integerProp("Maximum number of results; default 5, min 1, max 20."))
                },
                required = listOf("query"),
            ),
        ),
        ToolSpec(
            name = "web_fetch",
            description = "Fetch an http(s) URL and return its readable text content. " +
                "Does not access workspace files. Output is capped at maxChars characters (default 12000, max 524288) and truncated when exceeded.",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("url", stringProp("The http or https URL to fetch."))
                    put("maxChars", integerProp("Maximum characters to return; default 12000, max 524288."))
                },
                required = listOf("url"),
            ),
        ),
        ToolSpec(
            name = "device_info",
            description = "Return read-only information about this device, Android version, app and workspace. " +
                "Takes no arguments and does not modify anything.",
            parameters = objectSchema(properties = JsonObject(emptyMap())),
        ),
        ToolSpec(
            name = "write_file",
            description = "Write text content to a file in the workspace, creating parent directories as needed and overwriting any existing file. $PATH_NOTE " +
                "Write access is limited to the sandbox workspace. $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("path", stringProp("File path relative to the workspace."))
                    put("content", stringProp("Complete new file content."))
                },
                required = listOf("path", "content"),
            ),
        ),
        ToolSpec(
            name = "edit_file",
            description = "Replace an exact string in a workspace file with new text. $PATH_NOTE " +
                "The old string must occur exactly once in the file; the edit is rejected if it occurs zero or multiple times. $SHARED_NOTE",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("path", stringProp("File path relative to the workspace."))
                    put("old", stringProp("Exact existing text to replace; must occur exactly once."))
                    put("new", stringProp("Replacement text."))
                },
                required = listOf("path", "old", "new"),
            ),
        ),
        ToolSpec(
            name = "execute_command",
            description = "Run a non-interactive shell command with its working directory in the workspace. " +
                "The shell is NOT confined to the workspace: it runs as the app UID on this device (Android /system/bin/sh, no root), " +
                "so commands can reach anything the app can access. Combined stdout+stderr output is capped at 32 KB and truncated, " +
                "and execution times out after timeoutSeconds (default 30s, max 120s). Prefer dedicated file/search tools for simple operations.",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("command", stringProp("Shell command to run in the workspace."))
                    put("timeoutSeconds", integerProp("Timeout in seconds; default 30, max 120."))
                },
                required = listOf("command"),
            ),
        ),
        ToolSpec(
            name = "debian_status",
            description = "Report status of the agent-managed Debian 12 proot environment (installed? size? path?) and the proot binary availability.",
            parameters = objectSchema(properties = JsonObject(emptyMap())),
        ),
        ToolSpec(
            name = "debian_install",
            description = "Download (16MB) and extract the Debian 12 slim rootfs into the app's private storage, once. Requires network; takes 1-3 minutes. After this, debian_exec can run apt-get/dpkg/full GNU tools. Workspace files remain at /workspace.",
            parameters = objectSchema(properties = JsonObject(emptyMap())),
        ),
        ToolSpec(
            name = "debian_exec",
            description = "Run a bash command inside the Debian proot environment (apt-get works; /workspace bind-mounted; cwd /workspace). Fails with Err if Debian is not installed — call debian_install first. Output capped 32KB.",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("command", stringProp("Bash command to run inside the Debian proot environment; cwd is /workspace."))
                    put("timeoutSeconds", integerProp("Timeout in seconds; default 120, max 600."))
                },
                required = listOf("command"),
            ),
        ),
        ToolSpec(
            name = "debian_remove",
            description = "Delete the Debian rootfs to reclaim space. Workspace files are NOT touched.",
            parameters = objectSchema(properties = JsonObject(emptyMap())),
        ),
        ToolSpec(
            name = "ask_user_question",
            description = "Ask the user a clarifying multiple-choice question and WAIT for their answer. " +
                "Provide 2-4 short options; the user may pick one or type their own answer " +
                "(shown as the last 'Other' option in the UI — do not list a custom-answer option yourself). " +
                "Use when genuinely blocked on a decision.",
            parameters = objectSchema(
                properties = buildJsonObject {
                    put("question", stringProp("The question to ask the user."))
                    put("options", arrayProp("Short answer options (minItems 2, maxItems 4)."))
                },
                required = listOf("question", "options"),
            ),
        ),
    )

    fun spec(name: String): ToolSpec? = specs.firstOrNull { it.name == name }

    private fun stringProp(description: String): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun integerProp(description: String): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", description)
    }

    private fun arrayProp(description: String): JsonObject = buildJsonObject {
        put("type", "array")
        put("description", description)
        put("items", buildJsonObject {
            put("type", "string")
        })
    }

    private fun objectSchema(
        properties: JsonObject,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", properties)
        put("required", JsonArray(required.map { JsonPrimitive(it) }))
        put("additionalProperties", false)
    }
}
