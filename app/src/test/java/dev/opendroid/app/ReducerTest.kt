package dev.opendroid.app

import dev.opendroid.app.domain.ChatUiState
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.Reducer
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReducerTest {

    private fun event(jsonText: String): ServerEvent {
        val raw = Json.parseToJsonElement(jsonText).jsonObject
        val type = raw["type"]!!.toString().trim('"')
        val data = raw["data"] as? JsonObject ?: JsonObject(emptyMap())
        return ServerEvent(type = type, sessionID = "ses_1", data = data, raw = raw)
    }

    @Test
    fun `text deltas append by ordinal and ended replaces`() {
        var state = ChatUiState()
        state = Reducer.applyEvent(state, event("""{"type":"session.text.started","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.text.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"delta":"Hel"}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.text.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"delta":"lo"}}"""))
        val text = (state.messages.single().parts.single() as TextPart).text
        assertEquals("Hello", text)
        assertTrue(state.busy)

        state = Reducer.applyEvent(state, event("""{"type":"session.text.ended","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"text":"Hello world"}}"""))
        assertEquals("Hello world", (state.messages.single().parts.single() as TextPart).text)

        state = Reducer.applyEvent(state, event("""{"type":"session.execution.succeeded","data":{"sessionID":"ses_1"}}"""))
        assertFalse(state.busy)
    }

    @Test
    fun `reasoning and tool events build one assistant message in order`() {
        var state = ChatUiState()
        state = Reducer.applyEvent(state, event("""{"type":"session.reasoning.started","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.reasoning.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","ordinal":0,"delta":"thinking"}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.tool.input.started","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"t1","name":"edit"}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.tool.input.delta","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"t1","delta":"{\"path\":"}}"""))
        state = Reducer.applyEvent(state, event("""{"type":"session.tool.called","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"t1","input":{"path":"a.kt"},"executed":true}}"""))
        val tool = state.messages.single().parts.filterIsInstance<ToolPart>().single()
        assertEquals(ToolStatus.Running, tool.status)
        assertEquals("edit", tool.name)
        assertTrue(tool.inputPretty.contains("a.kt"))

        state = Reducer.applyEvent(state, event("""{"type":"session.tool.success","data":{"sessionID":"ses_1","assistantMessageID":"msg_1","id":"t1","content":[{"type":"text","text":"Edited a.kt"}],"executed":true}}"""))
        val done = state.messages.single().parts.filterIsInstance<ToolPart>().single()
        assertEquals(ToolStatus.Completed, done.status)
        assertEquals("Edited a.kt", done.output)
        assertTrue(state.messages.single().parts.first() is ReasoningPart)
    }

    @Test
    fun `permission asked adds and replied removes`() {
        var state = ChatUiState()
        state = Reducer.applyEvent(state, event("""{"type":"permission.asked","data":{"id":"per_1","sessionID":"ses_1","action":"edit","resources":["src/a.kt"]}}"""))
        assertEquals(1, state.permissions.size)
        assertEquals("src/a.kt", state.permissions.single().resources.single())
        state = Reducer.applyEvent(state, event("""{"type":"permission.replied","data":{"sessionID":"ses_1","requestID":"per_1","reply":"once"}}"""))
        assertTrue(state.permissions.isEmpty())
    }

    @Test
    fun `unknown events are ignored and server connected bumps refetch`() {
        val state = ChatUiState(busy = true)
        val after = Reducer.applyEvent(state, event("""{"type":"rpc.some.plugin","data":{}}"""))
        assertEquals(state, after)
        val connected = Reducer.applyEvent(state, event("""{"type":"server.connected","data":{}}"""))
        assertEquals(1, connected.refetchTick)
    }

    @Test
    fun `addPermission is idempotent`() {
        val p = PermissionUi("per_1", "ses_1", "shell", listOf("ls"))
        val state = Reducer.addPermission(Reducer.addPermission(ChatUiState(), p), p)
        assertEquals(1, state.permissions.size)
        assertEquals(MessageKind.Assistant, ChatUiState().messages.firstOrNull()?.kind ?: MessageKind.Assistant)
    }
}
