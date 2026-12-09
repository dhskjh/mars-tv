package io.wren.ministream.data

import io.wren.ministream.model.Channel
import io.wren.ministream.model.Stream

/** 解析结果：频道 + 列表头部带出来的 EPG 地址。 */
data class M3uResult(
    val channels: List<Channel>,
    val epgUrl: String = "",
)

/**
 * 轻量 M3U 解析器：支持 #EXTM3U、#EXTINF、#EXTGRP、tvg-id/tvg-name/tvg-logo/group-title 属性，
 * 头部 x-tvg-url，以及同一频道的多条线路（同名频道合并 streams）。
 * 不下载、不执行任何 URL。
 */
object M3uParser {

    private val attrRegex = Regex("""([\w-]+)="([^"]*)"""")
    private val fccRegex = Regex("""[?&]fcc=([^&\s]+)""", RegexOption.IGNORE_CASE)

    fun parse(text: String, source: String = ""): List<Channel> = parseFull(text, source).channels

    fun parseFull(text: String, source: String = ""): M3uResult {
        val result = LinkedHashMap<String, Channel>()
        var pendingName: String? = null
        var pendingLogo: String? = null
        var pendingId: String? = null
        var pendingTvgName: String? = null
        var pendingGroup: String? = null        // 本条 EXTINF 的 group-title
        var stickyGroup: String? = null         // #EXTGRP 设置的分组，持续生效到下一个 #EXTGRP
        var epgUrl = ""

        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit

                line.startsWith("#EXTM3U") -> {
                    // 头部可能带 x-tvg-url="http://.../epg.xml"
                    epgUrl = attrRegex.findAll(line)
                        .firstOrNull { it.groupValues[1].equals("x-tvg-url", ignoreCase = true) }
                        ?.groupValues?.get(2).orEmpty()
                }

                line.startsWith("#EXTINF:") -> {
                    val rest = line.removePrefix("#EXTINF:")
                    val attrs = attrRegex.findAll(rest).associate { it.groupValues[1] to it.groupValues[2] }
                    // 去掉所有属性后剩下 "-1 ,频道名"，频道名在最后一个逗号之后。
                    // 早期版本用 substringAfter(":") 取名字，去掉属性后已无冒号，导致名字恒为空、
                    // 退化成 URL——这是「列表加载成功但全是链接」的根因。
                    val withoutAttrs = attrRegex.replace(rest, "")
                    val name = withoutAttrs.substringAfter(",", "").trim().ifEmpty { null }
                    pendingName = name
                    pendingGroup = attrs["group-title"]
                    pendingLogo = attrs["tvg-logo"]
                    pendingId = attrs["tvg-id"]
                    pendingTvgName = attrs["tvg-name"]
                }

                line.startsWith("#EXTGRP:") -> {
                    // #EXTGRP 按规范作用于后续所有频道，直到下一个 #EXTGRP 出现
                    stickyGroup = line.removePrefix("#EXTGRP:").trim().ifEmpty { null }
                }

                line.startsWith("#") -> Unit

                else -> {
                    val name = pendingName ?: line.substringAfterLast('/').substringBefore('?')
                    // 同名频道视为同频道的不同线路，合并 streams。
                    // 早期版本把 URL 拼进 key，导致永远不合并、只增重复项。
                    val existing = result[name]
                    if (existing != null) {
                        if (existing.streams.none { it.url == line }) {
                            result[name] = existing.copy(
                                streams = existing.streams + Stream(url = line, fcc = extractFcc(line))
                            )
                        }
                    } else {
                        // tvg-id 可能被多个频道共用（同源不同号），而 UI 用 id 作 LazyColumn key，
                        // 重复 key 会直接抛 IllegalArgumentException。这里保证 id 唯一。
                        val rawId = pendingId?.takeIf { it.isNotBlank() } ?: name
                        val id = if (result.values.any { it.id == rawId }) "$rawId#$name" else rawId
                        result[name] = Channel(
                            id = id,
                            name = name,
                            group = pendingGroup ?: stickyGroup ?: "未分组",
                            logo = pendingLogo ?: "",
                            tvgId = pendingId.orEmpty(),
                            tvgName = pendingTvgName.orEmpty(),
                            number = result.size + 1,
                            streams = listOf(Stream(url = line, fcc = extractFcc(line)))
                        )
                    }
                    pendingName = null
                    pendingGroup = null
                    pendingLogo = null
                    pendingId = null
                    pendingTvgName = null
                    // 注意：stickyGroup 不清空，由 #EXTGRP 自己控制生命周期
                }
            }
        }
        return M3uResult(result.values.toList(), epgUrl)
    }

    /** 从播放地址里取 FCC 服务器，例如 `rtp://239.1.1.1:8001/?fcc=192.0.2.1:8027`。 */
    private fun extractFcc(url: String): String =
        fccRegex.find(url)?.groupValues?.get(1).orEmpty()

    /** 按 group 分组，保持原始顺序。 */
    fun groupByGroup(channels: List<Channel>): Map<String, List<Channel>> {
        return channels.groupBy { it.group.ifBlank { "未分组" } }
    }
}
