package dev.opendroid.app.data.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

private const val HEAD_BYTES = 14 * 1024
private const val TAIL_BYTES = 14 * 1024
private const val MAX_COMBINED_BYTES = 32 * 1024
private const val TRUNCATION_MARKER = "\n…[middle truncated]…\n"
private const val SHELL_PATH = "/system/bin/sh"
private const val SHELL_PATH_ENV = "/system/bin:/system/xbin:/usr/bin"

/**
 * Shell execution and device information for the on-device tools.
 *
 * `execute_command` runs in the app sandbox: it invokes only
 * `/system/bin/sh` (toybox applets / coreutils in `/system/bin`) as the
 * app's own UID, with no root, and with the workspace as its working
 * directory. Termux is not used: Android blocks one app from executing
 * another app's binaries (targetSdk 29+ W^X / exec-from-app-data rules),
 * so a cross-app shell would fail anyway. The sandbox still limits the
 * command to what the app UID may touch (its private/external-files
 * workspace and world-readable paths); `cd` is not policed. Stdin is
 * closed immediately, so commands must be non-interactive.
 *
 * stdout and stderr are drained concurrently into bounded buffers (see
 * [BoundedCollector]) so a chatty command cannot deadlock on a full pipe
 * or exhaust memory. Combined output is capped at 32 KB: when exceeded,
 * the middle is replaced by
 * [TRUNCATION_MARKER] between a 14 KB head and 14 KB tail.
 * A timed-out command is force-destroyed and reported as an `Ok` outcome
 * containing `[timed out after Xs]` plus whatever partial output was
 * collected, so the model can react instead of the tool call failing.
 *
 * Never throws for tool-level failures: blank/missing arguments, spawn
 * failures and timeouts are all returned as [ToolOutcome.Err] or, for
 * timeouts, as a partial-output [ToolOutcome.Ok]. Coroutine cancellation
 * is the only exception deliberately rethrown.
 */
class SystemTools(private val context: Context) : ToolExecutor {

