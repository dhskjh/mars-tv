package io.wren.ministream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.model.Program
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 面板里的一行。 */
data class PanelItem(
    val text: String,
    val sub: String = "",
    val enabled: Boolean = true,
)

/** 通用左侧面板：标题 + 可上下选择的列表。 */
@Composable
fun SidePanel(
    title: String,
    items: List<PanelItem>,
    selectedIndex: Int,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    footer: String = "",
) {
    val state = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        state.animateScrollToItem((selectedIndex - 3).coerceAtLeast(0))
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(TvColors.Panel)
            .padding(16.dp)
    ) {
        Text(
            text = title,
            color = TvColors.TextPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(10.dp))
        LazyColumn(state = state, modifier = Modifier.weight(1f)) {
            itemsIndexed(items, key = { i, it -> "$i-${it.text}" }) { index, item ->
                val selected = index == selectedIndex
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) TvColors.ChannelSelected else Color.Transparent)
                        .clickable(enabled = item.enabled) { onClick(index) }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = item.text,
                        color = when {
                            !item.enabled -> TvColors.TextDim
                            else -> TvColors.TextPrimary
                        },
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.sub.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = item.sub,
                            color = if (selected) TvColors.TextPrimary else TvColors.TextSecondary,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (footer.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(text = footer, color = TvColors.TextDim, fontSize = 13.sp)
        }
    }
}

/**
 * 节目单栏：按「已播 / 正在播出 / 稍后」分区，正在播出的带进度条。
 *
 * 打开时自动把「正在播出」那一行滚到垂直居中——节目单是以当前时间为中心看的，
 * 而不是从最早一条开始翻。焦点移进来（右键）后可以上下浏览，光标行同样保持居中。
 * 节目本身不可选（回看/时移没做），所以确认键在这里不做任何事。
 */
