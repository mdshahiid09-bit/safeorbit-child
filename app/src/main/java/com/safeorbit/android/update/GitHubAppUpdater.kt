package com.safeorbit.android.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

data class DownloadProgress(
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val percent: Int = 0
)

object GitHubAppUpdater {
    private const val REPO_LATEST_URL =
        "https://api.github.com/repos/mdshahiid09-bit/safeorbit-child/releases/latest"

    fun getCurrentVersionName(context: Context): String {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = remoteTag.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val localParts = currentVersion.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    suspend fun checkForUpdate(context: Context): ReleaseUpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val current = getCurrentVersionName(context)
            val conn = (URL(REPO_LATEST_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "SafeOrbit-Android")
            }
            if (conn.responseCode != 200) return@runCatching null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            if (json.optBoolean("draft", false)) return@runCatching null
            val tag = json.optString("tag_name", "").trim()
            if (tag.isBlank() || !isNewerVersion(tag, current)) return@runCatching null

            val assets = json.optJSONArray("assets") ?: return@runCatching null
            var apkUrl: String? = null
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    apkSize = asset.optLong("size", 0L)
                    break
                }
            }
            if (apkUrl.isNullOrBlank()) return@runCatching null

            ReleaseUpdateInfo(
                currentVersion = current,
                latestVersion = tag.removePrefix("v").removePrefix("V"),
                releaseTitle = json.optString("name", "SafeOrbit $tag").ifBlank { "SafeOrbit $tag" },
                releaseNotes = json.optString("body", "Security, stability, and background reliability improvements.")
                    .ifBlank { "Security, stability, and background reliability improvements." },
                apkDownloadUrl = apkUrl,
                apkSizeBytes = apkSize
            )
        }.getOrNull()
    }

    suspend fun downloadApk(
        context: Context,
        urlString: String,
        expectedSize: Long,
        onProgress: (DownloadProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, "SafeOrbit-update.apk")
            if (outFile.exists()) outFile.delete()

            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty("User-Agent", "SafeOrbit-Android")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("Download failed (HTTP $code)")
            }

            val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
            val buffer = ByteArray(16 * 1024)
            var downloaded = 0L
            var lastTickTime = System.currentTimeMillis()
            var bytesSinceTick = 0L
            var currentSpeed = 0L

            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        bytesSinceTick += read

                        val now = System.currentTimeMillis()
                        val dt = now - lastTickTime
                        if (dt >= 250L) {
                            currentSpeed = (bytesSinceTick * 1000L) / dt.coerceAtLeast(1L)
                            lastTickTime = now
                            bytesSinceTick = 0L
                            val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                            withContext(Dispatchers.Main) {
                                onProgress(DownloadProgress(downloaded, total, currentSpeed, pct))
                            }
                        }
                    }
                    output.flush()
                }
            }
            conn.disconnect()
            withContext(Dispatchers.Main) {
                onProgress(DownloadProgress(downloaded, total.coerceAtLeast(downloaded), currentSpeed, 100))
            }
            outFile
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
