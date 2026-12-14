package dev.opendroid.app.data.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException

class FileTools(private val root: File) : ToolExecutor {

    private val canonicalRoot: File by lazy { root.canonicalFile }

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome =
        withContext(Dispatchers.IO) {
            try {
                when (invocation.name) {
                    "list_files" -> listFiles(invocation.arguments)
                    "read_file" -> readFile(invocation.arguments)
                    "write_file" -> writeFile(invocation.arguments)
                    "edit_file" -> editFile(invocation.arguments)
                    "search_files" -> searchFiles(invocation.arguments)
                    "glob_files" -> globFiles(invocation.arguments)
                    else -> ToolOutcome.Err("unknown tool")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "error")
            }
        }

    private fun listFiles(args: JsonObject): ToolOutcome {
        val pathArg = args.optString("path") ?: ""
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")
        if (!target.isDirectory) return ToolOutcome.Err("not a directory: ${pathArg.ifEmpty { "." }}")
        val entries = target.listFiles()?.sortedWith(compareBy<File> { it.name.lowercase() }.thenBy { it.name })
            ?: return ToolOutcome.Ok("")
        val lines = entries.map { child ->
            val rel = relativePath(child)
            if (child.isDirectory) "$rel/"
            else "$rel (${child.length()} bytes)"
        }
        return ToolOutcome.Ok(lines.joinToString("\n"))
    }

    private fun readFile(args: JsonObject): ToolOutcome {
        val pathArg = args.optString("path")?.takeIf { it.isNotEmpty() }
            ?: return ToolOutcome.Err("missing path")
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        if (isBinary(target)) return ToolOutcome.Err("binary file")

        val offset = (args.optInt("offset") ?: 1).coerceAtLeast(1)
        val limit = (args.optInt("limit") ?: 200).coerceAtLeast(0)

        val out = StringBuilder()
        var remainingBytes = MAX_READ_BYTES
        var emitted = 0
        target.bufferedReader(Charsets.UTF_8).use { reader ->
            val iter = reader.lineSequence().iterator()
            var lineNo = 0
            while (lineNo < offset - 1 && iter.hasNext()) {
                iter.next()
                lineNo++
            }
            while (emitted < limit && remainingBytes > 0 && iter.hasNext()) {
                val line = iter.next()
                lineNo++
                val formatted = "$lineNo| $line"
                val separatorBytes = if (out.isEmpty()) 0 else 1
                val available = remainingBytes - separatorBytes
                if (available <= 0) break
                val piece = truncateToUtf8Bytes(formatted, available)
                if (piece.isEmpty()) break
                if (out.isNotEmpty()) out.append('\n')
                out.append(piece)
                remainingBytes -= separatorBytes + piece.toByteArray(Charsets.UTF_8).size
                emitted++
                if (piece.length < formatted.length) break
            }
        }
        return ToolOutcome.Ok(out.toString())
    }

    private fun writeFile(args: JsonObject): ToolOutcome {
        val pathArg = args.optString("path")?.takeIf { it.isNotEmpty() }
            ?: return ToolOutcome.Err("missing path")
        val content = args.optString("content")
            ?: return ToolOutcome.Err("missing content")
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        target.parentFile?.mkdirs()
        val bytes = content.toByteArray(Charsets.UTF_8)
        target.writeBytes(bytes)
        return ToolOutcome.Ok("Wrote ${bytes.size} bytes to $pathArg")
    }

    private fun editFile(args: JsonObject): ToolOutcome {
        val pathArg = args.optString("path")?.takeIf { it.isNotEmpty() }
            ?: return ToolOutcome.Err("missing path")
        if (args["replaceAll"] != null) {
            return ToolOutcome.Err("replaceAll is not supported; old must occur exactly once")
        }
        val old = (args.optString("old") ?: args.optString("oldString"))
            ?: return ToolOutcome.Err("missing old")
        val new = (args.optString("new") ?: args.optString("newString"))
            ?: return ToolOutcome.Err("missing new")
        if (old.isEmpty()) return ToolOutcome.Err("old must not be empty")
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        if (isBinary(target)) return ToolOutcome.Err("binary file")

        val text = target.readText(Charsets.UTF_8)
        var count = 0
        var from = 0
        while (true) {
            val idx = text.indexOf(old, from)
            if (idx < 0) break
            count++
            from = idx + old.length
        }
        return when {
            count == 0 -> ToolOutcome.Err("old not found in $pathArg")
            count > 1 -> ToolOutcome.Err("old occurs multiple times in $pathArg")
            else -> {
                target.writeText(text.replace(old, new), Charsets.UTF_8)
                ToolOutcome.Ok("replaced 1 occurrence in $pathArg")
            }
        }
    }

