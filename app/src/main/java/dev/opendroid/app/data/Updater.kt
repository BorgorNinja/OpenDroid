package dev.opendroid.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.opendroid.app.BuildConfig
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * In-app updater backed by GitHub Releases.
 *
 * Flow: check `GET /api.github.com/repos/{owner}/{repo}/releases/latest`,
 * compare the tag (`vX.Y.Z`) against the running `versionName`, download the
 * release APK asset to the cache dir, then hand it to the package installer
 * via FileProvider. Requires the user to allow "install unknown apps" on
 * Android 8+ ([canInstall]); Settings surfaces a deep-link to that toggle.
 *
 * The repository is baked in at build time (`BuildConfig.UPDATE_REPOSITORY`,
 * set by CI from `github.repository`); empty disables updates gracefully.
 * Updates only install when the new APK is signed with the same key as the
 * installed app — CI signing secrets (see .github/workflows/release.yml)
 * keep that stable across releases.
 */
object Updater {

    data class ReleaseInfo(
        val tag: String,
        val versionName: String,
        val apkUrl: String?,
        val htmlUrl: String,
        val isNewer: Boolean,
    )

    fun isEnabled(): Boolean = BuildConfig.UPDATE_REPOSITORY.contains('/')

    suspend fun checkLatest(currentVersionName: String): ReleaseInfo = withContext(Dispatchers.IO) {
        require(isEnabled()) { "Updates are not configured for this build" }
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        val url = "https://api.github.com/repos/${BuildConfig.UPDATE_REPOSITORY}/releases/latest"
        val body = client.newCall(
            Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .build()
        ).execute().use { resp ->
            check(resp.isSuccessful) { "Update check failed (HTTP ${resp.code})" }
            resp.body?.string().orEmpty()
        }
        val root = Json.parseToJsonElement(body).jsonObject
        val tag = root["tag_name"]?.jsonPrimitive?.content.orEmpty()
        val version = tag.removePrefix("v")
        val apk = root["assets"]?.jsonArray?.mapNotNull { it.jsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.content?.endsWith(".apk") == true }
        ReleaseInfo(
            tag = tag,
            versionName = version,
            apkUrl = apk?.get("browser_download_url")?.jsonPrimitive?.content,
            htmlUrl = root["html_url"]?.jsonPrimitive?.content.orEmpty(),
            isNewer = compareVersions(version, currentVersionName) > 0,
        )
    }

    /** -1 / 0 / +1 comparing dotted numeric versions ("1.2.0" vs "1.10"). */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").split('-', '.')
            .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (d != 0) return d.sign
        }
        return 0
    }

    suspend fun downloadApk(context: Context, url: String): File = withContext(Dispatchers.IO) {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "opendroid-update.apk")
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            check(resp.isSuccessful) { "Download failed (HTTP ${resp.code})" }
            val bytes = resp.body?.bytes() ?: error("Empty download")
            target.writeBytes(bytes)
        }
        target
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Deep-link to the system "install unknown apps" toggle for this app. */
    fun installPermissionIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
