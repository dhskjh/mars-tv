package io.wren.ministream.data

import android.util.Log
import androidx.compose.runtime.Immutable
import io.wren.ministream.model.Channel
import io.wren.ministream.model.NowNext
import io.wren.ministream.model.Program
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/**
 * EPG（XMLTV）索引。
 *
 * 匹配是这里最容易出错的地方：运营商 EPG 用 tvg-id 数字编号（如 545932 = CCTV-1 综合），
 * 公开 EPG 用自己的编号（如 274 = 河南民生）且只能靠 display-name 匹配。
 * 所以按「id 精确 → 名称精确 → 归一化精确 → 双向包含（唯一命中才用）」四级降级。
 */
@Immutable
class EpgIndex(
    private val byId: Map<String, List<Program>>,
    private val idByName: Map<String, String>,
    /** 解析时看到的节目总条数（**未**做时间窗过滤），用来区分「源过期」和「真的没节目」。 */
    val totalProgrammes: Int = 0,
    /** 解析时看到的最早开始时间 / 最晚结束时间（未过滤），用于报告源的时间范围。 */
    val firstStartMs: Long = 0L,
    val lastStopMs: Long = 0L,
    /**
     * 原始 display-name（小写、不剥清晰度后缀）→ channel id 列表。
     *
     * 归一化会把「四川卫视高清」「四川卫视4K」都压成「四川卫视」，先命中谁全看源里谁写在前面，
     * 结果高清频道可能配到 4K 版的节目单。所以先用原始名精确配一次，配不上再走归一化。
     */
    private val idsByRawName: Map<String, List<String>> = emptyMap(),
) {
    val isEmpty: Boolean get() = byId.isEmpty()

    val channelCount: Int get() = byId.size

    /**
     * 源里明明有节目、但时间窗内一条都没有 → 典型的「EPG 过期」。
     * 例如运营商那个 x-tvg-url 快照只到 11-20，今天 12-08 就全被窗口过滤掉了。
     */
    val isStale: Boolean get() = isEmpty && totalProgrammes > 0

    /** 给人看的时间范围描述，例如「11-19 ~ 11-20」。 */
    fun rangeText(): String {
        if (firstStartMs <= 0L || lastStopMs <= 0L) return ""
        val fmt = SimpleDateFormat("MM-dd", Locale.getDefault())
        return "${fmt.format(Date(firstStartMs))} ~ ${fmt.format(Date(lastStopMs))}"
    }

    /** 找到频道对应的 EPG channel id，找不到返回 null。 */
    fun resolve(channel: Channel): String? {
        channel.tvgId.takeIf { it.isNotBlank() }?.let { id ->
            if (byId.containsKey(id)) return id
        }
        // 原始名精确匹配（不剥清晰度后缀），唯一命中才用
        listOf(channel.tvgName, channel.cleanName, channel.name)
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotBlank() }
            .forEach { key ->
                val ids = idsByRawName[key]
                if (ids != null && ids.size == 1) return ids.first()
            }
        val candidates = listOf(channel.tvgName, channel.cleanName, channel.name)
            .map { normalize(it) }
            .filter { it.isNotBlank() }

        candidates.forEach { key ->
            idByName[key]?.let { return it }
        }
        // 双向包含：频道名「经济与科技」↔ EPG 名「山西经济与科技」。
        // 必须在候选里唯一命中才用，否则「CCTV-1」会随机配到某个 CCTV-1x。
        for (key in candidates) {
            if (key.length < 3) continue
            val hits = idByName.filter { (epgName, _) ->
                epgName.contains(key) || key.contains(epgName)
            }
            if (hits.size == 1) return hits.values.first()
        }
        return null
    }

    fun programs(channel: Channel): List<Program> =
        resolve(channel)?.let { byId[it] }
            // 有些 EPG 是几个数据源拼起来的，同一条节目会出现两次；
            // 老缓存里也可能已经带着重复，这里统一兜底去一次重
            ?.distinctBy { "${it.startMs}|${it.endMs}|${it.title}" }
            .orEmpty()

    fun nowNext(channel: Channel, at: Long = System.currentTimeMillis()): NowNext {
        val list = programs(channel)
        if (list.isEmpty()) return NowNext(null, null)
        val now = list.firstOrNull { it.isLiveAt(at) }
        val next = list.firstOrNull { it.startMs > (now?.startMs ?: at) }
        return NowNext(now, next)
    }

    companion object {
        private val STRIP = Regex("""[\s\-_·・()（）\[\]【】]+""")
        private val QUALITY = Regex("""(超高清|高清|标清|hd|sd|4k|uhd|fhd)""", RegexOption.IGNORE_CASE)

        /** 归一化：去空白与分隔符、去掉清晰度后缀、统一大小写。 */
        fun normalize(s: String): String =
            s.lowercase(Locale.ROOT)
                .replace(QUALITY, "")
                .replace(STRIP, "")
                .trim()
    }
}

