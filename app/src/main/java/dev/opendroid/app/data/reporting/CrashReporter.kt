package dev.opendroid.app.data.reporting

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URLEncoder
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val sdkInt: Int,
    val abi: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val locale: String,
)

/**
 * In-memory ring buffer plus append-only file tail (`filesDir/diag.log`)
 * of short, single-line diagnostic entries.
 *
 * Entries recorded here are embedded in crash reports that the user may
 * submit as pre-filled GitHub issues, so callers must never log API keys,
 * request/response bodies, or Authorization headers. Only record
 * non-sensitive information such as feature names, states, counts and
 * timings.
 */
object DiagLog {

    private const val MAX_MEMORY_LINES = 100
    private const val INIT_LINES = 30
    private const val MAX_MESSAGE_CHARS = 300
    private const val ROTATE_THRESHOLD_BYTES = 64L * 1024L
    private const val ROTATE_KEEP_BYTES = 32 * 1024

    private val lock = Any()
    private val memory = mutableListOf<String>()

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        synchronized(lock) {
            runCatching {
                val ctx = context.applicationContext ?: context
                val file = File(ctx.filesDir, "diag.log")
                logFile = file
                memory.clear()
                if (file.isFile) {
                    memory.addAll(file.readLines().takeLast(INIT_LINES))
                }
            }
        }
    }

    /**
     * Records a single-line entry of the form `<ISO time> [category] message`.
     * Newlines in [message] are replaced with spaces and the message is
     * truncated to 300 chars. Callers must never log API keys,
     * request/response bodies, or Authorization headers.
     */
    fun record(category: String, message: String) {
        val cleanCategory = category.replace('\r', ' ').replace('\n', ' ')
        val cleanMessage = message
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(MAX_MESSAGE_CHARS)
        val line = "${Instant.now()} [$cleanCategory] $cleanMessage"
        synchronized(lock) {
            memory.add(line)
            while (memory.size > MAX_MEMORY_LINES) {
                memory.removeAt(0)
            }
            val file = logFile
            if (file != null) {
                runCatching {
                    file.parentFile?.mkdirs()
                    file.appendText(line + "\n")
                    rotateIfNeededLocked(file)
                }
            }
        }
    }

    fun recent(maxLines: Int = 30): String {
        if (maxLines <= 0) return ""
        return synchronized(lock) {
            memory.takeLast(maxLines).joinToString("\n")
        }
    }

    private fun rotateIfNeededLocked(file: File) {
        if (!file.isFile || file.length() <= ROTATE_THRESHOLD_BYTES) return
        val bytes = file.readBytes()
        if (bytes.size <= ROTATE_KEEP_BYTES) return
        var start = bytes.size - ROTATE_KEEP_BYTES
        while (start < bytes.size && bytes[start] != '\n'.code.toByte()) {
            start++
        }
        if (start < bytes.size) start++
        file.writeBytes(bytes.copyOfRange(start, bytes.size))
    }
}

/**
 * Automatic crash capture and one-tap GitHub Issue reporting.
 *
 * No GitHub token is involved anywhere: reports are saved to
 * `filesDir/crash_reports/` and [buildGitHubIssueUrl] only produces a
 * pre-filled `issues/new` URL that the user opens and submits themselves.
 */
object CrashReporter {

    const val REPO = "BorgorNinja/OpenDroid"

    private const val CRASH_DIR_NAME = "crash_reports"
    private const val MAX_TITLE_MESSAGE_CHARS = 80
    private const val MAX_BODY_CHARS = 7000

    @Suppress("DEPRECATION")
    fun deviceInfo(context: Context): DeviceInfo {
        val packageInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val appVersionCode = when {
            packageInfo == null -> 0
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                packageInfo.longVersionCode
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            else -> packageInfo.versionCode
        }
        return DeviceInfo(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: Build.CPU_ABI.orEmpty(),
            appVersionName = packageInfo?.versionName.orEmpty(),
            appVersionCode = appVersionCode,
            locale = Locale.getDefault().toString(),
        )
    }

    fun formatReport(
        device: DeviceInfo,
        title: String,
        detail: String,
        diagLog: String,
    ): String {
        val diag = diagLog.ifBlank { "(no diagnostics recorded)" }
        return buildString {
            append("## Summary\n")
            append(title).append("\n\n")
            append("## Device\n")
            append("- Manufacturer: ${device.manufacturer}\n")
            append("- Model: ${device.model}\n")
            append("- Android: ${device.androidVersion} (SDK ${device.sdkInt})\n")
            append("- ABI: ${device.abi}\n")
            append("- Locale: ${device.locale}\n\n")
            append("## App\n")
            append("- OpenDroid ${device.appVersionName} (versionCode ${device.appVersionCode})\n\n")
            append("## Recent diagnostics\n")
            append(diag).append("\n\n")
            append("## Details\n")
            append("```\n")
            append(detail)
            if (!detail.endsWith("\n")) append("\n")
            append("```")
        }
    }

    fun buildGitHubIssueUrl(title: String, body: String): String {
        val encTitle = URLEncoder.encode(title, "UTF-8")
        val encBody = URLEncoder.encode(body.take(MAX_BODY_CHARS), "UTF-8")
        return "https://github.com/$REPO/issues/new?title=$encTitle&body=$encBody"
    }

    private val installed = AtomicBoolean(false)

    fun install(context: Context) {
        // Idempotent and fully guarded: reporting must never be able to
        // crash the app at startup, and re-installing must not chain our
        // own handler to itself.
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val ctx = runCatching { context.applicationContext ?: context }.getOrDefault(context)
            runCatching { DiagLog.init(ctx) }
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching { writeCrashReport(ctx, thread, error) }
                if (previous != null) {
                    runCatching { previous.uncaughtException(thread, error) }
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(1)
                }
            }
        }
    }

    fun pendingReports(context: Context): List<File> = runCatching {
        val dir = File(context.filesDir, CRASH_DIR_NAME)
        dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?: emptyList()
    }.getOrDefault(emptyList())

    fun clearReport(file: File) {
        try {
            file.delete()
        } catch (_: Exception) {
        }
    }

    fun titleForReportFile(file: File): String {
        val title = runCatching {
            val lines = file.readLines()
            val index = lines.indexOfFirst { it.trim() == "## Summary" }
            if (index < 0) {
                null
            } else {
                lines.drop(index + 1)
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
        return title ?: file.name
    }

    private fun writeCrashReport(context: Context, thread: Thread, error: Throwable) {
        val stackTrace = StringWriter().also { writer ->
            error.printStackTrace(PrintWriter(writer))
        }.toString()
        val simpleName = error.javaClass.simpleName.takeIf { it.isNotBlank() }
            ?: error.javaClass.name.substringAfterLast('.')
        val message = error.message.orEmpty()
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(MAX_TITLE_MESSAGE_CHARS)
        val title = if (message.isEmpty()) {
            "Crash: $simpleName"
        } else {
            "Crash: $simpleName: $message"
        }
        val content = formatReport(
            device = deviceInfo(context),
            title = title,
            detail = stackTrace,
            diagLog = DiagLog.recent(),
        )
        val dir = File(context.filesDir, CRASH_DIR_NAME).apply { mkdirs() }
        File(dir, "crash-${System.currentTimeMillis()}.txt").writeText(content)
    }
}
