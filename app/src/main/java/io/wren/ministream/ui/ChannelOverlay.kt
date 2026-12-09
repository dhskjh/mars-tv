package io.wren.ministream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.data.EpgIndex
import io.wren.ministream.model.Channel
import io.wren.ministream.model.Program

/** 一个分组：名字 + 组内频道。 */
@Immutable
data class ChannelGroup(val name: String, val channels: List<Channel>)

/**
 * 选台浮层，仿 VSTV：盖在播放画面左侧，画面不中断。
 *
 * 三栏：栏目列 + 频道列 + 节目单列。节目单列跟着频道列的光标走，
 * 显示光标所在频道的「已播 / 正在播出 / 稍后」；节目单总开关关掉时这一栏不出现。
 *
 * 光标（当前所在的那一列的选中项）= 饱和蓝底 + 白字；
 * 另一列的选中项 = 中性灰底，表示「记住的位置」而不是光标。
 * 焦点在哪一列由外部传进来——按键统一在 Activity 里处理，
 * 不依赖 Compose 焦点系统（机顶盒上 adb keyevent 与遥控器行为一致，最稳）。
 */
@Composable
fun ChannelOverlay(
    groups: List<ChannelGroup>,
    groupIndex: Int,
    channelIndex: Int,
    focusChannelColumn: Boolean,
    playingChannelId: String,
    epg: EpgIndex?,
    favorites: Set<String>,
    showEpg: Boolean,
    epgTitle: String,
    epgPrograms: List<Program>,
    epgStatus: String,
    onGroupClick: (Int) -> Unit,
    onChannelClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** 焦点是否在节目单列（右键进、左键出）。 */
    focusEpgColumn: Boolean = false,
    /** 节目单列里的光标位置（节目下标），-1 表示还没有光标。 */
    epgCursor: Int = -1,
    onEpgClick: (Int) -> Unit = {},
) {
    // 每个频道当前节目名预先算好：EpgIndex.resolve 里有模糊匹配，逐行实时算会卡列表滚动。
    val nowTitles = remember(groups, epg) {
        val out = HashMap<String, String>(256)
        groups.forEach { g ->
            g.channels.forEach { ch ->
                if (out.containsKey(ch.id)) return@forEach
                val now = runCatching { epg?.nowNext(ch)?.now }.getOrNull()
                out[ch.id] = now?.title.orEmpty()
            }
        }
        out
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(TvColors.Panel)
            .padding(12.dp)
    ) {
        GroupColumn(
            groups = groups,
            selectedIndex = groupIndex,
            focused = !focusChannelColumn && !focusEpgColumn,
            onClick = onGroupClick,
            modifier = Modifier.width(156.dp).fillMaxHeight(),
        )
        Spacer(Modifier.width(10.dp))
        ChannelColumn(
            group = groups.getOrNull(groupIndex),
            selectedIndex = channelIndex,
            focused = focusChannelColumn,
            playingChannelId = playingChannelId,
            nowTitles = nowTitles,
            favorites = favorites,
            onClick = onChannelClick,
            modifier = Modifier.width(340.dp).fillMaxHeight(),
        )
        if (showEpg) {
            Spacer(Modifier.width(10.dp))
            EpgColumn(
                title = epgTitle,
                programs = epgPrograms,
                status = epgStatus,
                focused = focusEpgColumn,
                cursor = epgCursor,
                onProgramClick = onEpgClick,
                modifier = Modifier.width(400.dp).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun GroupColumn(
    groups: List<ChannelGroup>,
    selectedIndex: Int,
    focused: Boolean,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    // 瞬时滚动：animateScrollToItem 会在每次按键后跑一段动画，
    // 机顶盒 CPU 本来就在跑硬解，动画帧会把按键响应拖成「慢半拍」。
    LaunchedEffect(selectedIndex) {
        state.scrollToItem((selectedIndex - 2).coerceAtLeast(0))
    }
    LazyColumn(state = state, modifier = modifier) {
        itemsIndexed(
            items = groups,
            key = { i, g -> "$i-${g.name}" },
            contentType = { _, _ -> "group" },
        ) { index, g ->
            val selected = index == selectedIndex
            val bg = when {
                selected && focused -> TvColors.ChannelSelected
                selected -> TvColors.GroupSelected
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .clickable { onClick(index) }
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                Text(
                    text = g.name,
                    color = when {
                        selected && focused -> Color.White
                        selected -> TvColors.TextPrimary
                        else -> TvColors.TextSecondary
                    },
                    fontSize = 17.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChannelColumn(
    group: ChannelGroup?,
    selectedIndex: Int,
    focused: Boolean,
    playingChannelId: String,
    nowTitles: Map<String, String>,
    favorites: Set<String>,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val channels = group?.channels.orEmpty()
    val state = rememberLazyListState()
    // 换分组时回到顶部；同一分组内移动光标时瞬时定位，不做动画
    LaunchedEffect(group?.name) { state.scrollToItem(0) }
    LaunchedEffect(selectedIndex) {
        state.scrollToItem((selectedIndex - 3).coerceAtLeast(0))
    }

    if (channels.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text("这个分组没有频道", color = TvColors.TextDim, fontSize = 16.sp)
        }
        return
    }

    LazyColumn(state = state, modifier = modifier) {
        itemsIndexed(
            items = channels,
            // m3u 里频道 id 可能重复，key 必须唯一，否则 LazyColumn 会抛异常
            key = { i, ch -> "$i-${ch.id}" },
            contentType = { _, _ -> "channel" },
        ) { index, ch ->
            val selected = index == selectedIndex
            val playing = ch.id == playingChannelId
            val bg = when {
                selected && focused -> TvColors.ChannelSelected
                selected -> TvColors.GroupSelected
                playing -> TvColors.PanelDeep
                else -> Color.Transparent
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .clickable { onClick(index) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ch.logo.isNotBlank()) {
                    LogoImage(url = ch.logo, fallbackText = ch.name, size = 40.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = ch.name,
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (ch.id in favorites) {
                            Spacer(Modifier.width(6.dp))
                            Text("★", color = TvColors.TagAmber, fontSize = 15.sp)
                        }
                        if (ch.streams.size > 1) {
                            Spacer(Modifier.width(6.dp))
                            Text("${ch.streams.size}线路", color = TvColors.TextDim, fontSize = 13.sp)
                        }
                    }
                    val now = nowTitles[ch.id].orEmpty()
                    if (now.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = now,
                            color = if (selected) Color.White else TvColors.TextSecondary,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (playing) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(TvColors.TagAmber)
                    )
                }
            }
        }
    }
}
