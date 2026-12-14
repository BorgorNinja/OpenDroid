package dev.opendroid.app.data.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class AskUserTool(private val gate: UserQuestionGate?) : ToolExecutor {

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome {
        val question = invocation.arguments.optString("question")?.trim()
            ?: return ToolOutcome.Err("missing question")
        if (question.isEmpty()) return ToolOutcome.Err("missing question")
        val options = (invocation.arguments["options"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.take(4)
            .orEmpty()
        if (options.isEmpty()) return ToolOutcome.Err("missing options: provide at least 1 option")
        val gate = gate ?: return ToolOutcome.Err("Interactive questions are unavailable in this session.")
        val answer = gate.ask(question, options)
        return ToolOutcome.Ok(
            if (answer.isNullOrBlank()) "The user did not answer the question." else "User answered: $answer",
        )
    }

    private fun JsonObject.optString(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
