package dev.opendroid.app.data.tools

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit

object DebianEnv {

    const val ROOTFS_URL =
        "https://github.com/BorgorNinja/OpenDroid/releases/download/rootfs-debian/debian-aarch64.tar.xz"

    private const val MARKER_FILE = ".installed"
    private const val TARBALL_FILE = "rootfs.tar.xz"
    private const val PART_FILE = "rootfs.tar.xz.part"
    private const val MIN_TARBALL_BYTES = 1_000_000L
    private const val PROGRESS_STEP_BYTES = 1_000_000L
    private const val EXEC_BITS = 0x49
    private val SKIPPED_TOP_LEVEL = setOf("proc", "sys", "dev", "run")

    fun baseDir(context: Context): File = File(context.filesDir, "debian")

    fun rootfsDir(context: Context): File = File(baseDir(context), "rootfs")

    fun prootPath(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, "libproot.so")

    fun isInstalled(context: Context): Boolean =
        File(baseDir(context), MARKER_FILE).exists() &&
            File(rootfsDir(context), "etc/os-release").exists()

    fun statusText(context: Context): String {
        if (!isInstalled(context)) {
            return "not installed (agent can run debian_install; 16MB download)"
        }
        val size = dirSize(baseDir(context))
        return "Debian 12 (proot): installed, ${formatSize(size)} on disk at ${rootfsDir(context).absolutePath}"
    }

