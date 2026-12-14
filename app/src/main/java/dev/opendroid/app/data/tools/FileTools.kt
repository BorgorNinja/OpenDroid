package dev.opendroid.app.data.tools

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException

class FileTools(private val context: Context, private val sharedFolderUri: String?) : ToolExecutor {

    private val root: File by lazy { Workspace.dir(context) }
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
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> return listSharedFiles(pathArg, route.segments)
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> Unit
        }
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
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> return readSharedFile(pathArg, route.segments, args)
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> Unit
        }
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        if (isBinary(target)) return ToolOutcome.Err("binary file")

        val offset = (args.optInt("offset") ?: 1).coerceAtLeast(1)
        val limit = (args.optInt("limit") ?: 200).coerceAtLeast(0)

        val out = target.bufferedReader(Charsets.UTF_8).use { reader ->
            formatNumberedLines(reader, offset, limit)
        }
        return ToolOutcome.Ok(out)
    }

    private fun writeFile(args: JsonObject): ToolOutcome {
        val pathArg = args.optString("path")?.takeIf { it.isNotEmpty() }
            ?: return ToolOutcome.Err("missing path")
        val content = args.optString("content")
            ?: return ToolOutcome.Err("missing content")
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> return writeSharedFile(pathArg, route.segments, content)
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> Unit
        }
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
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> return editSharedFile(pathArg, route.segments, old, new)
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> Unit
        }
        val target = Workspace.resolveInWorkspace(root, pathArg)
            ?: return ToolOutcome.Err("path escapes workspace")
        if (!target.exists()) return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        if (isBinary(target)) return ToolOutcome.Err("binary file")

        val text = target.readText(Charsets.UTF_8)
        val count = countOccurrences(text, old)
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
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> return searchSharedFiles(pathArg, route.segments, regex)
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> Unit
        }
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
        when (val route = sharedRoute(pathArg)) {
            is SharedRoute.Valid -> {
                val effectivePattern = pattern.removePrefix(SHARED_PREFIX)
                if (effectivePattern.isEmpty()) return ToolOutcome.Err("missing pattern")
                return globSharedFiles(pathArg, route.segments, effectivePattern)
            }
            SharedRoute.Invalid -> return ToolOutcome.Err(SHARED_ESCAPE_MSG)
            SharedRoute.NotShared -> {
                if (pattern.startsWith(SHARED_PREFIX)) {
                    val effectivePattern = pattern.removePrefix(SHARED_PREFIX)
                    if (effectivePattern.isEmpty()) return ToolOutcome.Err("missing pattern")
                    return globSharedFiles(pathArg, emptyList(), effectivePattern)
                }
            }
        }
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

    private fun listSharedFiles(pathArg: String, segments: List<String>): ToolOutcome {
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        val target = resolveShared(tree, segments)
            ?: return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")
        if (!target.isDirectory) return ToolOutcome.Err("not a directory: ${pathArg.ifEmpty { "." }}")
        val basePrefix = segments.joinToString("/")
        val entries = target.listFiles()
            .mapNotNull { child -> child.name?.let { it to child } }
            .sortedWith(compareBy<Pair<String, DocumentFile>> { it.first.lowercase() }.thenBy { it.first })
        val lines = entries.map { (name, child) ->
            val rel = if (basePrefix.isEmpty()) "$SHARED_PREFIX$name" else "$SHARED_PREFIX$basePrefix/$name"
            if (child.isDirectory) "$rel/"
            else "$rel (${child.length()} bytes)"
        }
        return ToolOutcome.Ok(lines.joinToString("\n"))
    }

    private fun readSharedFile(pathArg: String, segments: List<String>, args: JsonObject): ToolOutcome {
        val offset = (args.optInt("offset") ?: 1).coerceAtLeast(1)
        val limit = (args.optInt("limit") ?: 200).coerceAtLeast(0)
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        val target = resolveShared(tree, segments)
            ?: return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        val prefixed = openSharedPrefixed(target)
            ?: return ToolOutcome.Err("could not open file: $pathArg")
        if (prefixed.binary) {
            prefixed.stream.close()
            return ToolOutcome.Err("binary file")
        }
        val out = prefixed.stream.bufferedReader(Charsets.UTF_8).use { reader ->
            formatNumberedLines(reader, offset, limit)
        }
        return ToolOutcome.Ok(out)
    }

    private fun writeSharedFile(pathArg: String, segments: List<String>, content: String): ToolOutcome {
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (segments.isEmpty()) return ToolOutcome.Err("is a directory: $pathArg")
        var parent = tree
        for (segment in segments.dropLast(1)) {
            val found = parent.findFile(segment)
            parent = when {
                found != null && found.isDirectory -> found
                found != null -> return ToolOutcome.Err("not a directory: $pathArg")
                else -> parent.createDirectory(segment)
                    ?: return ToolOutcome.Err("could not create directory: $pathArg")
            }
        }
        val name = segments.last()
        val existing = parent.findFile(name)
        if (existing != null && existing.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        val target = existing ?: parent.createFile(mimeByExtension(name), name)
            ?: return ToolOutcome.Err("could not create file: $pathArg")
        val bytes = content.toByteArray(Charsets.UTF_8)
        val output = try {
            context.contentResolver.openOutputStream(target.uri, "wt")
        } catch (e: Exception) {
            return ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "could not write file: $pathArg")
        } ?: return ToolOutcome.Err("could not open file for writing: $pathArg")
        try {
            output.use { it.write(bytes) }
        } catch (e: Exception) {
            return ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "could not write file: $pathArg")
        }
        return ToolOutcome.Ok("Wrote ${bytes.size} bytes to $pathArg")
    }

    private fun editSharedFile(pathArg: String, segments: List<String>, old: String, new: String): ToolOutcome {
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        val target = resolveShared(tree, segments)
            ?: return ToolOutcome.Err("not found: $pathArg")
        if (target.isDirectory) return ToolOutcome.Err("is a directory: $pathArg")
        val prefixed = openSharedPrefixed(target)
            ?: return ToolOutcome.Err("could not open file: $pathArg")
        if (prefixed.binary) {
            prefixed.stream.close()
            return ToolOutcome.Err("binary file")
        }
        val text = try {
            prefixed.stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            return ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "could not read file: $pathArg")
        }
        val count = countOccurrences(text, old)
        return when {
            count == 0 -> ToolOutcome.Err("old not found in $pathArg")
            count > 1 -> ToolOutcome.Err("old occurs multiple times in $pathArg")
            else -> {
                val bytes = text.replace(old, new).toByteArray(Charsets.UTF_8)
                val output = try {
                    context.contentResolver.openOutputStream(target.uri, "wt")
                } catch (e: Exception) {
                    return ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "could not write file: $pathArg")
                } ?: return ToolOutcome.Err("could not open file for writing: $pathArg")
                try {
                    output.use { it.write(bytes) }
                } catch (e: Exception) {
                    return ToolOutcome.Err(e.message?.takeIf { it.isNotBlank() } ?: "could not write file: $pathArg")
                }
                ToolOutcome.Ok("replaced 1 occurrence in $pathArg")
            }
        }
    }

    private fun searchSharedFiles(pathArg: String, segments: List<String>, regex: Regex): ToolOutcome {
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        val target = resolveShared(tree, segments)
            ?: return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")

        val files = mutableListOf<SharedFileEntry>()
        if (target.isDirectory) {
            val visited = mutableSetOf(target.uri.toString())
            collectSharedFiles(
                target,
                relFromBase = "",
                relFromSharedRoot = segments.joinToString("/"),
                out = files,
                visitedUris = visited,
                cap = MAX_SEARCH_FILES,
                skipDotDirs = true,
            )
        } else if (target.isFile) {
            files.add(
                SharedFileEntry(
                    doc = target,
                    name = target.name ?: segments.lastOrNull().orEmpty(),
                    relFromBase = target.name ?: segments.lastOrNull().orEmpty(),
                    relFromSharedRoot = segments.joinToString("/"),
                ),
            )
        } else {
            return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")
        }

        val matches = mutableListOf<String>()
        var scanned = 0
        for (entry in files) {
            if (matches.size >= MAX_SEARCH_MATCHES || scanned >= MAX_SEARCH_FILES) break
            scanned++
            try {
                val prefixed = openSharedPrefixed(entry.doc) ?: continue
                if (prefixed.binary) {
                    prefixed.stream.close()
                    continue
                }
                val displayRel = if (entry.relFromSharedRoot.isEmpty()) entry.name else entry.relFromSharedRoot
                val rel = "$SHARED_PREFIX$displayRel"
                prefixed.stream.bufferedReader(Charsets.UTF_8).use { reader ->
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

    private fun globSharedFiles(pathArg: String, segments: List<String>, pattern: String): ToolOutcome {
        if (sharedFolderUri.isNullOrBlank()) return ToolOutcome.Err(NO_SHARED_FOLDER_MSG)
        val tree = sharedTree() ?: return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        if (!tree.exists()) return ToolOutcome.Err(SHARED_UNAVAILABLE_MSG)
        val target = resolveShared(tree, segments)
            ?: return ToolOutcome.Err("not found: ${pathArg.ifEmpty { "." }}")

        val regex = globToRegex(pattern)
        val results = mutableListOf<String>()
        if (target.isDirectory) {
            val files = mutableListOf<SharedFileEntry>()
            val visited = mutableSetOf(target.uri.toString())
            collectSharedFiles(
                target,
                relFromBase = "",
                relFromSharedRoot = segments.joinToString("/"),
                out = files,
                visitedUris = visited,
                cap = MAX_GLOB_SCAN,
                skipDotDirs = false,
            )
            for (entry in files) {
                if (regex.matches(entry.relFromBase)) {
                    results.add("$SHARED_PREFIX${entry.relFromSharedRoot}")
                }
            }
        } else if (target.isFile) {
            val relFromSharedRoot = segments.joinToString("/")
            val name = target.name ?: segments.lastOrNull().orEmpty()
            if (regex.matches(name) || regex.matches(relFromSharedRoot)) {
                results.add("$SHARED_PREFIX$relFromSharedRoot")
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

    private fun collectSharedFiles(
        dir: DocumentFile,
        relFromBase: String,
        relFromSharedRoot: String,
        out: MutableList<SharedFileEntry>,
        visitedUris: MutableSet<String>,
        cap: Int,
        skipDotDirs: Boolean
    ) {
        if (out.size >= cap) return
        val entries = dir.listFiles()
            .mapNotNull { child -> child.name?.let { it to child } }
            .sortedWith(compareBy<Pair<String, DocumentFile>> { it.first.lowercase() }.thenBy { it.first })
        for ((name, entry) in entries) {
            if (out.size >= cap) return
            val childRelFromBase = if (relFromBase.isEmpty()) name else "$relFromBase/$name"
            val childRelFromSharedRoot =
                if (relFromSharedRoot.isEmpty()) name else "$relFromSharedRoot/$name"
            if (entry.isDirectory) {
                if (skipDotDirs && name.startsWith(".")) continue
                if (!visitedUris.add(entry.uri.toString())) continue
                collectSharedFiles(entry, childRelFromBase, childRelFromSharedRoot, out, visitedUris, cap, skipDotDirs)
            } else {
                out.add(
                    SharedFileEntry(
                        doc = entry,
                        name = name,
                        relFromBase = childRelFromBase,
                        relFromSharedRoot = childRelFromSharedRoot,
                    ),
                )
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
            return isBinaryChunk(buf, off)
        }
    }

    private fun isBinaryChunk(buf: ByteArray, length: Int): Boolean {
        for (i in 0 until length) if (buf[i].toInt() == 0) return true
        return false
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

    private fun formatNumberedLines(reader: BufferedReader, offset: Int, limit: Int): String {
        val out = StringBuilder()
        var remainingBytes = MAX_READ_BYTES
        var emitted = 0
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
        return out.toString()
    }

    private fun countOccurrences(text: String, old: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val idx = text.indexOf(old, from)
            if (idx < 0) break
            count++
            from = idx + old.length
        }
        return count
    }

    private fun sharedRoute(pathArg: String): SharedRoute {
        if (!pathArg.startsWith(SHARED_PREFIX)) return SharedRoute.NotShared
        val rest = pathArg.substring(SHARED_PREFIX.length)
        if (rest.startsWith("/")) return SharedRoute.Invalid
        val rawSegments = rest.split('/')
        if (rawSegments.any { it == ".." || it.contains('\u0000') }) return SharedRoute.Invalid
        return SharedRoute.Valid(rawSegments.filter { it.isNotEmpty() && it != "." })
    }

    private fun sharedTree(): DocumentFile? {
        val uriString = sharedFolderUri?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { DocumentFile.fromTreeUri(context, Uri.parse(uriString)) }.getOrNull()
    }

    private fun resolveShared(tree: DocumentFile, segments: List<String>): DocumentFile? {
        var current = tree
        for (segment in segments) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun openSharedPrefixed(doc: DocumentFile): PrefixedInput? {
        val input = context.contentResolver.openInputStream(doc.uri) ?: return null
        val buf = ByteArray(8192)
        var off = 0
        try {
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n <= 0) break
                off += n
            }
        } catch (e: Exception) {
            input.close()
            throw e
        }
        val binary = isBinaryChunk(buf, off)
        val combined = SequenceInputStream(ByteArrayInputStream(buf, 0, off), input)
        return PrefixedInput(combined, binary)
    }

    private fun mimeByExtension(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension.isEmpty()) return "text/plain"
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) }
            .getOrNull() ?: "text/plain"
    }

    private fun JsonObject.optString(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.optInt(key: String): Int? {
        val prim = this[key] as? JsonPrimitive ?: return null
        val raw = prim.contentOrNull ?: prim.content
        return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }

    private sealed interface SharedRoute {
        data class Valid(val segments: List<String>) : SharedRoute
        object Invalid : SharedRoute
        object NotShared : SharedRoute
    }

    private data class SharedFileEntry(
        val doc: DocumentFile,
        val name: String,
        val relFromBase: String,
        val relFromSharedRoot: String,
    )

    private data class PrefixedInput(
        val stream: InputStream,
        val binary: Boolean,
    )

    private companion object {
        const val MAX_READ_BYTES = 64 * 1024
        const val MAX_SEARCH_FILES = 200
        const val MAX_SEARCH_MATCHES = 100
        const val MAX_MATCH_CHARS = 200
        const val MAX_GLOB_RESULTS = 200
        const val MAX_GLOB_SCAN = 10_000
        const val SHARED_PREFIX = "shared/"
        const val NO_SHARED_FOLDER_MSG =
            "No shared folder configured. The user can pick one in Settings → Tools."
        const val SHARED_ESCAPE_MSG = "path escapes shared folder"
        const val SHARED_UNAVAILABLE_MSG = "shared folder unavailable"
    }
}