@Serializable
private data class EpgCacheData(
    val byId: Map<String, List<Program>>,
    val idByName: Map<String, String>,
    val totalProgrammes: Int = 0,
    val firstStartMs: Long = 0L,
    val lastStopMs: Long = 0L,
    /** 老缓存里没有这一项，默认空表即可（会回落到归一化匹配）。 */
    val idsByRawName: Map<String, List<String>> = emptyMap(),
)

/** EPG 加载与解析。 */
class EpgRepository {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * @param source http(s) 地址（可 .gz）、file:// 、绝对路径，或直接粘贴的 XML 文本
     */
    suspend fun load(
        source: String,
        userAgent: String = BROWSER_UA,
        cacheDir: File? = null,
        maxCacheAgeMs: Long = CACHE_MAX_AGE_MS,
    ): Result<EpgIndex> = withContext(Dispatchers.IO) {
        runCatching {
            if (source.isBlank()) return@runCatching EpgIndex(emptyMap(), emptyMap())

            // 公开 EPG 解压后 21MB，在这台机顶盒上解析要一分多钟。
            // 命中缓存时直接返回，第二次启动就是秒开。
            val cacheFile = cacheDir?.let { File(it, cacheName(source)) }
            if (cacheFile != null && cacheFile.isFile) {
                val age = System.currentTimeMillis() - cacheFile.lastModified()
                if (age in 0..maxCacheAgeMs) {
                    readCache(cacheFile)?.let { cached ->
                        Log.i(TAG, "EPG 命中缓存（${cached.channelCount} 个频道，${age / 1000} 秒前）")
                        return@runCatching cached
                    }
                }
            }

            val now = System.currentTimeMillis()
                val windowStart = now - WINDOW_BEFORE_MS
                val windowEnd = now + WINDOW_AFTER_MS

                val programs = LinkedHashMap<String, MutableList<Program>>()
                val idByName = HashMap<String, String>()
                val idsByRawName = HashMap<String, MutableList<String>>()
                val stats = ParseStats()
                // 拼盘 EPG 里同一条节目会重复出现，解析期就去重，免得写进缓存
                val seen = HashSet<String>(8192)

                // 解析 21MB XML 很吃 CPU；降到后台优先级，别和硬解/起播抢
                val tid = android.os.Process.myTid()
                val oldPriority = android.os.Process.getThreadPriority(tid)
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                try {
                    openStream(source, userAgent).use { input ->
                        parse(input, windowStart, windowEnd, programs, idByName, idsByRawName, stats, seen)
                    }
                } finally {
                    android.os.Process.setThreadPriority(oldPriority)
                }

                // 每个频道按开始时间排序，now/next 依赖有序
                programs.values.forEach { it.sortBy { p -> p.startMs } }
                Log.i(
                    TAG,
                    "EPG 解析完成：${programs.size} 个频道，${idByName.size} 个名称映射，" +
                        "源内共 ${stats.total} 条节目（${stats.rangeText()}）"
                )
                val index = EpgIndex(
                    programs, idByName, stats.total, stats.first, stats.last, idsByRawName
                )
                if (cacheFile != null && !index.isEmpty) {
                    writeCache(cacheFile, programs, idByName, idsByRawName, stats)
                }
                index
            }
        }

    /** 解析期统计：源里到底有多少节目、时间范围在哪 —— 用来判断「源过期」。 */
    private class ParseStats {
        var total: Int = 0
        var first: Long = Long.MAX_VALUE
        var last: Long = 0L

        fun onProgramme(startMs: Long, stopMs: Long) {
            total++
            if (startMs > 0L && startMs < first) first = startMs
            if (stopMs > last) last = stopMs
        }

        fun rangeText(): String {
            if (first == Long.MAX_VALUE) return "无"
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            return "${fmt.format(Date(first))} ~ ${fmt.format(Date(last))}"
        }
    }