    suspend fun install(
        context: Context,
        onProgress: (phase: String, downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
    ): String = withContext(Dispatchers.IO) {
        try {
            if (isInstalled(context)) {
                return@withContext statusText(context)
            }
            val base = baseDir(context).apply { mkdirs() }
            val rootfs = rootfsDir(context).apply { mkdirs() }
            val tarball = File(base, TARBALL_FILE)
            val part = File(base, PART_FILE)

            downloadRootfs(part, tarball, onProgress)

            if (tarball.length() <= MIN_TARBALL_BYTES) {
                throw IOException(
                    "Downloaded rootfs tarball too small (${tarball.length()} bytes, expected > $MIN_TARBALL_BYTES) from $ROOTFS_URL"
                )
            }

            extractTarXz(tarball, rootfs, onProgress)

            if (!File(rootfs, "etc/os-release").exists()) {
                throw IOException(
                    "Extraction of $ROOTFS_URL did not produce etc/os-release under ${rootfs.absolutePath}"
                )
            }

            ensureResolvConf(rootfs)
            File(base, MARKER_FILE).writeText("${System.currentTimeMillis()}\n$ROOTFS_URL\n")
            tarball.delete()

            "${statusText(context)} apt is available via debian_exec"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw Exception("Debian install failed: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    suspend fun remove(context: Context) {
        withContext(Dispatchers.IO) {
            try {
                deleteRecursivelySafe(baseDir(context))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw Exception(
                    "Failed to remove Debian environment at ${baseDir(context).absolutePath}: ${e.message ?: e.javaClass.simpleName}",
                    e,
                )
            }
        }
    }

    fun prootArgv(
        prootPath: String,
        rootfs: File,
        workspace: File,
        command: String,
    ): List<String> = listOf(
        prootPath,
        "-R", rootfs.absolutePath,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", "${workspace.absolutePath}:/workspace",
        "-w", "/workspace",
        "/usr/bin/env",
        "-i",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HOME=/root",
        "TERM=xterm",
        "/bin/bash",
        "-lc",
        command,
    )

    private suspend fun downloadRootfs(
        part: File,
        tarball: File,
        onProgress: (phase: String, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        part.parentFile?.mkdirs()
        val client = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.MINUTES)
            .build()
        val request = Request.Builder()
            .url(ROOTFS_URL)
            .header("User-Agent", "okhttp")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Download failed (HTTP ${response.code}) from $ROOTFS_URL")
            }
            val body = response.body
                ?: throw IOException("Download failed: empty response body from $ROOTFS_URL")
            val total = body.contentLength()
            onProgress("download", 0L, total)
            var downloaded = 0L
            var lastReported = 0L
            part.outputStream().buffered().use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= PROGRESS_STEP_BYTES) {
                            onProgress("download", downloaded, total)
                            lastReported = downloaded
                        }
                    }
                }
            }
            onProgress("download", downloaded, total)
        }
        if (!part.renameTo(tarball)) {
            Files.move(part.toPath(), tarball.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        if (tarball.length() <= MIN_TARBALL_BYTES) {
            throw IOException(
                "Downloaded rootfs tarball too small (${tarball.length()} bytes, expected > $MIN_TARBALL_BYTES) from $ROOTFS_URL"
            )
        }
    }

    private suspend fun extractTarXz(
        tarball: File,
        rootfs: File,
        onProgress: (phase: String, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val canonicalRoot = rootfs.canonicalFile
        canonicalRoot.mkdirs()
        var extractedBytes = 0L
        var lastReported = 0L
        tarball.inputStream().buffered().use { raw ->
            XZInputStream(raw).use { xz ->
                TarArchiveInputStream(xz, "UTF-8").use { tar ->
                    var entry = tar.nextEntry
                    while (entry != null) {
                        currentCoroutineContext().ensureActive()
                        val normalized = normalizeTarPath(entry.name.orEmpty())
                        if (normalized.isEmpty() || normalized == ".") {
                            entry = tar.nextEntry
                            continue
                        }
                        if (normalized.substringBefore('/') in SKIPPED_TOP_LEVEL) {
                            entry = tar.nextEntry
                            continue
                        }
                        if (normalized.split('/').any { it == ".." }) {
                            entry = tar.nextEntry
                            continue
                        }
                        val dest = File(canonicalRoot, normalized)
                        if (!isUnderRoot(canonicalRoot, dest)) {
                            entry = tar.nextEntry
                            continue
                        }
                        when {
                            entry.isDirectory -> {
                                if (Files.isSymbolicLink(dest.toPath()) ||
                                    (dest.exists() && !dest.isDirectory)
                                ) {
                                    deleteRecursivelySafe(dest)
                                }
                                dest.mkdirs()
                            }
                            entry.isSymbolicLink -> {
                                val linkTarget = entry.linkName.orEmpty()
                                if (linkTarget.isNotEmpty()) {
                                    dest.parentFile?.mkdirs()
                                    if (Files.isSymbolicLink(dest.toPath()) || dest.exists()) {
                                        deleteRecursivelySafe(dest)
                                    }
                                    Files.createSymbolicLink(dest.toPath(), Paths.get(linkTarget))
                                }
                            }
                            entry.linkFlag == TarConstants.LF_LINK -> {
                                val written = extractHardLink(entry.linkName.orEmpty(), dest, canonicalRoot, entry.mode)
                                extractedBytes += written
                            }
                            entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO -> {
                            }
                            else -> {
                                dest.parentFile?.mkdirs()
                                if (Files.isSymbolicLink(dest.toPath()) ||
                                    (dest.exists() && dest.isDirectory)
                                ) {
                                    deleteRecursivelySafe(dest)
                                }
                                dest.outputStream().buffered().use { out ->
                                    val buffer = ByteArray(8192)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val read = tar.read(buffer)
                                        if (read < 0) break
                                        out.write(buffer, 0, read)
                                        extractedBytes += read
                                        if (extractedBytes - lastReported >= PROGRESS_STEP_BYTES) {
                                            onProgress("extract", extractedBytes, -1L)
                                            lastReported = extractedBytes
                                        }
                                    }
                                }
                                if ((entry.mode and EXEC_BITS) != 0) {
                                    dest.setExecutable(true, true)
                                }
                            }
                        }
                        if (extractedBytes - lastReported >= PROGRESS_STEP_BYTES) {
                            onProgress("extract", extractedBytes, -1L)
                            lastReported = extractedBytes
                        }
                        entry = tar.nextEntry
                    }
                }
            }
        }
        onProgress("extract", extractedBytes, extractedBytes)
    }

    private fun extractHardLink(
        linkName: String,
        dest: File,
        canonicalRoot: File,
        mode: Int,
    ): Long {
        val targetNormalized = normalizeTarPath(linkName)
        if (targetNormalized.isEmpty() || targetNormalized.split('/').any { it == ".." }) {
            return 0L
        }
        if (targetNormalized.substringBefore('/') in SKIPPED_TOP_LEVEL) {
            return 0L
        }
        val target = File(canonicalRoot, targetNormalized)
        if (!isUnderRoot(canonicalRoot, target)) {
            return 0L
        }
        if (Files.isSymbolicLink(target.toPath()) || !target.isFile) {
            return 0L
        }
        dest.parentFile?.mkdirs()
        if (Files.isSymbolicLink(dest.toPath()) || dest.exists()) {
            deleteRecursivelySafe(dest)
        }
        var created = false
        try {
            Files.createLink(dest.toPath(), target.toPath())
            created = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            created = false
        }
        if (!created) {
            target.inputStream().buffered().use { input ->
                dest.outputStream().buffered().use { out ->
                    input.copyTo(out)
                }
            }
        }
        if ((mode and EXEC_BITS) != 0) {
            dest.setExecutable(true, true)
        }
        return dest.length()
    }

    private fun normalizeTarPath(raw: String): String {
        var path = raw.replace('\\', '/')
        while (path.startsWith("./")) {
            path = path.substring(2)
        }
        path = path.trimStart('/')
        while (path.startsWith("./")) {
            path = path.substring(2)
        }
        return path.trimEnd('/')
    }

    private fun isUnderRoot(canonicalRoot: File, lexicalDest: File): Boolean {
        val parent = lexicalDest.parentFile ?: canonicalRoot
        val canonicalParent = parent.canonicalFile
        val check = File(canonicalParent, lexicalDest.name)
        val rootPath = canonicalRoot.path
        return check.path == rootPath || check.path.startsWith(rootPath + File.separator)
    }

    private fun ensureResolvConf(rootfs: File) {
        val resolv = File(rootfs, "etc/resolv.conf")
        resolv.parentFile?.mkdirs()
        if (!Files.isSymbolicLink(resolv.toPath()) && resolv.isFile) {
            val text = try {
                resolv.readText(Charsets.UTF_8)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ""
            }
            if (text.contains("nameserver 1.1.1.1") && text.contains("nameserver 8.8.8.8")) {
                return
            }
        }
        if (Files.isSymbolicLink(resolv.toPath()) || resolv.exists()) {
            deleteRecursivelySafe(resolv)
        }
        resolv.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n", Charsets.UTF_8)
    }

    private fun deleteRecursivelySafe(target: File) {
        val path = target.toPath()
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach { deleteRecursivelySafe(it) }
        }
        Files.deleteIfExists(path)
    }

    private fun dirSize(dir: File): Long {
        var total = 0L
        fun walk(current: File) {
            if (Files.isSymbolicLink(current.toPath())) return
            if (current.isDirectory) {
                current.listFiles()?.forEach { walk(it) }
            } else if (current.isFile) {
                total += current.length()
            }
        }
        if (dir.exists()) {
            walk(dir)
        }
        return total
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000L ->
            String.format(Locale.US, "%.1f MB (%d bytes)", bytes / 1_000_000.0, bytes)
        bytes >= 1_000L ->
            String.format(Locale.US, "%.1f KB (%d bytes)", bytes / 1_000.0, bytes)
        else -> "$bytes bytes"
    }
}
