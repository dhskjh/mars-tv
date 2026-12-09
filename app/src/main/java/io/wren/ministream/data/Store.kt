package io.wren.ministream.data

import android.content.Context
import io.wren.ministream.model.AppSettings
import io.wren.ministream.model.DecodeMode
import io.wren.ministream.model.HistoryEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 基于 SharedPreferences 的轻量持久化，只用标准 Android API。
 *
 * 频道 id 在不同播放源之间会撞车（同一频道在不同列表里 tvg-id 可能相同），
 * 所以「收藏 / 线路记忆 / 上次观看」这类跟具体源绑定的数据，key 都带源名。
 */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("ministream", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var settings: AppSettings
        get() {
            val raw = prefs.getString("settings", null) ?: return AppSettings()
            val decoded = runCatching { json.decodeFromString<AppSettings>(raw) }.getOrNull()
                ?: return AppSettings()
            // 迁移：老版本只有「机顶盒硬解优先」开关，关掉它的人现在对应「软解」
            return if (!raw.contains("\"decodeMode\"") && raw.contains("\"preferHardwareDecode\":false")) {
                decoded.copy(decodeMode = DecodeMode.SOFTWARE)
            } else {
                decoded
            }
        }
        set(value) = prefs.edit().putString("settings", json.encodeToString(value)).apply()

    // ---------- 收藏 ----------

    fun getFavorites(source: String = ""): Set<String> =
        prefs.getStringSet(key("favorites", source), emptySet())?.toSet() ?: emptySet()

    fun toggleFavorite(channelId: String, source: String = "") {
        val current = getFavorites(source).toMutableSet()
        if (!current.add(channelId)) current.remove(channelId)
        prefs.edit().putStringSet(key("favorites", source), current).apply()
    }

    fun isFavorite(channelId: String, source: String = "") = channelId in getFavorites(source)

    // ---------- 观看历史 / 最近 ----------

    fun getHistory(): List<HistoryEntry> {
        val raw = prefs.getString("history", null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<HistoryEntry>>(raw) }.getOrDefault(emptyList())
    }

    fun record(entry: HistoryEntry) {
        val list = getHistory().filter { it.channelId != entry.channelId }.toMutableList()
        list.add(0, entry)
        prefs.edit().putString("history", json.encodeToString(list.take(100))).apply()
    }

    fun clearHistory() = prefs.edit().remove("history").apply()

    /** 最近看过的频道 id（按时间倒序），供「最近」分组用。 */
    fun getRecent(source: String = "", limit: Int = 20): List<String> =
        (prefs.getString(key("recent", source), null)
            ?.let { runCatching { json.decodeFromString<List<String>>(it) }.getOrNull() })
            .orEmpty().take(limit)

    fun addRecent(channelId: String, source: String = "") {
        val list = getRecent(source, 100).filter { it != channelId }.toMutableList()
        list.add(0, channelId)
        prefs.edit().putString(key("recent", source), json.encodeToString(list.take(50))).apply()
    }

    // ---------- 上次观看 ----------

    fun getLastChannel(source: String = ""): String? = prefs.getString(key("last", source), null)

    fun setLastChannel(channelId: String, source: String = "") {
        prefs.edit().putString(key("last", source), channelId).apply()
    }

    // ---------- 线路记忆 ----------
    // 某个频道上次真正起播成功的线路；下次直接用它，省掉逐条试。

    fun getPreferredUrl(channelId: String, source: String = ""): String? =
        prefs.getString(key("url", source) + "#" + channelId, null)

    fun setPreferredUrl(channelId: String, url: String, source: String = "") {
        prefs.edit().putString(key("url", source) + "#" + channelId, url).apply()
    }

    // ---------- 请求头（三级） ----------

    fun getHeaderRules(level: String): List<HeaderRules.Rule> =
        HeaderRules.parse(prefs.getString("headers_$level", "").orEmpty())

    fun setHeaderRules(level: String, text: String) {
        prefs.edit().putString("headers_$level", text).apply()
    }

    fun getHeaderRulesText(level: String): String = prefs.getString("headers_$level", "").orEmpty()

    /** 频道级请求头按频道存，避免一次改全部。 */
    fun getChannelHeaders(channelId: String, source: String = ""): String =
        prefs.getString("chead#" + source + "#" + channelId, "").orEmpty()

    fun setChannelHeaders(channelId: String, text: String, source: String = "") {
        prefs.edit().putString("chead#" + source + "#" + channelId, text).apply()
    }

    private fun key(name: String, source: String) = if (source.isBlank()) name else "$name@$source"

    // ---------- 备份 / 恢复 ----------

    /** 备份格式版本；将来字段结构变动时递增，导入端据此决定兼容策略。 */
    private val backupVersion = 1

    /**
     * 把整个 SharedPreferences 导出成 JSON。
     *
     * 每个值带上类型标记，因为 prefs 里混着 String / Set<String> / Int / Long /
     * Boolean / Float，不带标记恢复时无法判断该调用哪个 putXxx。收藏、线路记忆、
     * 请求头这类跟源绑定的 key 也在里面，所以是完整备份而非只备份 settings。
     */
    fun exportBackup(): String {
        val entries = buildJsonObject {
            prefs.all.forEach { (key, value) ->
                putJsonObject(key) {
                    when (value) {
                        is String -> { put("t", "s"); put("v", value) }
                        is Set<*> -> {
                            put("t", "ss")
                            putJsonArray("v") { value.forEach { add(JsonPrimitive(it.toString())) } }
                        }
                        is Int -> { put("t", "i"); put("v", value) }
                        is Long -> { put("t", "l"); put("v", value) }
                        is Boolean -> { put("t", "b"); put("v", value) }
                        is Float -> { put("t", "f"); put("v", value.toDouble()) }
                        else -> { put("t", "s"); put("v", value.toString()) }
                    }
                }
            }
        }
        return buildJsonObject {
            put("format", BACKUP_FORMAT)
            put("version", backupVersion)
            put("app", "MARS TV")
            put("exportedAt", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
            put("data", entries)
        }.toString()
    }

    /**
     * 从备份 JSON 恢复。返回恢复的条目数；格式不合法时抛异常由调用方提示。
     * 先写临时 map 再一次性 clear + 提交，避免中途失败把配置清一半。
     */
    fun importBackup(raw: String): Int {
        val root = json.parseToJsonElement(raw).jsonObject
        val format = (root["format"] as? JsonPrimitive)?.content
        require(format == BACKUP_FORMAT) { "不是 MARS TV 备份文件" }
        val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        require(version in 1..backupVersion) { "备份版本不兼容：$version" }
        val data = root["data"]?.jsonObject ?: error("备份缺少 data 字段")

        // 先解析到内存，全部成功后再落盘
        val pending = mutableListOf<Pair<String, android.content.SharedPreferences.Editor.() -> Unit>>()
        data.forEach { (key, el) ->
            val obj = el.jsonObject
            val type = (obj["t"] as? JsonPrimitive)?.content ?: return@forEach
            val v = obj["v"] ?: return@forEach
            when {
                type == "s" && v is JsonPrimitive -> {
                    val text = v.content
                    pending += key to { putString(key, text) }
                }
                type == "ss" && v is JsonArray -> {
                    val set = v.map { (it as? JsonPrimitive)?.content.orEmpty() }.toSet()
                    pending += key to { putStringSet(key, set) }
                }
                type == "i" && v is JsonPrimitive -> {
                    val num = v.content.toIntOrNull() ?: return@forEach
                    pending += key to { putInt(key, num) }
                }
                type == "l" && v is JsonPrimitive -> {
                    val num = v.content.toLongOrNull() ?: return@forEach
                    pending += key to { putLong(key, num) }
                }
                type == "b" && v is JsonPrimitive -> {
                    val bool = v.content.toBooleanStrictOrNull() ?: return@forEach
                    pending += key to { putBoolean(key, bool) }
                }
                type == "f" && v is JsonPrimitive -> {
                    val num = v.content.toFloatOrNull() ?: return@forEach
                    pending += key to { putFloat(key, num) }
                }
            }
        }
        require(pending.isNotEmpty()) { "备份里没有可恢复的数据" }

        val editor = prefs.edit().clear()
        pending.forEach { (_, apply) -> editor.apply() }
        check(editor.commit()) { "写入失败" }
        return pending.size
    }

    /** app 专属外部目录下的备份文件夹，targetSdk 35 下无需存储权限。 */
    /**
     * 备份目录：优先用用户在设置里填的自定义绝对路径；
     * 留空或该路径不可写时回落到 app 专属外部目录。
     */
    fun backupDir(): File {
        val custom = settings.backupDir.trim()
        val dir = if (custom.isNotBlank()) File(custom) else File(appContext.getExternalFilesDir(null), "backup")
        return runCatching {
            dir.mkdirs()
            dir
        }.getOrElse {
            File(appContext.getExternalFilesDir(null), "backup").apply { mkdirs() }
        }
    }

    fun listBackups(): List<File> =
        (backupDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .toList()

    fun writeBackupFile(name: String, content: String): File {
        val file = File(backupDir(), name)
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    fun readBackupFile(file: File): String = file.readText(Charsets.UTF_8)

    companion object {
        const val LEVEL_GLOBAL = "global"
        const val LEVEL_PLAYLIST = "playlist"
        private const val BACKUP_FORMAT = "mars-tv-backup"
    }
}
