package dev.opendroid.app

import dev.opendroid.app.data.direct.DirectUrls
import dev.opendroid.app.data.local.LocalStoreCodec
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StandaloneTest {

    @Test
    fun `opencode console bases get the inference chat path`() {
        assertEquals(
            "https://opencode.ai/inference/openai/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://opencode.ai/inference"),
        )
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://opencode.ai/inference/go/"),
        )
        assertEquals(
            "https://opencode.ai/inference/v1/models",
            DirectUrls.modelsUrl("https://opencode.ai/inference"),
        )
        assertEquals(
            "https://opencode.ai/inference/go/v1/models",
            DirectUrls.modelsUrl("https://opencode.ai/inference/go"),
        )
    }

    @Test
    fun `generic openai-compatible bases append plain paths`() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://api.openai.com/v1"),
        )
        assertEquals(
            "https://api.openai.com/v1/models",
            DirectUrls.modelsUrl("https://api.openai.com/v1/"),
        )
        // Already-complete URLs are used as-is.
        assertEquals(
            "https://example.com/custom/chat/completions",
            DirectUrls.chatCompletionsUrl("https://example.com/custom/chat/completions"),
        )
    }

    @Test
    fun `local store round-trips sessions and messages`() {
        val data = LocalStoreCodec.Data(
            sessions = listOf(
                SessionItem(
                    id = "ses_1", title = "Hello\nworld", agentId = "plan",
                    modelRef = "gpt-5-nano", createdAt = 100L, updatedAt = 200L,
                )
            ),
            messages = mapOf(
                "ses_1" to listOf(
                    ChatMessage("msg_1", MessageKind.User, text = "hi \"there\"", timeCreated = 100L, finished = true),
                    ChatMessage(
                        "msg_2", MessageKind.Assistant, agentId = "plan", modelRef = "standalone/gpt-5-nano",
                        timeCreated = 200L, finished = true,
                        parts = listOf(
                            ReasoningPart("reasoning-0", "thinking…", completed = true),
                            TextPart("text-1", "answer **bold**"),
                        ),
                    ),
                    ChatMessage(
                        "msg_3", MessageKind.Assistant, timeCreated = 300L, finished = true, isError = true,
                        parts = listOf(
                            ToolPart("error-0", "request", status = ToolStatus.Error, error = "HTTP 401")
                        ),
                    ),
                )
            ),
        )
        val decoded = LocalStoreCodec.decode(LocalStoreCodec.encode(data))
        assertEquals(data, decoded)
    }

    @Test
    fun `local store decode tolerates garbage`() {
        assertEquals(LocalStoreCodec.Data(), LocalStoreCodec.decode(""))
        assertEquals(LocalStoreCodec.Data(), LocalStoreCodec.decode("not json"))
        assertTrue(LocalStoreCodec.decode("""{"sessions":[]}""").sessions.isEmpty())
    }
}
