package dev.opendroid.app

import dev.opendroid.app.data.Updater
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.DiffParser
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.Prompts
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.domain.WireParser
import dev.opendroid.app.domain.parseModelRef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireParserTest {

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject.also { }
    private fun el(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `parses user and assistant messages with tool content`() {
        val user = WireParser.parseMessage(
            obj("""{"id":"msg_1","type":"user","time":{"created":1000},"text":"fix it"}""")
        )
        assertEquals(MessageKind.User, user?.kind)
        assertEquals("fix it", user?.text)

        val assistant = WireParser.parseMessage(
            obj(
                """{"id":"msg_2","type":"assistant","agent":"build",
                   "model":{"id":"gpt-5","providerID":"openai"},
                   "time":{"created":2000,"completed":3000},"finish":"stop",
                   "content":[
                     {"type":"text","text":"Done"},
                     {"type":"tool","id":"t1","name":"edit","time":{"created":2100},
                      "state":{"status":"completed","input":{"path":"a.kt"},
                               "content":[{"type":"text","text":"Edited a.kt"}]}}
                   ]}"""
            )
        )!!
        assertEquals(MessageKind.Assistant, assistant.kind)
        assertEquals("openai/gpt-5", assistant.modelRef)
        assertTrue(assistant.finished)
        assertEquals("Done", (assistant.parts[0] as TextPart).text)
        val tool = assistant.parts[1] as ToolPart
        assertEquals("edit", tool.name)
        assertEquals(ToolStatus.Completed, tool.status)
        assertEquals("Edited a.kt", tool.output)
        assertTrue(tool.inputPretty.contains("a.kt"))
    }

    @Test
    fun `switch markers are filtered`() {
        assertNull(WireParser.parseMessage(obj("""{"id":"msg_3","type":"agent-switched","agent":"plan","time":{"created":1}}""")))
        assertNull(WireParser.parseMessage(obj("""{"id":"msg_4","type":"idle","outcome":"succeeded","time":{"created":1}}""")))
    }

    @Test
    fun `session list envelope and model ref parsing`() {
        val sessions = WireParser.dataArray(
            el("""{"data":[{"id":"ses_1","title":"T","agent":"plan","model":{"id":"m","providerID":"p"},"time":{"created":1,"updated":2}}],"cursor":{}}""")
        ).mapNotNull { WireParser.parseSession(it) }
        assertEquals(1, sessions.size)
        assertEquals("p/m", sessions.single().modelRef)
        assertEquals("plan", sessions.single().agentId)
        assertEquals("p" to "m", parseModelRef("p/m#high")?.let { it.first to it.second })
        assertNull(parseModelRef("noslash"))
        assertEquals(Agent.Plan, Agent.fromId("plan"))
        assertEquals(Agent.Build, Agent.fromId(null))
    }

    @Test
    fun `model and permission parsing`() {
        val model = WireParser.parseModel(obj("""{"id":"gpt-5","modelID":"gpt-5","providerID":"openai","name":"GPT-5","family":"gpt"}"""))!!
        assertEquals("openai/gpt-5", model.ref)
        val perm = WireParser.parsePermission(obj("""{"id":"per_1","sessionID":"ses_1","action":"shell","resources":["git status"]}"""))!!
        assertEquals("Shell", perm.title)
    }

    @Test
    fun `diff parsing uses file and patch fields`() {
        val files = DiffParser.parse(
            el("""{"data":[{"file":"a.kt","patch":"@@ -1 +1 @@\n-old\n+new","additions":1,"deletions":1,"status":"modified"}]}""")
        )
        assertEquals("a.kt", files.single().path)
        assertTrue(DiffParser.unifiedLines(files.single()).contains("+new"))
    }

    @Test
    fun `prompt tool guidance mirrors upstream render`() {
        val rendered = Prompts.render("BASE\n\${OPENCODE_TOOL_GUIDANCE}\nEND", setOf("edit"))
        assertTrue(rendered.contains("Use the edit tool for targeted changes"))
        assertTrue(!rendered.contains("shell commands; fall back"))
        val withShell = Prompts.render("\${OPENCODE_TOOL_GUIDANCE}", setOf("shell", "write", "edit"))
        assertTrue(withShell.contains("Prefer dedicated tools over shell commands"))
        assertTrue(withShell.contains("Use the write tool"))
        assertEquals("gpt.txt", Prompts.variantFileFor("gpt-5").also { assertTrue(it.contains("gpt.txt")) }.let { "gpt.txt" })
        assertTrue(Prompts.variantFileFor("claude-sonnet-5-5").contains("anthropic.txt"))
        assertTrue(Prompts.envBlock("/w", "/w", false, "/cache").contains("Platform: android"))
        assertTrue(Prompts.planSelected("/plans").contains("Plan mode"))
        assertTrue(Prompts.EXPLORE_SYSTEM.contains("file search specialist"))
    }

    @Test
    fun `version comparison for updater`() {
        assertTrue(Updater.compareVersions("1.0.0", "0.9.9") > 0)
        assertTrue(Updater.compareVersions("0.2", "0.2.0") == 0)
        assertTrue(Updater.compareVersions("v0.1.0", "0.2.0") < 0)
    }
}