    private fun searchFiles(args: JsonObject): ToolOutcome {
        val pattern = args.optString("pattern")?.takeIf { it.isNotEmpty() }
            ?: return ToolOutcome.Err("missing pattern")
        val regex = try {
            Regex(pattern)
        } catch (e: Exception) {
            return ToolOutcome.Err("invalid pattern: ${e.message ?: pattern}")
        }
        val pathArg = args.optString("path") ?: ""
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")

        val files = mutableListOf<File>()
        if (target.isFile) {
            files.add(target)
        } else if (target.isDirectory) {
            val visited = mutableSetOf<String>()
            collectFiles(target, files, visited, MAX_SEARCH_FILES) { it.name.startsWith(".") }
        } else {
            return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")
        }

        val matches = mutableListOf<String>()
        var scanned = 0
        for (file in files) {
            if (matches.size >= MAX_SEARCH_MATCHES || scanned >= MAX_SEARCH_FILES) break
            scanned++
            try {
                if (isBinary(file)) continue
                val rel = relativePath(file)
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    var lineNo = 0
                    val iter = reader.lineSequence().iterator()
                    while (iter.hasNext() && matches.size < MAX_SEARCH_MATCHES) {
                        val line = iter.next()
                        lineNo++
                        if (regex.containsMatchIn(line)) {
                            matches.add("$rel:$lineNo: $line".take(MAX_MATCH_CHARS))
                        }
                    }
                }
            } catch (e: IOException) {
                continue
            }
        }
        return ToolOutcome.Ok(matches.joinToString("\n"))
    }

    private fun globFiles(args: JsonObject): ToolOutcome {
        val patternArg = args.optString("pattern")?.takeIf { it.isNotBlank() }
            ?: return ToolOutcome.Err("missing pattern")
        val pattern = patternArg.trim().removePrefix("./").removePrefix("/")
        if (pattern.isEmpty()) return ToolOutcome.Err("missing pattern")
        val pathArg = args.optString("path") ?: ""
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")

        val regex = globToRegex(pattern)
        val results = mutableListOf<String>()
        if (target.isFile) {
            val rel = relativePath(target)
            if (regex.matches(target.name) || regex.matches(rel)) results.add(rel)
        } else if (target.isDirectory) {
            val files = mutableListOf<File>()
            val visited = mutableSetOf<String>()
            collectFiles(target, files, visited, MAX_GLOB_SCAN) { false }
            for (file in files) {
                val rel = relativePath(file)
                val baseRel = try {
                    target.canonicalFile.toPath().relativize(file.canonicalFile.toPath()).toString()
                        .replace(File.separatorChar, '/')
                } catch (e: Exception) {
                    rel
                }
                if (regex.matches(baseRel)) results.add(rel)
            }
        } else {
            return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")
        }
        return ToolOutcome.Ok(results.sorted().take(MAX_GLOB_RESULTS).joinToString("\n"))
    }

    private fun collectFiles(
        dir: File,
        out: MutableList<File>,
        visitedDirs: MutableSet<String>,
        cap: Int,
        skipDir: (File) -> Boolean
    ) {
        if (out.size >= cap) return
        val canonical = try {
            dir.canonicalFile
        } catch (e: IOException) {
            return
        }
        if (!visitedDirs.add(canonical.path)) return
        val entries = dir.listFiles()?.sortedWith(compareBy<File> { it.name.lowercase() }.thenBy { it.name })
            ?: return
        for (entry in entries) {
            if (out.size >= cap) return
            if (entry.isDirectory) {
                if (!skipDir(entry)) collectFiles(entry, out, visitedDirs, cap, skipDir)
            } else if (entry.isFile) {
                out.add(entry)
            }
        }
    }

    private fun isBinary(file: File): Boolean {
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) break
                if (n == 0) break
                off += n
            }
            for (i in 0 until off) if (buf[i].toInt() == 0) return true
            return false
        }
    }

    private fun relativePath(file: File): String {
        val canon = try {
            file.canonicalFile
        } catch (e: IOException) {
            file
        }
        val rootPath = canonicalRoot.path
        val path = canon.path
        val rel = when {
            path == rootPath -> ""
            path.startsWith("$rootPath${File.separator}") -> path.substring(rootPath.length + 1)
            else -> path
        }
        return rel.replace(File.separatorChar, '/')
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when {
                c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                    var j = i + 2
                    if (j < glob.length && glob[j] == '/') {
                        sb.append("(?:.*/)?")
                        j++
                    } else {
                        sb.append(".*")
                    }
                    i = j
                }
                c == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                c == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                else -> {
                    sb.append(Regex.escape(c.toString()))
                    i++
                }
            }
        }
        sb.append("$")
        return Regex(sb.toString())
    }

    private fun truncateToUtf8Bytes(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = s.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return s
        var end = maxBytes.coerceAtMost(bytes.size)
        while (end > 0) {
            try {
                return Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, end))
                    .toString()
            } catch (e: CharacterCodingException) {
                end--
            }
        }
        return ""
    }

    private fun JsonObject.optString(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.optInt(key: String): Int? {
        val prim = this[key] as? JsonPrimitive ?: return null
        val raw = prim.contentOrNull ?: prim.content
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }

    private companion object {
        const val MAX_READ_BYTES = 64 * 1024
        const val MAX_SEARCH_FILES = 200
        const val MAX_SEARCH_MATCHES = 100
        const val MAX_MATCH_CHARS = 200
        const val MAX_GLOB_RESULTS = 200
        const val MAX_GLOB_SCAN = 10_000
    }
}
