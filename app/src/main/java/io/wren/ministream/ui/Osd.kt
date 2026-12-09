package io.wren.ministream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.model.Channel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 带阴影的白色文字：OSD 直接叠在视频画面上，不加阴影遇到亮场景就看不清。 */
val OsdTextStyle = TextStyle(
    color = TvColors.TextPrimary,
    shadow = androidx.compose.ui.graphics.Shadow(
        color = TvColors.Shadow,
        blurRadius = 6f,
        offset = androidx.compose.ui.geometry.Offset(0f, 2f),
    ),
)

/** 小标签：琥珀色描边（4K UHD / HLG / 硬解），或中性灰底。 */
@Composable
fun Tag(text: String, amber: Boolean = false, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .then(
                if (amber) Modifier.border(1.dp, TvColors.TagAmber, RoundedCornerShape(4.dp))
                else Modifier.background(TvColors.TagNeutral)
            )
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = if (amber) TvColors.TagAmber else TvColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** 右上角：频道号 + 日期 + 时间。 */
@Composable
fun ClockAndNumber(channelNumber: Int, modifier: Modifier = Modifier) {
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val dateFmt = remember { SimpleDateFormat("MM/dd EEE", Locale.CHINA) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Row(modifier = modifier, verticalAlignment = Alignment.Top) {
        if (channelNumber > 0) {
            Text(
                text = channelNumber.toString(),
                style = OsdTextStyle.copy(fontSize = 34.sp, fontWeight = FontWeight.Light),
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = dateFmt.format(Date(now)),
                style = OsdTextStyle.copy(fontSize = 12.sp),
            )
            Text(
                text = timeFmt.format(Date(now)),
                style = OsdTextStyle.copy(fontSize = 18.sp),
            )
        }
    }
}

/** 右下角：实时网速。 */
@Composable
fun NetSpeed(bytesPerSecond: Long, modifier: Modifier = Modifier) {
    val text = when {
        bytesPerSecond <= 0L -> "0 KB/s"
        bytesPerSecond >= 1024L * 1024L ->
            String.format(Locale.US, "%.1fMB/s", bytesPerSecond / 1024.0 / 1024.0)
        else -> String.format(Locale.US, "%dKB/s", bytesPerSecond / 1024L)
    }
    Text(text = text, style = OsdTextStyle.copy(fontSize = 13.sp), modifier = modifier)
}

/** 左上角：频道名 + 画质标签（不画台标方块，台标加载失败时那个首字方块很难看）。 */
@Composable
fun ChannelBadge(channel: Channel, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(
                text = channel.name,
                style = OsdTextStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Medium),
            )
            val tag = channel.qualityTag
            if (tag.isNotBlank()) {
                Spacer(Modifier.size(4.dp))
                Tag(text = tag, amber = true)
            }
        }
    }
}

/** 数字键选台时显示已输入的频道号（右上角，频道号下方）。 */
@Composable
fun DigitInput(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xB3000000))
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** 顶部居中的状态提示（加载中 / 错误）。 */
@Composable
fun StatusToast(text: String, isError: Boolean = false, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = if (isError) TvColors.Error else TvColors.TextPrimary,
            fontSize = 13.sp,
        )
    }
}

/** 底部居中的操作提示，例如「确认 播放　返回 关闭」。 */
@Composable
fun KeyHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = TvColors.TextSecondary,
        fontSize = 12.sp,
        modifier = modifier,
    )
}

/** 加载中遮罩：列表还没加载出来时全屏显示。 */
@Composable
fun LoadingScreen(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(text = text, color = TvColors.TextPrimary, fontSize = 15.sp)
        }
    }
}
