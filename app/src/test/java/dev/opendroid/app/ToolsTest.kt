package dev.opendroid.app

import dev.opendroid.app.data.tools.ToolContracts
import dev.opendroid.app.data.tools.Workspace
import dev.opendroid.app.data.tools.htmlToText
import dev.opendroid.app.data.tools.parseDdgResults
import dev.opendroid.app.domain.Prompts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {

    private val expectedToolNames = setOf(
        "list_files", "read_file", "write_file", "edit_file", "search_files",
        "glob_files", "web_search", "web_fetch", "execute_command", "device_info",
    )

    @Test
    fun `tool contracts expose exactly the ten tools`() {
        val names = ToolContracts.specs.map { it.name }
        assertEquals("spec names must be unique", names.size, names.toSet().size)
        assertEquals(expectedToolNames, names.toSet())
    }

    @Test
    fun `tool contracts read only and write names are disjoint`() {
        val overlap = ToolContracts.readOnlyNames.intersect(ToolContracts.writeNames)
        assertTrue("readOnlyNames and writeNames must be disjoint, overlap=$overlap", overlap.isEmpty())
        val names = ToolContracts.specs.map { it.name }.toSet()
        assertTrue("readOnlyNames must be a subset of spec names", names.containsAll(ToolContracts.readOnlyNames))
        assertTrue("writeNames must be a subset of spec names", names.containsAll(ToolContracts.writeNames))
    }

    @Test
    fun `every tool spec has a description and parameters with properties`() {
        assertTrue("specs must not be empty", ToolContracts.specs.isNotEmpty())
        for (spec in ToolContracts.specs) {
            assertTrue("description must be non-blank for ${spec.name}", spec.description.isNotBlank())
            assertTrue(
                "parameters must be JSON with properties for ${spec.name}: ${spec.parameters}",
                spec.parameters.containsKey("properties"),
            )
        }
    }

    @Test
    fun `resolveInWorkspace resolves relative paths inside root`() {
        val root = createTempDir("opendroid-tools-test")
        val resolved = Workspace.resolveInWorkspace(root, "sub/dir/file.txt")
        assertNotNull(resolved)
        assertEquals(File(root, "sub/dir/file.txt").canonicalFile, resolved!!.canonicalFile)
    }

    @Test
    fun `resolveInWorkspace empty path resolves to root`() {
        val root = createTempDir("opendroid-tools-test")
        val resolved = Workspace.resolveInWorkspace(root, "")
        assertNotNull(resolved)
        assertEquals(root.canonicalFile, resolved!!.canonicalFile)
    }

    @Test
    fun `resolveInWorkspace rejects escapes and absolute paths outside root`() {
        val root = createTempDir("opendroid-tools-test")
        assertNull(Workspace.resolveInWorkspace(root, "../escape.txt"))
        assertNull(Workspace.resolveInWorkspace(root, "sub/../../escape.txt"))
        assertNull(Workspace.resolveInWorkspace(root, File(root.parentFile, "outside.txt").absolutePath))
        assertNull(Workspace.resolveInWorkspace(root, "/etc/passwd"))
    }

    @Test
    fun `parseDdgResults extracts titles urls and snippets from uddg links`() {
        val results = parseDdgResults(ddgHtml, 10)
        assertEquals(2, results.size)
        assertEquals("Kotlin & Android Docs", results[0].title)
        assertEquals("https://example.com/kotlin?lang=en&v=2", results[0].url)
        assertEquals("Learn Kotlin fast with 'examples' & tutorials, 5 > 3 ways.", results[0].snippet)
        assertEquals("Home | Kotlin Programming Language", results[1].title)
        assertEquals("https://kotlinlang.org/docs/home.html", results[1].url)
        assertEquals("Official Kotlin documentation & guides.", results[1].snippet)
        assertEquals(1, parseDdgResults(ddgHtml, 1).size)
    }

    @Test
    fun `htmlToText strips script and style content tags and unescapes entities`() {
        val html = """
            <html><head><title>Page</title><style>body { color: red; }</style><script>var secret = "hidden-value";</script></head><body><p>Tom &amp; Jerry &#39;cartoon&#39;</p><p>5 &gt; 3 and also 2 &lt; 4 overall</p></body></html>
        """.trimIndent()
        val text = htmlToText(html, 10_000)
        assertTrue(text.contains("Tom & Jerry 'cartoon'"))
        assertTrue(text.contains("5 > 3 and also 2"))
        assertFalse("script content must be stripped", text.contains("hidden-value"))
        assertFalse("style content must be stripped", text.contains("color: red"))
        assertFalse(text.contains("<script"))
        assertFalse(text.contains("<p>"))
        assertFalse(text.contains("&amp;"))
        assertFalse(text.contains("&#39;"))
        assertFalse(text.contains("&gt;"))
        assertFalse(text.contains("&lt;"))
    }

    @Test
    fun `htmlToText caps output at maxChars`() {
        val html = "<p>" + "abcdefghij".repeat(50) + "</p>"
        val text = htmlToText(html, 25)
        assertTrue("length ${text.length} must be <= 25", text.length <= 25)
        assertTrue(text.startsWith("abcdefghijabc"))
    }

    @Test
    fun `prompts tool guidance mentions workspace tools and shell`() {
        val workspace = "/data/data/com.termux/files/home/workspace"
        val guidance = Prompts.toolGuidance(workspace)
        assertTrue("guidance must contain the workspace path", guidance.contains(workspace))
        for (name in expectedToolNames) {
            assertTrue("guidance must mention tool $name", guidance.contains(name))
        }
        assertTrue(guidance.contains("/system/bin/sh"))
        assertTrue(guidance.contains("toybox"))
    }

    private val ddgHtml = """
        <div class="result results_links results_links_deep web-result">
        <h2 class="result__title"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fkotlin%3Flang%3Den%26v%3D2&amp;rut=abc123">Kotlin &amp; Android Docs</a></h2>
        <a rel="nofollow" class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fkotlin%3Flang%3Den%26v%3D2&amp;rut=abc123">Learn Kotlin fast with &#39;examples&#39; &amp; tutorials, 5 &gt; 3 ways.</a>
        </div>
        <div class="result results_links results_links_deep web-result">
        <h2 class="result__title"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fhome.html&amp;rut=def456">Home | Kotlin Programming Language</a></h2>
        <a rel="nofollow" class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fhome.html&amp;rut=def456">Official Kotlin documentation &amp; guides.</a>
        </div>
    """.trimIndent()
}
