package dev.opendroid.app.domain

import android.content.Context
import java.time.LocalDate

/**
 * OpenCode's system-prompt assembly, ported from upstream (MIT, see
 * assets/prompts/UPSTREAM-LICENSE.txt):
 *  - base:    `packages/core/src/session/runner/prompt/system.txt`
 *  - render:  `packages/core/src/session/system-prompt.ts` (`SessionSystemPrompt.render`)
 *  - routing: `packages/core/src/plugin/optimize.ts` (model-family overrides/appends)
 *  - agents:  `packages/core/src/plugin/agent.ts` (explore/title) and `plan.ts`
 *  - env:     `packages/core/src/instructions/builtins.ts`
 *
 * When connected to a real OpenCode server the *server* runs this assembly;
 * this port is used for Demo mode, the prompt preview in Settings, and any
 * future direct-LLM mode. Variant .txt files were copied verbatim into
 * `assets/prompts/`.
 */
object Prompts {

    private val cache = mutableMapOf<String, String>()

    fun load(context: Context, name: String): String {
        cache[name]?.let { return it }
        val text = try {
            context.assets.open("prompts/$name").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            ""
        }
        cache[name] = text
        return text
    }

    /** Tool-guidance lines, exactly as upstream `render()` builds them — only
     *  for tools actually present. */
    fun toolGuidance(tools: Set<String>): String {
        val instructions = mutableListOf<String>()
        if ("shell" in tools) {
            instructions += "- Prefer dedicated tools over shell commands; fall back to the shell when a tool cannot do what you need."
            instructions += "- Do not chain shell commands with separators like `echo \"====\";` or `printf '---'`; the output becomes noisy in a way that makes the user's side of the conversation worse."
        }
        if ("write" in tools) {
            instructions += "- Use the write tool to create files or completely replace their content. Prefer using the edit tool for targeted changes."
        }
        if ("edit" in tools) {
            instructions += "- Use the edit tool for targeted changes to existing text files. It replaces the exact text in `oldString` with `newString`, and the values must differ. By default, `oldString` must occur exactly once. If it occurs multiple times, include more surrounding context to make it unique or set `replaceAll` to true to replace every occurrence."
        }
        return instructions.joinToString("\n")
    }

    fun toolGuidance(workspacePath: String): String =
        """
        You run on the user's Android phone; your workspace is $workspacePath.
        Use tools to inspect and modify files in the workspace and to use the web instead of guessing.
        Paths must be relative to the workspace and cannot escape it.
        Available tools: list_files, read_file, write_file, edit_file, search_files, glob_files, web_search, web_fetch, execute_command, device_info, debian_status, debian_install, debian_exec, debian_remove, ask_user_question.
        Prefer reading and searching before editing; use web_search before web_fetch.
        The shell (execute_command) is Android /system/bin/sh (toybox), cwd=workspace, with no root access.
        A full Debian 12 (apt/dpkg/bash) environment is available via the debian_* tools (debian_status, debian_install, debian_exec, debian_remove).
        Run debian_status to check; if missing, run debian_install once (16MB download, 1-3 min, requires network), then use debian_exec for apt-get install etc.
        Inside Debian, cwd and /workspace is the same workspace bind.
        The toybox execute_command shell still works without Debian for quick commands.
        Use ask_user_question when you need a decision or clarification from the user — give 2-4 options, and they may also type their own answer.
        File tools can reach the user's shared folder via shared/ paths when a shared folder is configured.
        Explain results briefly.
        Image and video attachments appear inline in user messages; reference them naturally.
        """.trimIndent()

    fun render(prompt: String, tools: Set<String>): String =
        prompt.replace("\${OPENCODE_TOOL_GUIDANCE}", toolGuidance(tools))

    /** How a model-family variant combines with the base prompt (optimize.ts). */
    enum class Combine { Override, Append, AfterFirstLine }

