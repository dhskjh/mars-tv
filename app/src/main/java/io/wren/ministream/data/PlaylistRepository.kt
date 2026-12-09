package io.wren.ministream.data

import io.wren.ministream.model.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 播放列表仓库：下载 + 解析。
 *
 * 很多 IPTV 源会校验 User-Agent，裸 openStream 常见 403 / 空响应，
 * 所以这里用 HttpURLConnection 并带上可配置的 UA 与 Referer。
 */
class PlaylistRepository(
    private val parser: M3uParser = M3uParser,
) {

    suspend fun load(
        source: String,
        userAgent: String = DEFAULT_UA,
        referer: String? = null,
    ): Result<M3uResult> = withContext(Dispatchers.IO) {
        runCatching {
            val text = when {
                source.startsWith("http://", true) || source.startsWith("https://", true) ->
                    fetch(source, userAgent, referer)
                // 本地文件：机顶盒上把 m3u 放到 /sdcard/Android/data/<包名>/files/ 即可离线加载
                source.startsWith("file://", true) ->
                    java.io.File(java.net.URI(source)).readText(Charsets.UTF_8)
                source.startsWith("/") ->
                    java.io.File(source).readText(Charsets.UTF_8)
                else -> source   // 支持直接粘贴 M3U 文本
            }
            if (!text.contains("#EXTM3U", ignoreCase = true)) {
                error("不是有效的 M3U 播放列表")
            }
            parser.parseFull(text, source).also {
                if (it.channels.isEmpty()) error("播放列表里没有频道")
            }
        }
    }

    /** 只要频道列表的便捷入口。 */
    suspend fun loadChannels(source: String): Result<List<Channel>> =
        load(source).map { it.channels }

    private fun fetch(url: String, userAgent: String, referer: String?): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "*/*")
            referer?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Referer", it) }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> "（源要求鉴权，试试换 UA 或带上 token）"
                    else -> ""
                }
                error("HTTP $code $hint")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** 常见 IPTV 客户端 UA，兼容性最好。 */
        const val DEFAULT_UA = "okhttp/4.12.0"

        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
    }
}
