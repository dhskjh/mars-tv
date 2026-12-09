package io.wren.ministream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.model.Channel
import io.wren.ministream.model.NowNext
import java.util.Locale

/** 播放信息面板要显示的实时数据，由 Activity 每秒采样一次。 */
data class PlayerSnapshot(
    val videoCodec: String = "",
    val decoderName: String = "",
    val hardware: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val bitrate: Long = 0L,
    val bytesPerSecond: Long = 0L,
    /** 缓冲领先量（毫秒），即「延迟」。 */
    val latencyMs: Long = 0L,
    val audioMime: String = "",
    val audioSupported: Boolean = true,
    /** 音频实际由谁解：MediaCodec / FFmpeg 软解（mp2）/ 无解码器。 */
    val audioDecoder: String = "",
)

/** 左下角播放信息块：频道名 + 编码标签 + 正在播放/稍后播放 + 四项指标。 */
@Composable
fun PlayInfoBlock(
    channel: Channel?,
    nowNext: NowNext,
    snapshot: PlayerSnapshot,
    modifier: Modifier = Modifier,
) {
    if (channel == null) return
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = channel.name,
                style = OsdTextStyle.copy(fontSize = 22.sp, fontWeight = FontWeight.Medium),
            )
            Spacer(Modifier.width(10.dp))
            Tag(text = "IPV4")
            val resolutionTag = when {
                snapshot.height >= 2160 -> "4K UHD"
                snapshot.height >= 1080 -> "FHD"
                snapshot.height > 0 -> "${snapshot.height}P"
                else -> ""
            }
            if (resolutionTag.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Tag(text = resolutionTag, amber = true)
            }
            if (snapshot.videoCodec.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Tag(text = snapshot.videoCodec, amber = true)
            }
            Spacer(Modifier.width(6.dp))
            Tag(text = if (snapshot.hardware) "硬解" else "软解", amber = snapshot.hardware)
        }

        Spacer(Modifier.height(8.dp))
        InfoLine(label = "正在播放", text = nowNext.now?.title.orEmpty())
        Spacer(Modifier.height(3.dp))
        InfoLine(label = "稍后播放", text = nowNext.next?.title.orEmpty())

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Metric("延迟", if (snapshot.latencyMs > 0) "${snapshot.latencyMs}ms" else "-")
            Metric("帧率", if (snapshot.frameRate > 0f)
                String.format(Locale.US, "%.0ffps", snapshot.frameRate) else "-")
            Metric("网速", formatSpeed(snapshot.bytesPerSecond))
            Metric("码流", if (snapshot.bitrate > 0)
                String.format(Locale.US, "%.1fMbps", snapshot.bitrate / 1_000_000.0) else "-")
        }
    }
}

@Composable
private fun InfoLine(label: String, text: String) {
    Row {
        Text(text = label, color = TvColors.TextDim, fontSize = 12.sp, modifier = Modifier.width(62.dp))
        Text(
            text = text.ifBlank { "暂无节目信息" },
            color = if (text.isBlank()) TvColors.TextDim else TvColors.TextPrimary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(320.dp),
        )
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column {
        Text(text = label, color = TvColors.TextDim, fontSize = 11.sp)
        Text(text = value, color = TvColors.TextPrimary, fontSize = 14.sp)
    }
}

private fun formatSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond <= 0L -> "-"
    bytesPerSecond >= 1024L * 1024L ->
        String.format(Locale.US, "%.1fMB/s", bytesPerSecond / 1024.0 / 1024.0)
    else -> String.format(Locale.US, "%dKB/s", bytesPerSecond / 1024L)
}
