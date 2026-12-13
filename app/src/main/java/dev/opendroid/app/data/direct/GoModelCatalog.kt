package dev.opendroid.app.data.direct

import dev.opendroid.app.domain.ModelItem

/**
 * Offline fallback catalog of OpenCode Go models, used when
 * `GET https://opencode.ai/inference/go/openai/v1/models` fails.
 *
 * Generated from `opencode models opencode-go` intersected with
 * `~/.cache/opencode/models.json` (provider `opencode-go`,
 * `status != deprecated`), sorted by id. [ModelItem.contextLimit] /
 * [ModelItem.outputLimit] come from `limit.context` / `limit.output`,
 * [ModelItem.vision] from input modalities containing image/video,
 * [ModelItem.reasoning] from `reasoning` and [ModelItem.toolCalling]
 * from `tool_call`. Consumers sort by name for display if needed.
 */
object GoModelCatalog {

    val models: List<ModelItem> = listOf(
        ModelItem("beam-contributor", "opencode-go", "Beam Contributor", family = "beam", contextLimit = 1048576, outputLimit = 131072, vision = false, reasoning = true, toolCalling = true),
        ModelItem("claude-haiku-5-5", "opencode-go", "Claude Haiku 5.5", family = "claude-haiku", contextLimit = 1000000, outputLimit = 128000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("deepseek-v4-pro", "opencode-go", "DeepSeek V4 Pro", family = "deepseek-pro", contextLimit = 1000000, outputLimit = 384000, vision = false, reasoning = true, toolCalling = true),
        ModelItem("deepseek-v4.1-flash", "opencode-go", "DeepSeek V4.1 Flash 1017", family = "deepseek-flash", contextLimit = 1000000, outputLimit = 384000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("gemini-4-argon", "opencode-go", "Gemini 4 Argon", family = "gemini", contextLimit = 1048576, outputLimit = 65536, vision = true, reasoning = true, toolCalling = true),
        ModelItem("glm-5.3", "opencode-go", "GLM-5.3", family = "glm", contextLimit = 1000000, outputLimit = 131072, vision = false, reasoning = true, toolCalling = true),
        ModelItem("glm-5.3-flash", "opencode-go", "GLM-5.3-Flash", family = "glm-flash", contextLimit = 1000000, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("glm-5.4", "opencode-go", "GLM-5.4", family = "glm", contextLimit = 1000000, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("gpt-5.6-luna", "opencode-go", "GPT-5.6 Luna", family = "gpt-luna", contextLimit = 1050000, outputLimit = 128000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("gpt-6-luna", "opencode-go", "GPT-6 Luna", family = "gpt-luna", contextLimit = 1050000, outputLimit = 128000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("grok-4.7", "opencode-go", "Grok 4.7", family = "grok", contextLimit = 500000, outputLimit = 500000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("hy4", "opencode-go", "Hy4", family = "hy", contextLimit = 1048576, outputLimit = 65536, vision = true, reasoning = true, toolCalling = true),
        ModelItem("hy4-flash", "opencode-go", "Hy4 flash", family = "hy-flash", contextLimit = 1048576, outputLimit = 65536, vision = true, reasoning = true, toolCalling = true),
        ModelItem("iceman-contributor-free", "opencode-go", "Iceman Contributor Free", contextLimit = 262144, outputLimit = 131072, vision = false, reasoning = true, toolCalling = true),
        ModelItem("kimi-k3", "opencode-go", "Kimi K3", family = "kimi", contextLimit = 1048576, outputLimit = 1048576, vision = true, reasoning = true, toolCalling = true),
        ModelItem("kimi-k3.1-pro", "opencode-go", "Kimi K3.1 Pro", family = "kimi-pro", contextLimit = 1048576, outputLimit = 1048576, vision = true, reasoning = true, toolCalling = true),
        ModelItem("longcat-2.5", "opencode-go", "LongCat-2.5", family = "longcat", contextLimit = 1000000, outputLimit = 262144, vision = true, reasoning = true, toolCalling = true),
        ModelItem("mimo-v2.6-flash", "opencode-go", "MiMo-V2.6-Flash", family = "mimo-flash", contextLimit = 1048576, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("mimo-v2.6-pro", "opencode-go", "MiMo-V2.6-Pro", family = "mimo-pro", contextLimit = 1048576, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("minimax-m3", "opencode-go", "MiniMax-M3", family = "minimax-m", contextLimit = 1000000, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("minimax-m3.1-flash", "opencode-go", "MiniMax M3.1 Flash", family = "minimax-m-flash", contextLimit = 1000000, outputLimit = 524288, vision = true, reasoning = true, toolCalling = true),
        ModelItem("minimax-m4", "opencode-go", "MiniMax M4", family = "minimax-m", contextLimit = 1000000, outputLimit = 262144, vision = true, reasoning = true, toolCalling = true),
        ModelItem("muse-ember-1.1-free", "opencode-go", "Muse Ember 1.1 Free", family = "muse-ember-free", contextLimit = 1048576, outputLimit = 270000, vision = true, reasoning = true, toolCalling = true),
        ModelItem("muse-spark-1.2-contributor", "opencode-go", "Muse Spark 1.2 Contributor", family = "muse-spark", contextLimit = 1048576, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("muse-spark-1.3-contributor", "opencode-go", "Muse Spark 1.3 Contributor", family = "muse-spark", contextLimit = 1048576, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("qwen3.7-plus", "opencode-go", "Qwen3.7 Plus", family = "qwen-plus", contextLimit = 1000000, outputLimit = 65536, vision = true, reasoning = true, toolCalling = true),
        ModelItem("qwen3.8-flash", "opencode-go", "Qwen3.8 Flash", family = "qwen-flash", contextLimit = 1000000, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("qwen3.8-max", "opencode-go", "Qwen3.8 Max", family = "qwen-max", contextLimit = 1000000, outputLimit = 131072, vision = true, reasoning = true, toolCalling = true),
        ModelItem("qwen4-max", "opencode-go", "Qwen4 Max", family = "qwen-max", contextLimit = 1000000, outputLimit = 262144, vision = true, reasoning = true, toolCalling = true),
        ModelItem("step-5", "opencode-go", "Step 5", family = "step", contextLimit = 1000000, outputLimit = 65536, vision = true, reasoning = true, toolCalling = true),
        ModelItem("subq-savant-1.4-free", "opencode-go", "SubQ Savant 1.4 Free", family = "subq-savant", contextLimit = 4194304, outputLimit = 4194304, vision = true, reasoning = true, toolCalling = true),
    )

    val defaultModelId: String = "deepseek-v4.1-flash"

    private val byIdIndex: Map<String, ModelItem> = models.associateBy { it.id }

    fun byId(id: String): ModelItem? =
        byIdIndex[id.trim().substringAfterLast('/')]
}
