package dev.opendroid.app

import dev.opendroid.app.data.direct.DirectUrls
import dev.opendroid.app.data.direct.GoModelCatalog
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.settings.DEFAULT_LLM_BASE_URL
import dev.opendroid.app.data.settings.DEFAULT_LLM_MODEL
import dev.opendroid.app.data.settings.GO_LLM_BASE_URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoModelsTest {

    // ---- fixed Go endpoint -------------------------------------------------

    @Test
    fun `go base url is the fixed opencode go endpoint`() {
        assertEquals("https://opencode.ai/inference/go/openai/v1", GO_LLM_BASE_URL)
        assertEquals(GO_LLM_BASE_URL, DEFAULT_LLM_BASE_URL)
        assertEquals(GO_LLM_BASE_URL, AppSettings().llmBaseUrl)
    }

    @Test
    fun `go base derives models and chat urls under openai v1`() {
        val models = DirectUrls.modelsUrl(GO_LLM_BASE_URL)
        val chat = DirectUrls.chatCompletionsUrl(GO_LLM_BASE_URL)
        assertEquals("https://opencode.ai/inference/go/openai/v1/models", models)
        assertEquals("https://opencode.ai/inference/go/openai/v1/chat/completions", chat)
        assertTrue(models.endsWith("/openai/v1/models"))
        assertTrue(chat.endsWith("/openai/v1/chat/completions"))
    }

    @Test
    fun `go base with trailing slash never double-prefixes`() {
        val base = "https://opencode.ai/inference/go/openai/v1/"
        val models = DirectUrls.modelsUrl(base)
        val chat = DirectUrls.chatCompletionsUrl(base)
        assertEquals("https://opencode.ai/inference/go/openai/v1/models", models)
        assertEquals("https://opencode.ai/inference/go/openai/v1/chat/completions", chat)
        assertFalse(models.contains("openai/v1/openai"))
        assertFalse(models.contains("openai/v1/v1"))
        assertFalse(chat.contains("openai/v1/openai"))
        assertFalse(chat.contains("openai/v1/v1"))
        assertFalse(chat.contains("chat/completions/chat/completions"))
    }

    @Test
    fun `already complete go urls are used as-is`() {
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://opencode.ai/inference/go/openai/v1/chat/completions"),
        )
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/models",
            DirectUrls.modelsUrl("https://opencode.ai/inference/go/openai/v1/models"),
        )
    }

    @Test
    fun `legacy inference bases still derive the openai v1 chat path`() {
        assertEquals(
            "https://opencode.ai/inference/openai/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://opencode.ai/inference"),
        )
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/chat/completions",
            DirectUrls.chatCompletionsUrl("https://opencode.ai/inference/go/"),
        )
        assertTrue(DirectUrls.modelsUrl("https://opencode.ai/inference").endsWith("/models"))
        assertTrue(DirectUrls.modelsUrl("https://opencode.ai/inference/go").endsWith("/models"))
    }

    // ---- default model ------------------------------------------------------

    @Test
    fun `default model is deepseek v4 1 flash everywhere`() {
        assertEquals("deepseek-v4.1-flash", DEFAULT_LLM_MODEL)
        assertEquals("deepseek-v4.1-flash", GoModelCatalog.defaultModelId)
        assertEquals(DEFAULT_LLM_MODEL, GoModelCatalog.defaultModelId)
        assertEquals(GoModelCatalog.defaultModelId, AppSettings().llmModel)
    }

    // ---- Go model catalog ---------------------------------------------------

    @Test
    fun `catalog is non-empty sorted and has unique bare ids`() {
        val ids = GoModelCatalog.models.map { it.id }
        assertTrue("catalog must not be empty", ids.isNotEmpty())
        assertEquals("catalog ids must be sorted", ids.sorted(), ids)
        assertEquals("catalog ids must be unique", ids.size, ids.toSet().size)
        for (id in ids) {
            assertTrue("model id must be non-blank: '$id'", id.isNotBlank())
            assertEquals("model id must not be blank-padded: '$id'", id, id.trim())
            assertFalse("model id must be bare, no provider/ prefix: '$id'", id.contains('/'))
            assertFalse("model id must not look like provider/model: '$id'", id.startsWith("opencode-go/"))
        }
    }

    @Test
    fun `catalog contains the default model and byId resolves every entry`() {
        val defaultEntry = GoModelCatalog.byId("deepseek-v4.1-flash")
        assertNotNull(defaultEntry)
        assertEquals("deepseek-v4.1-flash", defaultEntry!!.id)
        assertNotNull(GoModelCatalog.byId(GoModelCatalog.defaultModelId))
        assertTrue(GoModelCatalog.models.map { it.id }.contains(GoModelCatalog.defaultModelId))
        for (model in GoModelCatalog.models) {
            val resolved = GoModelCatalog.byId(model.id)
            assertNotNull("byId(${model.id}) must resolve", resolved)
            assertEquals(model.id, resolved!!.id)
        }
        assertNull(GoModelCatalog.byId("definitely-not-a-go-model"))
        assertNull(GoModelCatalog.byId(""))
    }

    // ---- sample Go /models payload -------------------------------------------
    // DirectLlmRepository.listModels parses `data[].id` inline (no pure public
    // helper is exposed), so this pins the wire shape the picker relies on and
    // ties the payload's default model to the catalog.

    @Test
    fun `sample go models payload ids extract and tolerate extra fields`() {
        val payload = """
            {"object":"list","data":[
              {"id":"deepseek-v4.1-flash","object":"model","name":"DeepSeek V4.1 Flash",
               "family":"deepseek","limit":{"context":128000,"output":8192},
               "modalities":["text"],"capabilities":{"reasoning":true,"tool_call":true}},
              {"id":"glm-5.1","object":"model","name":"GLM-5.1","family":"glm",
               "limit":{"context":256000,"output":16384},
               "modalities":["text","image"],"capabilities":{"reasoning":true}},
              {"id":"kimi-k2.5","object":"model","name":"Kimi K2.5","family":"kimi",
               "modalities":["text"],"capabilities":{}},
              {"object":"model","name":"no id at all"},
              {"id":"  ","object":"model","name":"blank id"}
            ]}
        """.trimIndent()
        val root = Json.parseToJsonElement(payload) as JsonObject
        val ids = (root["data"] as JsonArray).mapNotNull { el ->
            val id = ((el as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull()
            id?.takeIf { it.isNotBlank() }
        }
        assertEquals(listOf("deepseek-v4.1-flash", "glm-5.1", "kimi-k2.5"), ids)
        assertTrue(ids.contains(GoModelCatalog.defaultModelId))
        assertNotNull(GoModelCatalog.byId(ids.first()))
        assertTrue(ids.all { !it.contains('/') })
    }

    private fun JsonPrimitive.contentOrNull(): String? =
        if (isString) content else null
}
