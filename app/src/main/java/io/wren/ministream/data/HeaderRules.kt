package io.wren.ministream.data

/**
 * 按主机匹配覆盖请求头（User-Agent / Referer 等）。
 *
 * 文本格式：每行一条规则，`主机模式|头名|头值`，`#` 开头为注释。
 * 主机模式支持三种写法，优先级从高到低：
 *   1. 精确域名      example.com
 *   2. 通配子域      *.example.com
 *   3. IP 段前缀     39.134.115.*
 *
 * 匹配不到任何规则时返回空 Map，由调用方决定是否回落到上一级配置。
 */
object HeaderRules {

    private val ipPrefix = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3})\.\*$""")

    data class Rule(val pattern: String, val headers: Map<String, String>)

    fun parse(text: String): List<Rule> {
        val byPattern = LinkedHashMap<String, MutableMap<String, String>>()
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split('|')
            if (parts.size < 3) return@forEach
            val pattern = parts[0].trim()
            val name = parts[1].trim()
            val value = parts.drop(2).joinToString("|").trim()
            if (pattern.isEmpty() || name.isEmpty()) return@forEach
            byPattern.getOrPut(pattern) { LinkedHashMap() }[name] = value
        }
        return byPattern.map { Rule(it.key, it.value) }
    }

    fun serialize(rules: List<Rule>): String = rules.joinToString("\n") { r ->
        r.headers.entries.joinToString("\n") { (k, v) -> "${r.pattern}|$k|$v" }
    }

    /** 取出 host（不含端口），用于匹配。 */
    fun hostOf(url: String): String = runCatching {
        val u = java.net.URI(url.replace("://@", "://"))
        u.host ?: ""
    }.getOrDefault("")

    fun match(rules: List<Rule>, url: String): Map<String, String> {
        if (rules.isEmpty()) return emptyMap()
        val host = hostOf(url)
        if (host.isBlank()) return emptyMap()

        // 精确优先
        rules.firstOrNull { it.pattern.equals(host, ignoreCase = true) }
            ?.let { return it.headers }

        // 通配子域 *.example.com
        rules.firstOrNull { r ->
            r.pattern.startsWith("*.") &&
                host.endsWith(r.pattern.removePrefix("*"), ignoreCase = true)
        }?.let { return it.headers }

        // IP 段 39.134.115.*
        rules.firstOrNull { r ->
            val m = ipPrefix.find(r.pattern)
            m != null && host.startsWith(m.groupValues[1] + ".")
        }?.let { return it.headers }

        return emptyMap()
    }

    /**
     * 三级覆盖：频道 > 列表 > 全局。后一级只在前面没给出同名头时才生效。
     */
    fun resolve(
        url: String,
        channelRules: List<Rule>,
        playlistRules: List<Rule>,
        globalRules: List<Rule>,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out.putAll(match(globalRules, url))
        out.putAll(match(playlistRules, url))
        out.putAll(match(channelRules, url))
        return out
    }
}
