package dev.opendroid.app.data.tools

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private const val DEBIAN_HEAD_BYTES = 14 * 1024
private const val DEBIAN_TAIL_BYTES = 14 * 1024
private const val DEBIAN_MAX_COMBINED_BYTES = 32 * 1024
private const val DEBIAN_TRUNCATION_MARKER = "\n…[middle truncated]…\n"
private const val DEBIAN_READER_GRACE_MS = 2_000L
private const val DEBIAN_READ_BUFFER_BYTES = 8 * 1024

class DebianTools(private val context: Context) : ToolExecutor {

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome = try {
        when (invocation.name) {
            TOOL_DEBIAN_STATUS -> debianStatus()
            TOOL_DEBIAN_INSTALL -> debianInstall()
            TOOL_DEBIAN_EXEC -> executeFromArguments(invocation.arguments)
            TOOL_DEBIAN_REMOVE -> debianRemove()
            else -> ToolOutcome.Err("unknown tool: ${invocation.name}")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ToolOutcome.Err("${invocation.name}: ${e.message ?: e.javaClass.simpleName}")
    }

    private suspend fun debianStatus(): ToolOutcome = withContext(Dispatchers.IO) {
        try {
            val prootPath = DebianEnv.prootPath(context)
            val prootExists = File(prootPath.absolutePath).exists()
            ToolOutcome.Ok(
                "${DebianEnv.statusText(context)}\nproot binary: ${prootPath.absolutePath} (exists: $prootExists)",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.Err("debian_status: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun debianInstall(): ToolOutcome {
        val lastProgress = AtomicReference<String?>(null)
        return try {
            val summary = withContext(Dispatchers.IO) {
                DebianEnv.install(context) { phase, downloadedBytes, totalBytes ->
                    lastProgress.set(
                        if (totalBytes > 0) {
                            "$phase: $downloadedBytes/$totalBytes bytes"
                        } else {
                            "$phase: $downloadedBytes bytes"
                        },
                    )
                }
            }
            val progress = lastProgress.get()
            ToolOutcome.Ok(
                if (!progress.isNullOrBlank() && !summary.contains(progress)) {
                    "$summary\nLast progress: $progress"
                } else {
                    summary
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.Err(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun debianRemove(): ToolOutcome {
        return try {
            withContext(Dispatchers.IO) {
                DebianEnv.remove(context)
            }
            ToolOutcome.Ok("Debian environment removed. Workspace untouched.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.Err(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun executeFromArguments(arguments: JsonObject): ToolOutcome {
        val command = arguments.stringValue("command") ?: arguments.stringValue("cmd")
            ?: return ToolOutcome.Err("debian_exec: missing or non-string 'command' argument")
        val timeoutKey = listOf("timeoutSeconds", "timeout_seconds", "timeout")
            .firstOrNull { arguments.containsKey(it) }
        val timeoutSeconds = if (timeoutKey == null) {
            DEFAULT_TIMEOUT_SECONDS
        } else {
            (arguments[timeoutKey] as? JsonPrimitive)?.content?.toIntOrNull()
                ?: return ToolOutcome.Err("debian_exec: 'timeoutSeconds' must be an integer")
        }
        return executeCommand(command, timeoutSeconds)
    }

    suspend fun executeCommand(command: String, timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS): ToolOutcome {
        if (command.isBlank()) {
            return ToolOutcome.Err("debian_exec: command must not be blank")
        }
        if (!DebianEnv.isInstalled(context)) {
            return ToolOutcome.Err("Debian is not installed. Call debian_install first (one-time 16MB download).")
        }
        val timeout = timeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
        return withContext(Dispatchers.IO) {
            var process: Process? = null
            try {
                val dir = Workspace.dir(context)
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                if (!dir.isDirectory) {
                    return@withContext ToolOutcome.Err(
                        "debian_exec: workspace directory unavailable: ${dir.absolutePath}",
                    )
                }
                val argv = DebianEnv.prootArgv(
                    DebianEnv.prootPath(context).absolutePath,
                    DebianEnv.rootfsDir(context),
                    dir,
                    command,
                )
                val builder = ProcessBuilder(argv)
                    .directory(dir)
                    .redirectErrorStream(false)
                builder.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                val started = builder.start()
                process = started
                val stdoutCollector = DebianBoundedCollector()
                val stderrCollector = DebianBoundedCollector()
                val stdoutDeferred = async(Dispatchers.IO) { readStream(started.inputStream, stdoutCollector) }
                val stderrDeferred = async(Dispatchers.IO) { readStream(started.errorStream, stderrCollector) }
                runCatching { started.outputStream.close() }
                val finished = started.waitFor(timeout.toLong(), TimeUnit.SECONDS)
                val timedOut = !finished
                if (timedOut) {
                    runCatching { started.destroyForcibly() }
                    runCatching { started.waitFor(2, TimeUnit.SECONDS) }
                }
                val collected = withTimeoutOrNull(DEBIAN_READER_GRACE_MS) { awaitAll(stdoutDeferred, stderrDeferred) }
                if (collected == null) {
                    stdoutDeferred.cancel()
                    stderrDeferred.cancel()
                }
                val (stdout, stderr) = capCombined(stdoutCollector.snapshot().text, stderrCollector.snapshot().text)
                val text = buildString {
                    append("$ ").append(command).append('\n')
                    if (timedOut) {
                        append("[timed out after ").append(timeout).append("s]")
                    } else {
                        append("[exit ").append(started.exitValue()).append(']')
                    }
                    val stdoutTrimmed = stdout.trimEnd('\r', '\n')
                    if (stdoutTrimmed.isNotEmpty()) {
                        append('\n').append(stdoutTrimmed)
                    }
                    val stderrTrimmed = stderr.trimEnd('\r', '\n')
                    if (stderrTrimmed.isNotEmpty()) {
                        append("\n[stderr]\n").append(stderrTrimmed)
                    }
                }
                ToolOutcome.Ok(text)
            } catch (e: InterruptedException) {
                process?.let { runCatching { it.destroyForcibly() } }
                Thread.currentThread().interrupt()
                throw CancellationException("debian_exec interrupted").apply { initCause(e) }
            } catch (e: CancellationException) {
                process?.let { runCatching { it.destroyForcibly() } }
                throw e
            } catch (e: Exception) {
                ToolOutcome.Err("debian_exec: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun JsonObject.stringValue(key: String): String? {
        val element = this[key] as? JsonPrimitive ?: return null
        return if (element.isString) element.content else null
    }

    private fun capCombined(stdout: String, stderr: String): Pair<String, String> {
        if (stdout.length + stderr.length <= DEBIAN_MAX_COMBINED_BYTES) {
            return stdout to stderr
        }
        return if (stdout.length >= stderr.length) {
            shrinkMiddle(stdout, DEBIAN_MAX_COMBINED_BYTES - stderr.length) to stderr
        } else {
            stdout to shrinkMiddle(stderr, DEBIAN_MAX_COMBINED_BYTES - stdout.length)
        }
    }

    private fun shrinkMiddle(text: String, budget: Int): String {
        if (text.length <= budget) {
            return text
        }
        if (budget <= DEBIAN_TRUNCATION_MARKER.length) {
            return text.take(budget.coerceAtLeast(0))
        }
        val keep = budget - DEBIAN_TRUNCATION_MARKER.length
        val headLength = (keep + 1) / 2
        val tailLength = keep / 2
        val markerIndex = text.indexOf(DEBIAN_TRUNCATION_MARKER)
        return if (markerIndex >= 0) {
            val headPart = text.substring(0, markerIndex)
            val tailPart = text.substring(markerIndex + DEBIAN_TRUNCATION_MARKER.length)
            headPart.take(headLength) + DEBIAN_TRUNCATION_MARKER + tailPart.takeLast(tailLength)
        } else {
            text.take(headLength) + DEBIAN_TRUNCATION_MARKER + text.takeLast(tailLength)
        }
    }

    private fun readStream(input: InputStream, collector: DebianBoundedCollector) {
        val buffer = ByteArray(DEBIAN_READ_BUFFER_BYTES)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }
                if (read > 0) {
                    collector.add(buffer, read)
                }
            }
        } catch (_: Exception) {
        }
    }

    private data class DebianSnapshot(val text: String, val totalBytes: Long, val truncated: Boolean)

    private class DebianBoundedCollector {
        private val lock = Any()
        private val head = ByteArrayOutputStream(DEBIAN_HEAD_BYTES)
        private val tailBuffer = ByteArray(DEBIAN_TAIL_BYTES)
        private var tailSize = 0
        private var totalBytes = 0L

        fun add(chunk: ByteArray, length: Int) {
            synchronized(lock) {
                totalBytes += length
                val headRemaining = DEBIAN_HEAD_BYTES - head.size()
                if (headRemaining > 0) {
                    head.write(chunk, 0, minOf(length, headRemaining))
                }
                appendTail(chunk, length)
            }
        }

        fun snapshot(): DebianSnapshot = synchronized(lock) {
            val total = totalBytes
            val headBytes = head.toByteArray()
            when {
                total <= 0L -> DebianSnapshot("", 0L, false)
                total <= DEBIAN_HEAD_BYTES.toLong() -> DebianSnapshot(String(headBytes, Charsets.UTF_8), total, false)
                total <= (DEBIAN_HEAD_BYTES + DEBIAN_TAIL_BYTES).toLong() -> {
                    val overlap = (DEBIAN_HEAD_BYTES + DEBIAN_TAIL_BYTES - total).toInt()
                    val full = ByteArray(total.toInt())
                    System.arraycopy(headBytes, 0, full, 0, headBytes.size)
                    System.arraycopy(tailBuffer, overlap, full, headBytes.size, tailSize - overlap)
                    DebianSnapshot(String(full, Charsets.UTF_8), total, false)
                }
                else -> {
                    val headText = String(headBytes, Charsets.UTF_8)
                    val tailText = String(tailBuffer, 0, tailSize, Charsets.UTF_8)
                    DebianSnapshot(headText + DEBIAN_TRUNCATION_MARKER + tailText, total, true)
                }
            }
        }

        private fun appendTail(chunk: ByteArray, length: Int) {
            if (length >= DEBIAN_TAIL_BYTES) {
                System.arraycopy(chunk, length - DEBIAN_TAIL_BYTES, tailBuffer, 0, DEBIAN_TAIL_BYTES)
                tailSize = DEBIAN_TAIL_BYTES
                return
            }
            if (tailSize + length > DEBIAN_TAIL_BYTES) {
                val drop = tailSize + length - DEBIAN_TAIL_BYTES
                System.arraycopy(tailBuffer, drop, tailBuffer, 0, tailSize - drop)
                tailSize -= drop
            }
            System.arraycopy(chunk, 0, tailBuffer, tailSize, length)
            tailSize += length
        }
    }

    companion object {
        const val TOOL_DEBIAN_STATUS = "debian_status"
        const val TOOL_DEBIAN_INSTALL = "debian_install"
        const val TOOL_DEBIAN_EXEC = "debian_exec"
        const val TOOL_DEBIAN_REMOVE = "debian_remove"
        const val DEFAULT_TIMEOUT_SECONDS = 120
        const val MIN_TIMEOUT_SECONDS = 1
        const val MAX_TIMEOUT_SECONDS = 600
    }
}
