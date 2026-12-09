package io.wren.ministream.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import io.wren.ministream.model.DecodeMode

/**
 * 按「解码方式」挑解码器的选择器。
 *
 * Media3 1.5.x 的 MediaCodecSelector 只有一个抽象方法 getDecoderInfos，
 * 播放器会按返回顺序依次尝试，所以「顺序」就是优先级：
 *
 * - [DecodeMode.HARDWARE]：只给硬件解码器（过滤掉 OMX.google.* / c2.android.* 这类软解器）。
 * - [DecodeMode.SOFTWARE]：只给软件解码器（CPU 解码）。
 * - [DecodeMode.AUTO]：硬解排前面、软解接在后面；硬解器不可用时 Media3 会自己往后回落。
 *
 * 过滤后为空（该编码确实没有这一类解码器）时回落到完整列表，宁可起播也不要黑屏。
 * 音频一律不筛：机顶盒上音频几乎只有软解器，筛掉就等于没声音。
 */
@UnstableApi
class ModeCodecSelector(private val mode: DecodeMode) : MediaCodecSelector {

    private val softwareMarkers = listOf(
        "google",       // OMX.google.h264.decoder
        "c2.android",   // c2.android.avc.decoder（Codec2 软解）
        "software",
        "sw.",
        "ffmpeg",
    )

    private fun isSoftware(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase()
        return softwareMarkers.any { name.contains(it) }
    }

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val all = runCatching {
            MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
        }.getOrDefault(emptyList())

        if (all.isEmpty()) return emptyList()

        // 音频不筛：机顶盒的音频基本只有软解器；MP2 更是只能靠 FFmpeg 扩展渲染器。
        if (mimeType.startsWith("audio/")) return all

        val hardware = all.filterNot { isSoftware(it) }
        val software = all.filter { isSoftware(it) }

        val ordered = when (mode) {
            DecodeMode.HARDWARE -> if (hardware.isNotEmpty()) hardware else all
            DecodeMode.SOFTWARE -> if (software.isNotEmpty()) software else all
            DecodeMode.AUTO -> hardware + software
        }

        // 记录最终选到的是不是硬解，播放信息面板要显示这个标签
        val first = ordered.firstOrNull() ?: all.first()
        lastVideoSelectionHardware = !isSoftware(first)
        lastVideoDecoderName = first.name
        return ordered
    }

    /** 最近一次视频解码器选择是否落在了硬解上。 */
    @Volatile
    var lastVideoSelectionHardware: Boolean = false
        private set

    /** 最近一次选中的视频解码器组件名，例如 OMX.hivendor.video.decoder.avc。 */
    @Volatile
    var lastVideoDecoderName: String = ""
        private set
}