    private fun writeCache(
        file: File,
        byId: Map<String, List<Program>>,
        idByName: Map<String, String>,
        idsByRawName: Map<String, List<String>>,
        stats: ParseStats,
    ) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                json.encodeToString(
                    EpgCacheData(
                        byId, idByName, stats.total,
                        if (stats.first == Long.MAX_VALUE) 0L else stats.first,
                        stats.last,
                        idsByRawName,
                    )
                )
            )
        }.onFailure { Log.w(TAG, "EPG 缓存写入失败：${it.message}") }
    }

    private fun readCache(file: File): EpgIndex? = runCatching {
        val data = json.decodeFromString<EpgCacheData>(file.readText())
        EpgIndex(
            data.byId, data.idByName, data.totalProgrammes,
            data.firstStartMs, data.lastStopMs, data.idsByRawName,
        )
    }.getOrNull()

    private fun cacheName(source: String): String {
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest(source.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "epg-${md5.take(16)}.json"
    }

    private fun openStream(source: String, userAgent: String): InputStream {
        val raw: InputStream = when {
            source.startsWith("http://", true) || source.startsWith("https://", true) -> {
                val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "*/*")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    error("EPG 下载失败 HTTP $code")
                }
                conn.inputStream
            }
            source.startsWith("file://", true) -> File(java.net.URI(source)).inputStream()
            source.startsWith("/") -> File(source).inputStream()
            source.startsWith("<") -> source.byteInputStream(Charsets.UTF_8)
            else -> error("不支持的 EPG 地址：$source")
        }
        val buffered = BufferedInputStream(raw)
        // gzip 有魔数，不能只看后缀（gitee 的 raw 链接就不带 .gz）
        val magic = ByteArray(2)
        buffered.mark(4)
        val read = buffered.read(magic)
        buffered.reset()
        val isGzip = read == 2 && magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte()
        return if (isGzip) GZIPInputStream(buffered) else buffered
    }

    private fun parse(
        input: InputStream,
        windowStart: Long,
        windowEnd: Long,
        programs: MutableMap<String, MutableList<Program>>,
        idByName: MutableMap<String, String>,
        idsByRawName: MutableMap<String, MutableList<String>>,
        stats: ParseStats,
        seen: MutableSet<String>,
    ) {
        val parser = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = false
        }.newPullParser()
        parser.setInput(input, "UTF-8")

        var inChannel = false
        var currentChannelId: String? = null
        var progChannel: String? = null
        var progStart = 0L
        var progStop = 0L
        var progTitle: String? = null
        var progDesc: String? = null
        var currentText = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentText.setLength(0)
                    when (parser.name) {
                        "channel" -> {
                            inChannel = true
                            currentChannelId = parser.getAttributeValue(null, "id")
                        }
                        "programme" -> {
                            progChannel = parser.getAttributeValue(null, "channel")
                            progStart = parseTime(parser.getAttributeValue(null, "start"))
                            progStop = parseTime(parser.getAttributeValue(null, "stop"))
                            progTitle = null
                            progDesc = null
                        }
                    }
                }

                XmlPullParser.TEXT -> currentText.append(parser.text)

                XmlPullParser.END_TAG -> when (parser.name) {
                    "display-name" -> {
                        if (inChannel) {
                            val id = currentChannelId
                            val name = currentText.toString().trim()
                            if (id != null && name.isNotBlank()) {
                                idByName.putIfAbsent(EpgIndex.normalize(name), id)
                                val raw = name.lowercase(Locale.ROOT)
                                val list = idsByRawName.getOrPut(raw) { mutableListOf() }
                                if (id !in list) list += id
                            }
                        }
                    }
                    "title" -> if (progChannel != null) progTitle = currentText.toString().trim()
                    "desc" -> if (progChannel != null) progDesc = currentText.toString().trim()
                    "channel" -> {
                        inChannel = false
                        currentChannelId = null
                    }
                    "programme" -> {
                        val ch = progChannel
                        val title = progTitle
                        // 统计必须在时间窗过滤之前做：源过期的判断全靠它
                        stats.onProgramme(progStart, progStop)
                        // 只留时间窗内的节目：公开 EPG 解压后 21MB，全留会把机顶盒内存吃紧
                        if (ch != null && !title.isNullOrBlank() &&
                            progStop > windowStart && progStart < windowEnd
                        ) {
                            val key = "$ch|$progStart|$progStop|$title"
                            if (seen.add(key)) {
                                programs.getOrPut(ch) { mutableListOf() }
                                    .add(Program(ch, title, progStart, progStop, progDesc.orEmpty()))
                            }
                        }
                        progChannel = null
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun parseTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            // 形如 20261201000000 +0800
            val body = raw.substringBefore(' ').trim()
            val zone = raw.substringAfter(' ', "").trim().ifBlank { "+0800" }
            val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("GMT$zone")
            }
            fmt.parse(body + " " + zone)?.time ?: 0L
        }.getOrDefault(0L)
    }

    companion object {
        private const val TAG = "MiniStreamEpg"

        /**
         * EPG 站点（尤其 gitee 的 raw 跳转）会按 UA 拦截，okhttp 这类播放器 UA 直接 403 或返回空体。
         * 实测必须用浏览器 UA 才能拿到内容。
         */
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 9; HG680-KD) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000

        /** 只保留「过去 3 小时 ~ 未来 30 小时」的节目，够 now/next 与当天节目单。 */
        private const val WINDOW_BEFORE_MS = 3 * 3600_000L
        private const val WINDOW_AFTER_MS = 30 * 3600_000L

        /** EPG 磁盘缓存有效期：节目单一天换一次，6 小时足够。 */
        private const val CACHE_MAX_AGE_MS = 6 * 3600_000L
    }
}