    override suspend fun execute(invocation: ToolInvocation): ToolOutcome = try {
        when (invocation.name) {
            TOOL_EXECUTE_COMMAND -> executeFromArguments(invocation.arguments)
            TOOL_DEVICE_INFO -> deviceInfo()
            else -> ToolOutcome.Err("unknown tool: ${invocation.name}")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ToolOutcome.Err("${invocation.name}: ${e.message ?: e.javaClass.simpleName}")
    }

    private suspend fun executeFromArguments(arguments: JsonObject): ToolOutcome {
        val command = arguments.stringValue("command") ?: arguments.stringValue("cmd")
            ?: return ToolOutcome.Err("execute_command: missing or non-string 'command' argument")
        val timeoutKey = listOf("timeoutSeconds", "timeout_seconds", "timeout")
            .firstOrNull { arguments.containsKey(it) }
        val timeoutSeconds = if (timeoutKey == null) {
            DEFAULT_TIMEOUT_SECONDS
        } else {
            (arguments[timeoutKey] as? JsonPrimitive)?.content?.toIntOrNull()
                ?: return ToolOutcome.Err("execute_command: 'timeoutSeconds' must be an integer")
        }
        return executeCommand(command, timeoutSeconds)
    }

    suspend fun executeCommand(command: String, timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS): ToolOutcome {
        if (command.isBlank()) {
            return ToolOutcome.Err("execute_command: command must not be blank")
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
                        "execute_command: workspace directory unavailable: ${dir.absolutePath}",
                    )
                }
                val builder = ProcessBuilder(SHELL_PATH, "-c", command)
                    .directory(dir)
                    .redirectErrorStream(false)
                builder.environment()["PATH"] = SHELL_PATH_ENV
                val started = builder.start()
                process = started
                val stdoutCollector = BoundedCollector()
                val stderrCollector = BoundedCollector()
                val stdoutDeferred = async(Dispatchers.IO) { readStream(started.inputStream, stdoutCollector) }
                val stderrDeferred = async(Dispatchers.IO) { readStream(started.errorStream, stderrCollector) }
                runCatching { started.outputStream.close() }
                val finished = started.waitFor(timeout.toLong(), TimeUnit.SECONDS)
                val timedOut = !finished
                if (timedOut) {
                    runCatching { started.destroyForcibly() }
                    runCatching { started.waitFor(2, TimeUnit.SECONDS) }
                }
                val collected = withTimeoutOrNull(READER_GRACE_MS) { awaitAll(stdoutDeferred, stderrDeferred) }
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
                throw CancellationException("execute_command interrupted").apply { initCause(e) }
            } catch (e: CancellationException) {
                process?.let { runCatching { it.destroyForcibly() } }
                throw e
            } catch (e: Exception) {
                ToolOutcome.Err("execute_command: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun deviceInfo(): ToolOutcome = withContext(Dispatchers.IO) {
        try {
            val dir = Workspace.dir(context)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val versionName = packageInfo.versionName ?: "unknown"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode.toLong()
            }
            val timeZone = TimeZone.getDefault()
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss XXX", Locale.US).format(Date())
            val lines = listOf(
                "Manufacturer: ${Build.MANUFACTURER}",
                "Model: ${Build.MODEL}",
                "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "App: $versionName (versionCode $versionCode)",
                "Workspace: ${dir.absolutePath}",
                "Workspace space: ${formatBytes(dir.usableSpace)} usable free (${formatBytes(dir.totalSpace)} total)",
                "Time: $timestamp",
                "Timezone: ${timeZone.id}",
                "Battery: ${batteryText()}",
                "Locale: ${Locale.getDefault().toLanguageTag()}",
            )
            ToolOutcome.Ok(lines.joinToString("\n"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolOutcome.Err("device_info: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun batteryText(): String {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return "unknown"
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) {
            return "unknown"
        }
        val percent = level * 100 / scale
        return when (sticky.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "$percent% (charging)"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "$percent% (discharging)"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "$percent% (not charging)"
            BatteryManager.BATTERY_STATUS_FULL -> "$percent% (full)"
            else -> "$percent%"
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) {
            return "$bytes B"
        }
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return String.format(Locale.US, "%.1f %s", value, units[unitIndex])
    }

    private fun JsonObject.stringValue(key: String): String? {
        val element = this[key] as? JsonPrimitive ?: return null
        return if (element.isString) element.content else null
    }

    private fun capCombined(stdout: String, stderr: String): Pair<String, String> {
        if (stdout.length + stderr.length <= MAX_COMBINED_BYTES) {
            return stdout to stderr
        }
        return if (stdout.length >= stderr.length) {
            shrinkMiddle(stdout, MAX_COMBINED_BYTES - stderr.length) to stderr
        } else {
            stdout to shrinkMiddle(stderr, MAX_COMBINED_BYTES - stdout.length)
        }
    }

    private fun shrinkMiddle(text: String, budget: Int): String {
        if (text.length <= budget) {
            return text
        }
        if (budget <= TRUNCATION_MARKER.length) {
            return text.take(budget.coerceAtLeast(0))
        }
        val keep = budget - TRUNCATION_MARKER.length
        val headLength = (keep + 1) / 2
        val tailLength = keep / 2
        val markerIndex = text.indexOf(TRUNCATION_MARKER)
        return if (markerIndex >= 0) {
            val headPart = text.substring(0, markerIndex)
            val tailPart = text.substring(markerIndex + TRUNCATION_MARKER.length)
            headPart.take(headLength) + TRUNCATION_MARKER + tailPart.takeLast(tailLength)
        } else {
            text.take(headLength) + TRUNCATION_MARKER + text.takeLast(tailLength)
        }
    }

    private fun readStream(input: InputStream, collector: BoundedCollector) {
        val buffer = ByteArray(READ_BUFFER_BYTES)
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

    private data class Snapshot(val text: String, val totalBytes: Long, val truncated: Boolean)

    private class BoundedCollector {
        private val lock = Any()
        private val head = ByteArrayOutputStream(HEAD_BYTES)
        private val tailBuffer = ByteArray(TAIL_BYTES)
        private var tailSize = 0
        private var totalBytes = 0L

        fun add(chunk: ByteArray, length: Int) {
            synchronized(lock) {
                totalBytes += length
                val headRemaining = HEAD_BYTES - head.size()
                if (headRemaining > 0) {
                    head.write(chunk, 0, minOf(length, headRemaining))
                }
                appendTail(chunk, length)
            }
        }

        fun snapshot(): Snapshot = synchronized(lock) {
            val total = totalBytes
            val headBytes = head.toByteArray()
            when {
                total <= 0L -> Snapshot("", 0L, false)
                total <= HEAD_BYTES.toLong() -> Snapshot(String(headBytes, Charsets.UTF_8), total, false)
                total <= (HEAD_BYTES + TAIL_BYTES).toLong() -> {
                    val overlap = (HEAD_BYTES + TAIL_BYTES - total).toInt()
                    val full = ByteArray(total.toInt())
                    System.arraycopy(headBytes, 0, full, 0, headBytes.size)
                    System.arraycopy(tailBuffer, overlap, full, headBytes.size, tailSize - overlap)
                    Snapshot(String(full, Charsets.UTF_8), total, false)
                }
                else -> {
                    val headText = String(headBytes, Charsets.UTF_8)
                    val tailText = String(tailBuffer, 0, tailSize, Charsets.UTF_8)
                    Snapshot(headText + TRUNCATION_MARKER + tailText, total, true)
                }
            }
        }

        private fun appendTail(chunk: ByteArray, length: Int) {
            if (length >= TAIL_BYTES) {
                System.arraycopy(chunk, length - TAIL_BYTES, tailBuffer, 0, TAIL_BYTES)
                tailSize = TAIL_BYTES
                return
            }
            if (tailSize + length > TAIL_BYTES) {
                val drop = tailSize + length - TAIL_BYTES
                System.arraycopy(tailBuffer, drop, tailBuffer, 0, tailSize - drop)
                tailSize -= drop
            }
            System.arraycopy(chunk, 0, tailBuffer, tailSize, length)
            tailSize += length
        }
    }

    companion object {
        const val TOOL_EXECUTE_COMMAND = "execute_command"
        const val TOOL_DEVICE_INFO = "device_info"
        const val DEFAULT_TIMEOUT_SECONDS = 30
        const val MIN_TIMEOUT_SECONDS = 1
        const val MAX_TIMEOUT_SECONDS = 120
        private const val READER_GRACE_MS = 2_000L
        private const val READ_BUFFER_BYTES = 8 * 1024
    }
}
