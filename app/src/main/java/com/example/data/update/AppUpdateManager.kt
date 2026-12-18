package com.example.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int,
    val releaseNotes: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val preferredDownloadUrl: String
)

class AppUpdateManager(private val context: Context) {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        const val DEFAULT_GITHUB_REPO = "xswlss/tts-"

        fun parseVersionCode(versionName: String, notes: String = ""): Int {
            val explicit = Regex("versionCode\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE)
                .find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (explicit != null && explicit > 0) return explicit

            val clean = versionName.trim().removePrefix("v").removePrefix("V")
            val parts = clean.split(".").map { part ->
                part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
            val major = parts.getOrElse(0) { 0 }
            val minor = parts.getOrElse(1) { 0 }
            val patch = parts.getOrElse(2) { 0 }
            return major * 10000 + minor * 100 + patch
        }
    }

    fun parseServerPushRelease(rawJson: String, serverBaseUrl: String): AppReleaseInfo? {
        return runCatching {
            val obj = gson.fromJson(rawJson, JsonObject::class.java) ?: return null
            parseReleaseObject(obj, serverBaseUrl)
        }.getOrNull()
    }

    suspend fun checkForUpdate(serverBaseUrl: String): Result<AppReleaseInfo?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanBase = serverBaseUrl.trim().trimEnd('/')
                // 1. Prefer server proxy /api/app/latest (fast & immune to GitHub blocks)
                if (cleanBase.isNotBlank()) {
                    val viaServer = runCatching { fetchFromServer(cleanBase) }.getOrNull()
                    if (viaServer != null) return@runCatching viaServer
                }
                // 2. Direct GitHub Releases API fallback (works even in pure local mode!)
                fetchFromGitHubDirect()
            }
        }

    private fun fetchFromServer(cleanBase: String): AppReleaseInfo? {
        val req = Request.Builder()
            .url("$cleanBase/api/app/latest?refresh=1")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Server update check HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val root = gson.fromJson(body, JsonObject::class.java) ?: return null
            if (root.get("hasRelease")?.asBoolean == false) return null
            val relObj = root.getAsJsonObject("release") ?: return null
            return parseReleaseObject(relObj, cleanBase)
        }
    }

    private fun fetchFromGitHubDirect(): AppReleaseInfo? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$DEFAULT_GITHUB_REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ai-free-audiobook-android")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) error("GitHub 检查更新失败 (HTTP ${resp.code})")
            val body = resp.body?.string().orEmpty()
            val json = gson.fromJson(body, JsonObject::class.java) ?: return null
            val tagName = json.str("tag_name")
            val versionName = tagName.removePrefix("v").removePrefix("V")
                .ifBlank { json.str("name").removePrefix("v").removePrefix("V") }
            val notes = json.str("body").ifBlank { "优化阅读体验并修复已知问题" }
            val versionCode = parseVersionCode(versionName, notes)

            var apkName = ""
            var apkUrl = ""
            var apkSize = 0L
            val assets = json.getAsJsonArray("assets")
            if (assets != null) {
                for (el in assets) {
                    if (!el.isJsonObject) continue
                    val a = el.asJsonObject
                    val name = a.str("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkName = name
                        apkUrl = a.str("browser_download_url")
                        apkSize = a.get("size")?.asLong ?: 0L
                        break
                    }
                }
            }

            return AppReleaseInfo(
                tagName = tagName.ifBlank { "v$versionName" },
                versionName = versionName,
                versionCode = versionCode,
                releaseNotes = notes,
                publishedAt = json.str("published_at"),
                htmlUrl = json.str("html_url").ifBlank { "https://github.com/$DEFAULT_GITHUB_REPO/releases" },
                apkName = apkName,
                apkUrl = apkUrl,
                apkSizeBytes = apkSize,
                preferredDownloadUrl = apkUrl
            )
        }
    }

    private fun parseReleaseObject(obj: JsonObject, serverBaseUrl: String): AppReleaseInfo {
        val tagName = obj.str("tagName")
        val versionName = obj.str("versionName").ifBlank { tagName.removePrefix("v").removePrefix("V") }
        val notes = obj.str("releaseNotes").ifBlank { "优化阅读体验并修复已知问题" }
        val versionCode = obj.get("versionCode")?.asInt?.takeIf { it > 0 }
            ?: parseVersionCode(versionName, notes)
        val apkName = obj.str("apkName")
        val apkUrl = obj.str("apkUrl")
        val apkSize = obj.get("apkSizeBytes")?.asLong ?: 0L
        val proxyPath = obj.str("proxyDownloadPath")
        val cleanBase = serverBaseUrl.trim().trimEnd('/')
        val preferredUrl = if (cleanBase.isNotBlank() && proxyPath.isNotBlank() && apkUrl.isNotBlank()) {
            "$cleanBase$proxyPath"
        } else {
            apkUrl
        }
        return AppReleaseInfo(
            tagName = tagName.ifBlank { "v$versionName" },
            versionName = versionName,
            versionCode = versionCode,
            releaseNotes = notes,
            publishedAt = obj.str("publishedAt"),
            htmlUrl = obj.str("htmlUrl").ifBlank { "https://github.com/$DEFAULT_GITHUB_REPO/releases" },
            apkName = apkName,
            apkUrl = apkUrl,
            apkSizeBytes = apkSize,
            preferredDownloadUrl = preferredUrl
        )
    }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val urlsToTry = listOf(release.preferredDownloadUrl, release.apkUrl)
                .map { it.trim() }
                .filter { it.startsWith("http") }
                .distinct()
            require(urlsToTry.isNotEmpty()) { "该版本未附带可下载的 APK 安装包，请前往 GitHub Releases 查看" }

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean previous cached APKs to save phone storage
            updatesDir.listFiles()?.forEach { it.delete() }

            val safeName = release.apkName
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "ai-free-audiobook-${release.tagName}.apk" }
            val destFile = File(updatesDir, safeName)

            var lastError: Throwable? = null
            for (url in urlsToTry) {
                try {
                    downloadToFile(url, destFile, release.apkSizeBytes, onProgress)
                    // Verify valid APK (ZIP magic header PK\x03\x04 and > 100KB)
                    require(destFile.length() > 100 * 1024L) { "下载的安装包体积异常" }
                    val validZip = destFile.inputStream().use { ins ->
                        val sig = ByteArray(4)
                        ins.read(sig) >= 4 && sig[0] == 0x50.toByte() && sig[1] == 0x4B.toByte()
                    }
                    require(validZip) { "下载的文件不是有效的 APK 安装包" }
                    return@runCatching destFile
                } catch (err: Throwable) {
                    lastError = err
                    destFile.delete()
                }
            }
            throw (lastError ?: IllegalStateException("APK 下载失败"))
        }
    }

    private fun downloadToFile(
        url: String,
        destFile: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ai-free-audiobook-android")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("下载失败 (HTTP ${resp.code})")
            val total = resp.body?.contentLength()?.takeIf { it > 0L } ?: expectedSize
            val stream = resp.body?.byteStream() ?: error("下载响应体为空")
            var downloaded = 0L
            var lastEmit = 0L
            destFile.outputStream().use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    downloaded += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 120L || (total > 0 && downloaded >= total)) {
                        lastEmit = now
                        onProgress(downloaded, total)
                    }
                }
            }
        }
    }

    /**
     * Launches Android package installer for the downloaded APK.
     * Returns false if the user first needs to grant "Install unknown apps" permission.
     */
    fun installApk(apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(settingsIntent)
            return false
        }
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(installIntent)
        return true
    }

    private fun JsonObject.str(key: String): String {
        val v = get(key) ?: return ""
        if (v.isJsonNull) return ""
        return runCatching { v.asString }.getOrDefault("")
    }
}