    /**
     * Resolve the effective system prompt for [modelId] like upstream
     * `plugin/optimize.ts`: GPT families *override* the base, Claude/Kimi/Muse
     * *append*, Muse Ember inserts after the first line, everything else
     * uses the base. [agentSystem] (explore/title/custom) replaces all of it.
     */
    fun resolve(
        context: Context,
        modelId: String?,
        tools: Set<String> = setOf("shell", "write", "edit"),
        agentSystem: String? = null,
    ): String {
        if (!agentSystem.isNullOrBlank()) return render(agentSystem, tools)
        val base = render(load(context, "system.txt"), tools)
        val id = modelId.orEmpty().lowercase()
        val file: String?
        val combine: Combine
        when {
            id.contains("gpt-6.2") || id.contains("gpt-6-2") || id.contains("gpt-sol") ||
                id.contains("gpt-astra-latest") || id.contains("gpt-terra") -> {
                file = "gpt-6.2.txt"; combine = Combine.Override
            }
            id.contains("gpt") && id.contains("astra") -> { file = "gpt-astra.txt"; combine = Combine.Override }
            id.contains("gpt") -> { file = "gpt.txt"; combine = Combine.Override }
            id.contains("claude") -> { file = "anthropic.txt"; combine = Combine.Append }
            id.contains("muse-ember") || id.contains("muse_ember") -> { file = "meta-ember.txt"; combine = Combine.AfterFirstLine }
            id.contains("muse") -> { file = "meta.txt"; combine = Combine.Append }
            id.contains("kimi") -> { file = "kimi.txt"; combine = Combine.Append }
            else -> { file = null; combine = Combine.Append }
        }
        if (file == null) return base
        val variant = render(load(context, file), tools)
        if (variant.isBlank()) return base
        return when (combine) {
            Combine.Override -> variant
            Combine.Append -> base.trimEnd() + "\n\n" + variant.trim()
            Combine.AfterFirstLine -> {
                val newline = base.indexOf('\n')
                if (newline == -1) base + "\n" + variant.trim()
                else base.substring(0, newline + 1) + variant.trim() + "\n" + base.substring(newline + 1)
            }
        }
    }

    /** Variant file (or null for base) that upstream would pick for [modelId]. */
    fun variantFileFor(modelId: String?): String = when {
        modelId.isNullOrBlank() -> "system.txt (base)"
        modelId.contains("gpt-6", ignoreCase = true) -> "gpt-6.2.txt"
        modelId.contains("gpt", ignoreCase = true) && modelId.contains("astra", ignoreCase = true) -> "gpt-astra.txt"
        modelId.contains("gpt", ignoreCase = true) -> "gpt.txt"
        modelId.contains("claude", ignoreCase = true) -> "system.txt + anthropic.txt"
        modelId.contains("muse-ember", ignoreCase = true) -> "meta-ember.txt (after first line)"
        modelId.contains("muse", ignoreCase = true) -> "system.txt + meta.txt"
        modelId.contains("kimi", ignoreCase = true) -> "system.txt + kimi.txt"
        else -> "system.txt (base)"
    }

    /** Plan agent instructions (`plugin/plan.ts`), `{directory}` = plan dir. */
    fun planSelected(planDir: String): String =
        "You are in Plan mode. Discuss the plan with the user directly in the conversation. " +
            "Do not create or update plan files unless the user explicitly asks you to; when they do, write them only in:\n$planDir\n\n" +
            "Do not modify any other files or ask a subagent to do so.\n\n" +
            "You remain in Plan mode until the user switches agents. " +
            "If the user asks you to implement changes, do not do so. Tell them they need to switch agents."

    const val PLAN_UNSELECTED: String =
        "You are no longer the Plan agent, so you are NO LONGER in Plan mode. " +
            "The previous Plan restrictions no longer apply. Any Plan mode instructions " +
            "from earlier in this conversation are no longer active."

    /** Explore agent system (`plugin/agent.ts:PROMPT_EXPLORE`) — replaces the base. */
    const val EXPLORE_SYSTEM: String =
        "You are a file search specialist. You excel at thoroughly navigating and exploring codebases.\n\n" +
            "Guidelines:\n" +
            "- Your role is EXCLUSIVELY to search and analyze\n" +
            "- Parallelize independent tool calls for searches and reads whenever possible\n" +
            "- Read the relevant parts of files (search matches and targeted line ranges) rather than whole files\n" +
            "- Return file paths as absolute paths in your final response\n" +
            "- You MUST NOT create, modify, delete, move, or copy files, including temporary files and reports\n" +
            "- Shell commands MUST be read-only. NEVER run commands that write files or change system state\n\n" +
            "Complete the user's search request efficiently and report your findings clearly."

    /** `<env>` block (`instructions/builtins.ts`) with Android-appropriate values. */
    fun envBlock(workingDirectory: String, workspaceRoot: String, isGitRepo: Boolean, tmpDir: String): String =
        """
        Today's date: ${LocalDate.now()}

        Here is some useful information about the environment you are running in:
        <env>
          Working directory: $workingDirectory
          Workspace root folder: $workspaceRoot
          Is directory a git repo: ${if (isGitRepo) "yes" else "no"}
          Platform: android
          Prefer $tmpDir over generic system temporary directories such as /tmp; it is pre-created and approved for external access.
        </env>
        """.trimIndent()
}
