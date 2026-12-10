package io.wren.ministream.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/** 一条播放线路。 */
@Immutable
@Serializable
data class Stream(
    val url: String,
    val name: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** FCC 服务器（IP:端口），来自 m3u 的 ?fcc= 参数；空表示不支持快速切台。 */
    val fcc: String = "",
)

/** 频道：一个名字可对应多条线路（主线路优先）。 */
@Immutable
@Serializable
data class Channel(
    val id: String,
    val name: String,
    val group: String = "",
    val logo: String = "",
    /** m3u 的 tvg-id，EPG 匹配用；可能多个频道共用同一个。 */
    val tvgId: String = "",
    /** tvg-name，EPG 匹配的第二把钥匙。 */
    val tvgName: String = "",
    /** 频道序号（列表里的位置），OSD 右上角显示用。 */
    val number: Int = 0,
    val streams: List<Stream> = emptyList(),
) {
    val primary: String? get() = streams.firstOrNull()?.url

    /** 去掉 [HD]/[4K] 之类的清晰度后缀，用于 EPG 名称匹配。 */
    val cleanName: String
        get() = name.replace(Regex("""\s*\[[^\]]*]\s*$"""), "").trim()

    /** 清晰度标签，例如 [4K] → "4K"、[HD] → "HD"。 */
    val qualityTag: String
        get() = Regex("""\[([^\]]+)]\s*$""").find(name)?.groupValues?.get(1).orEmpty()
}

/** 视频解码方式。 */
@Serializable
enum class DecodeMode(val label: String, val desc: String) {
    /** 有硬解就用硬解；没有硬解器或硬解起不来时自动回落软解。 */
    AUTO("自动", "优先硬解，没有硬解器或硬解失败时自动回落软解"),
    /** 只把硬件解码器交给播放器，不允许回落（硬解起不来就是黑屏）。 */
    HARDWARE("系统硬解", "只用系统硬件解码器，不回落软解"),
    /** 只用软件解码器（CPU 解码）：兼容性最好，但 4K / 高码率会很卡。 */
    SOFTWARE("软解", "只用软件解码器（CPU 解码），4K 会很卡"),
}

/** 用户配置。 */
@Serializable
data class AppSettings(
    val playlistUrl: String = "",
    /** 视频解码方式：自动 / 系统硬解 / 软解。 */
    val decodeMode: DecodeMode = DecodeMode.AUTO,
    val pairingPort: Int = 8899,
    val pairingToken: String = "",
    val bufferMs: Int = 1500,
    /** EPG 地址；空则用 m3u 头部的 x-tvg-url。软件不带任何内置节目单。 */
    val epgUrl: String = "",
    /** 节目单总开关：关掉后不加载节目单，选台浮层也不显示节目单那一栏。 */
    val epgEnabled: Boolean = true,
    /** FCC 总开关：关闭时即使配了服务器地址也不启用 FCC，走纯组播。 */
    val fccEnabled: Boolean = true,
    /** 全局 FCC 服务器（IP:端口）。列表里没写 ?fcc= 时用它；空表示不启用 FCC。 */
    val fccServer: String = "",
    /** 全局请求头。 */
    val globalHeaders: Map<String, String> = emptyMap(),
    /** 多个播放源：名称 → 地址。 */
    val sources: Map<String, String> = emptyMap(),
    /** 多个节目单：名称 → 地址。 */
    val epgSources: Map<String, String> = emptyMap(),
    /** 当前使用的播放源名称。 */
    val currentSource: String = "",
    /** 是否显示实时网速。 */
    val showNetSpeed: Boolean = true,
    /** 是否启用预连接（提前建 socket / 解码器）。 */
    val prewarm: Boolean = true,
    /** 换台时是否定格上一台画面，直到新画面出现（避免黑屏）。 */
    val keepLastFrame: Boolean = true,
    /** 备份文件目录（绝对路径）；留空则用 app 专属外部目录的 backup 子目录。 */
    val backupDir: String = "",
    /** 开机自启：开机广播后自动打开 MARS TV。 */
    val autoStart: Boolean = false,
    /** 画中画总开关：按 HOME 时以小窗继续播放（Android 8+）。 */
    val pipEnabled: Boolean = false,
    /** 多画面总开关：关掉后入口不显示，也不会创建多路播放器。 */
    val multiViewEnabled: Boolean = false,
    /** 多画面布局：最多 4 宫格（1 / 2 / 4）。 */
    val multiViewLayout: Int = 4,
)

@Serializable
data class HistoryEntry(
    val channelId: String,
    val channelName: String,
    val url: String,
    val positionMs: Long = 0L,
    val watchedAt: Long = 0L,
)

/** EPG 里的一条节目。 */
@Immutable
@Serializable
data class Program(
    val channelId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val description: String = "",
) {
    fun isLiveAt(t: Long): Boolean = t in startMs until endMs

    fun progressAt(t: Long): Float {
        val span = (endMs - startMs).toFloat()
        if (span <= 0f) return 0f
        return ((t - startMs).toFloat() / span).coerceIn(0f, 1f)
    }
}

/** 某个频道当前的 now / next。 */
@Immutable
data class NowNext(
    val now: Program?,
    val next: Program?,
)
