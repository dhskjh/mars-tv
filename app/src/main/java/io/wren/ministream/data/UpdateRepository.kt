package io.wren.ministream.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 应用内升级：直接读取 GitHub Releases 的最新版，下载签名 APK，调起系统安装器。
 *
 * 数据源固定为仓库 https://github.com/dhskjh/mars-tv 的 releases/latest 接口，
 * 返回 JSON 里取 tag_name（版本号）和 assets 里第一个 .apk 的 browser_download_url。
 * 用户无需配置服务器——打 tag 后 GitHub Actions 会自动构建、签名并发布。
 */
class UpdateRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    /** 读取 GitHub 最新 Release，返回升级信息。 */
    suspend fun check(): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val text = fetchText(RELEASES_URL)
            val release = json.decodeFromString<GitHubRelease>(text)
            require(!release.draft) { "最新 Release 是草稿" }
            require(release.tagName.isNotBlank()) { "版本号为空" }
            val apk = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                ?: throw IllegalStateException("最新 Release 里没有 APK 附件")
            UpdateInfo(
                versionName = release.tagName.removePrefix("v"),
                tagName = release.tagName,
                apkUrl = apk.browserDownloadUrl,
                notes = release.body,
                publishedAt = release.publishedAt,
            )
        }
    }

    /** 判断远端版本是否比当前版本新。按点分数字逐段比较，兼容 v0.9.10 > v0.9.5。 */
    fun isNewer(remote: String, current: String): Boolean {
        val a = parseVersion(remote)
        val b = parseVersion(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parseVersion(v: String): List<Int> =
        v.removePrefix("v").split('.').mapNotNull { it.filter(Char::isDigit).toIntOrNull() }

    /** 下载 APK 到应用私有 cache，返回可供 FileProvider 分享的 File。 */
    suspend fun download(apkUrl: String, onProgress: (Int) -> Unit): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "MARS-TV-Updater")
                }
                try {
                    val code = conn.responseCode
                    require(code in 200..299) { "下载失败 HTTP $code" }
                    val total = conn.contentLength
                    val out = File(context.cacheDir, "update.apk")
                    if (out.exists()) out.delete()
                    conn.inputStream.use { input ->
                        out.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read: Int
                            var done = 0L
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                done += read
                                if (total > 0) onProgress((done * 100 / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                    require(out.length() > 1024) { "升级包太小，可能不是有效 APK" }
                    out
                } finally {
                    conn.disconnect()
                }
            }
        }

    /** 调起系统安装器。Android 8+ 需要「安装未知应用」权限，由调用方先检查。 */
    fun install(file: File) {
        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } else {
            Uri.fromFile(file)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Log.w(TAG, "调起安装器失败：${it.message}") }
    }

    fun canInstallUnknownApps(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MARS-TV-Updater")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "检查失败 HTTP $code" }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "MARSUpdate"
        private const val RELEASES_URL = "https://api.github.com/repos/dhskjh/mars-tv/releases/latest"
    }
}

/** GitHub releases/latest 响应的最小子集。 */
@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0,
)

/** 给 UI 用的升级信息。 */
data class UpdateInfo(
    val versionName: String,
    val tagName: String,
    val apkUrl: String,
    val notes: String = "",
    val publishedAt: String = "",
)