@Composable
fun EpgColumn(
    title: String,
    programs: List<Program>,
    modifier: Modifier = Modifier,
    status: String = "",
    /** 焦点是否在这一栏（决定光标是否高亮）。 */
    focused: Boolean = false,
    /** 光标所在的节目下标，-1 表示没有光标。 */
    cursor: Int = -1,
    onProgramClick: (Int) -> Unit = {},
) {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    val density = LocalDensity.current
    val state = rememberLazyListState()
    // 每 30 秒刷新一次「现在」，进度条和分区才会自己往前走
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(30_000)
        }
    }

    // rows 里带节目下标：光标是在 programs 上的下标，渲染时要换算成列表行号
    val rows = remember(programs, now) {
        val out = mutableListOf<EpgRow>()
        var lastSection = ""
        programs.forEachIndexed { i, p ->
            val section = when {
                p.endMs <= now -> "已播"
                p.startMs <= now -> "正在播出"
                else -> "稍后"
            }
            if (section != lastSection) {
                out += EpgRow(section, null, -1)
                lastSection = section
            }
            out += EpgRow(null, p, i)
        }
        out
    }

    // 「现在」所在的那一行：正在播出的 → 第一条还没开始的 → 最后一条
    val nowRow = remember(rows, now) {
        rows.indexOfFirst { it.program?.isLiveAt(now) == true }
            .let { if (it >= 0) it else rows.indexOfFirst { it.program != null && it.program.startMs > now } }
            .let { if (it >= 0) it else rows.indexOfLast { it.program != null } }
    }
    val cursorRow = remember(rows, cursor) {
        if (cursor < 0) -1 else rows.indexOfFirst { it.index == cursor }
    }

    // 视口高度要等第一次布局才知道；知道之后才能把目标行放到正中间
    var viewportPx by remember { mutableStateOf(0) }
    val rowHeightPx = with(density) { 44.dp.roundToPx() }
    val headerHeightPx = with(density) { 32.dp.roundToPx() }

    // 把某一行放到视口正中。
    // 不用 scrollToItem(index, scrollOffset) —— 实测它的偏移量会把目标行推到视口上方好几行，
    // 改成「先滚到这一行（它落在视口顶部），再按像素往回滚半个视口」，结果可预期。
    suspend fun centerOn(index: Int) {
        if (viewportPx <= 0 || index < 0 || index > rows.lastIndex) return
        val h = if (rows[index].program != null) rowHeightPx else headerHeightPx
        state.scrollToItem(index)
        val delta = ((viewportPx - h) / 2f).coerceAtLeast(0f)
        if (delta > 0f) state.scrollBy(-delta)
    }

    // 只有这一个滚动入口：焦点在节目单里就跟光标走，否则就回到「正在播出」那一行。
    // 以前是「自动居中」和「跟随光标」两个效果各滚一次，互相覆盖，光标一动就乱跑。
    val targetRow = if (focused && cursorRow >= 0) cursorRow else nowRow
    LaunchedEffect(title, rows.size, focused, cursorRow, viewportPx) { centerOn(targetRow) }

    Column(
        // 底色和左边的栏目 / 频道列完全一样（外层浮层已经铺了一层，这里不再叠第二层），
        // 否则节目单这一栏会明显比左边黑一档。
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Text(
            text = "节目单 · $title",
            color = TvColors.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))

        if (programs.isEmpty()) {
            // 空白是最容易让人困惑的状态，所以把原因直接写出来：
            // 「正在加载…」/「源已过期」/「这个频道没匹配到节目」/「节目单已关闭」
            Text(
                text = status.ifBlank { "这个频道没有节目数据" },
                color = if (status.startsWith("正在")) TvColors.TextSecondary else TvColors.TagAmber,
                fontSize = 15.sp,
                lineHeight = 22.sp,
            )
        } else {
            LazyColumn(
                state = state,
                modifier = Modifier
                    .weight(1f)
                    .onSizeChanged { viewportPx = it.height },
            ) {
                itemsIndexed(rows, key = { i, r -> "$i-${r.header ?: r.program?.startMs}" }) { _, row ->
                    val p = row.program
                    if (row.header != null) {
                        Text(
                            text = row.header,
                            color = TvColors.TextDim,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
                        )
                    } else if (p != null) {
                        val live = p.isLiveAt(now)
                        val selected = focused && row.index == cursor
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (selected) TvColors.ChannelSelected else Color.Transparent
                                )
                                .clickable { onProgramClick(row.index) }
                                .padding(horizontal = 6.dp, vertical = 7.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${fmt.format(Date(p.startMs))}-${fmt.format(Date(p.endMs))}",
                                    color = if (selected) Color.White else TvColors.TextDim,
                                    fontSize = 14.sp,
                                    modifier = Modifier.width(104.dp),
                                )
                                Text(
                                    text = p.title,
                                    color = when {
                                        selected || live -> Color.White
                                        else -> TvColors.TextSecondary
                                    },
                                    fontSize = 16.sp,
                                    fontWeight = if (live || selected) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (live) {
                                Spacer(Modifier.height(5.dp))
                                // 进度条：当前节目播到哪了
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(TvColors.TagNeutral)
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(p.progressAt(now))
                                            .height(3.dp)
                                            .background(TvColors.TagAmber)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // 提示行常驻：焦点进出时列表高度不变，滚动位置就不会跟着跳
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (focused) "上下键浏览节目单　左键回到频道" else "右键浏览节目单",
                color = if (focused) TvColors.TextSecondary else TvColors.TextDim,
                fontSize = 13.sp,
            )
        }
    }
}

private class EpgRow(val header: String?, val program: Program?, val index: Int)

/** 解码与码流面板：起播拆解 + 解码器 + 实时指标。 */
@Composable
fun DecodeInfoPanel(
    snapshot: PlayerSnapshot,
    startSummary: String,
    fccState: String,
    decoderDetail: String,
    decodeMode: String = "",
    hardware: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(TvColors.Panel)
            .padding(18.dp)
    ) {
        Text("解码与码流", color = TvColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        if (decodeMode.isNotBlank()) {
            Field("解码方式", decodeMode + if (hardware) "（当前硬解）" else "（当前软解）")
        }
        Field("视频解码器", decoderDetail.ifBlank { "-" })
        Field("分辨率", if (snapshot.width > 0) "${snapshot.width}×${snapshot.height}" else "-")
        Field("帧率", if (snapshot.frameRate > 0f)
            String.format(Locale.US, "%.2f fps", snapshot.frameRate) else "-")
        Field("码流", if (snapshot.bitrate > 0)
            String.format(Locale.US, "%.2f Mbps", snapshot.bitrate / 1_000_000.0) else "-")
        Field("网速", if (snapshot.bytesPerSecond > 0)
            String.format(Locale.US, "%.1f KB/s", snapshot.bytesPerSecond / 1024.0) else "-")
        Field("音频", snapshot.audioMime.ifBlank { "-" } + when {
            snapshot.audioMime.isBlank() -> ""
            !snapshot.audioSupported -> "（无解码器，静音）"
            snapshot.audioDecoder.isNotBlank() -> "（${snapshot.audioDecoder}）"
            else -> ""
        })
        Field("FCC", fccState)
        Spacer(Modifier.height(10.dp))
        Text("起播拆解", color = TvColors.TextSecondary, fontSize = 14.sp)
        Spacer(Modifier.height(4.dp))
        Text(startSummary, color = TvColors.TextPrimary, fontSize = 16.sp)
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(text = label, color = TvColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.width(112.dp))
        Text(
            text = value,
            color = TvColors.TextPrimary,
            fontSize = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(360.dp),
        )
    }
}
