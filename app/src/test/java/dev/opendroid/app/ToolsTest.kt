package dev.opendroid.app

import dev.opendroid.app.data.tools.DebianEnv
import dev.opendroid.app.data.tools.ToolContracts
import dev.opendroid.app.data.tools.Workspace
import dev.opendroid.app.data.tools.htmlToText
import dev.opendroid.app.data.tools.parseDdgResults
import dev.opendroid.app.domain.Prompts
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.ui.components.toolOutputPreview
import dev.opendroid.app.ui.components.toolSummaryLine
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
        "debian_status", "debian_install", "debian_exec", "debian_remove",
        "ask_user_question",
    )

    @Test
    fun `tool contracts expose exactly the fifteen tools`() {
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
    fun `ask_user_question is read only not write and present in specs`() {
        assertTrue(
            "ask_user_question must be in readOnlyNames: ${ToolContracts.readOnlyNames}",
            "ask_user_question" in ToolContracts.readOnlyNames,
        )
        assertFalse(
            "ask_user_question must not be in writeNames: ${ToolContracts.writeNames}",
            "ask_user_question" in ToolContracts.writeNames,
        )
        assertTrue(
            "specs must contain ask_user_question",
            ToolContracts.specs.any { it.name == "ask_user_question" },
        )
    }

    // Assertions adapted to A1's landed ChatComponents.kt:
    // execute_command = "Ran ${command.take(64)}", debian_exec =
    // "Debian: ${command.take(56)}", unknown tools -> displayTitle,
    // toolOutputPreview suffix is "… (+N more lines)".

    private fun toolPart(
        name: String,
        inputPretty: String = "",
        title: String? = null,
    ): ToolPart = ToolPart(id = "test-$name", name = name, inputPretty = inputPretty, title = title)

    @Test
    fun `toolSummaryLine for execute_command starts with Ran and is length bounded`() {
        val inputPretty = """{"command":"ls -la /some/very/long/path/that/keeps/going/on/and/on/and/on"}"""
        val line = toolSummaryLine(toolPart(name = "execute_command", inputPretty = inputPretty))
        assertTrue("summary must start with 'Ran ls -la': $line", line.startsWith("Ran ls -la"))
        assertTrue(
            "summary length ${line.length} must be bounded (<= 68: 'Ran ' + command.take(64))",
            line.length <= 68,
        )
        assertTrue(
            "summary length ${line.length} must be shorter than the raw input (${inputPretty.length})",
            line.length < inputPretty.length,
        )
        assertFalse("summary must be a single line: $line", line.contains("\n"))
    }

    @Test
    fun `toolSummaryLine for read_file shows Read and path`() {
        val line = toolSummaryLine(
            toolPart(name = "read_file", inputPretty = """{"path":"src/main.kt"}"""),
        )
        assertEquals("Read src/main.kt", line)
    }

    @Test
    fun `toolSummaryLine for web_search shows Searched web and query`() {
        val line = toolSummaryLine(
            toolPart(name = "web_search", inputPretty = """{"query":"kotlin android"}"""),
        )
        assertEquals("Searched web: kotlin android", line)
    }

    @Test
    fun `toolSummaryLine for debian_exec shows Debian prefix and command`() {
        val line = toolSummaryLine(
            toolPart(name = "debian_exec", inputPretty = """{"command":"apt-get update"}"""),
        )
        assertEquals("Debian: apt-get update", line)
    }

    @Test
    fun `toolSummaryLine for unknown tool falls back to displayTitle then name`() {
        assertEquals(
            "some_unknown_tool",
            toolSummaryLine(toolPart(name = "some_unknown_tool", inputPretty = """{"foo":"bar"}""")),
        )
        assertEquals(
            "Fancy Title",
            toolSummaryLine(
                toolPart(name = "some_unknown_tool", inputPretty = """{"foo":"bar"}""", title = "Fancy Title"),
            ),
        )
    }

    @Test
    fun `toolOutputPreview caps lines at default and appends more-lines suffix`() {
        val text = (1..10).joinToString("\n") { "line$it" }
        val preview = toolOutputPreview(text)
        assertTrue("preview must contain the first line: $preview", preview.contains("line1"))
        assertTrue("preview must contain the sixth line: $preview", preview.contains("line6"))
        assertFalse("preview must not contain line7 beyond the cap: $preview", preview.contains("line7"))
        assertFalse("preview must not contain line10 beyond the cap: $preview", preview.contains("line10"))
        assertTrue(
            "preview must append '(+4 more lines)' for 10 lines capped at 6: $preview",
            preview.contains("(+4 more lines)"),
        )
    }

    @Test
    fun `toolOutputPreview respects maxLines and leaves short text unchanged`() {
        val text = (1..10).joinToString("\n") { "line$it" }
        val preview = toolOutputPreview(text, maxLines = 2)
        assertTrue(preview.contains("line2"))
        assertFalse(preview.contains("line3"))
        assertTrue(
            "preview must append '(+8 more lines)' for 10 lines capped at 2: $preview",
            preview.contains("(+8 more lines)"),
        )
        val short = "a\nb\nc"
        assertEquals(short, toolOutputPreview(short))
        assertEquals("", toolOutputPreview(""))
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

    @Test
    fun `prompts tool guidance mentions Debian via debian_install and apt`() {
        val guidance = Prompts.toolGuidance("/data/data/com.termux/files/home/workspace")
        assertTrue("guidance must mention debian_install", guidance.contains("debian_install"))
        assertTrue("guidance must mention apt", guidance.contains("apt"))
    }

    @Test
    fun `prompts tool guidance mentions ask_user_question options and shared folder`() {
        val guidance = Prompts.toolGuidance("/data/data/com.termux/files/home/workspace")
        assertTrue("guidance must mention ask_user_question", guidance.contains("ask_user_question"))
        assertTrue("guidance must mention giving 2-4 options", guidance.contains("2-4 options"))
        assertTrue("guidance must mention the shared/ folder", guidance.contains("shared/"))
    }

    @Test
    fun `DebianEnv prootArgv builds proot bash command with workspace bind`() {
        val prootPath = "/data/data/dev.opendroid.app/files/proot"
        val rootfs = File("/data/data/dev.opendroid.app/files/debian-rootfs")
        val workspace = File("/data/data/dev.opendroid.app/files/workspace")
        val command = "apt-get update && echo hello"
        val argv = DebianEnv.prootArgv(prootPath, rootfs, workspace, command)
        assertTrue("argv must contain prootPath: $argv", argv.contains(prootPath))
        assertTrue("argv must contain rootfs path: $argv", argv.any { it.contains(rootfs.path) })
        val bind = "${workspace.path}:/workspace"
        assertTrue(
            "argv must contain -b $bind bind: $argv",
            argv.zipWithNext().any { (flag, value) -> flag == "-b" && value == bind } ||
                argv.any { it == "-b$bind" },
        )
        val envIndex = argv.indexOf("-i")
        assertTrue(
            "argv must contain env -i PATH: $argv",
            envIndex > 0 && argv[envIndex - 1].endsWith("env") &&
                argv.getOrNull(envIndex + 1)?.startsWith("PATH=") == true,
        )
        assertTrue(
            "argv must contain bash -lc: $argv",
            argv.zipWithNext().any { (shell, flag) ->
                (shell == "bash" || shell.endsWith("/bash")) && flag == "-lc"
            },
        )
        assertEquals(command, argv.last())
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
