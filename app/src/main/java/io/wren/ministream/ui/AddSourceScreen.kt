package io.wren.ministream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 添加的是直播源还是节目单。 */
enum class AddType(val title: String) {
    PLAYLIST("直播源"),
    EPG("节目单"),
}

/** 本地文件浏览器里的一项。 */
data class DirEntry(val name: String, val path: String, val isDir: Boolean)

/** 添加方式：0 本地文件、1 手机扫码、2 电脑浏览器。 */
private val METHODS = listOf(
    Triple("本地文件", Icons.Filled.List, "从盒子的存储里选 m3u / xml 文件"),
    Triple("手机扫码", Icons.Filled.Phone, "手机扫二维码，在网页里填地址"),
    Triple("电脑添加", Icons.Filled.DateRange, "同一局域网的电脑用浏览器打开地址"),
)

private val Bg = Color(0xFF0C0F13)
private val Rail = Color(0xFF11151B)
private val Card = Color(0xFF1A1F27)
private val CardFocused = Color(0xFF202836)
private val Pill = Color(0xFFF2F4F7)
private val PillIdle = Color(0xFF2A3038)
private val OnPill = Color(0xFF10141A)

/**
 * 「添加直播源 / 添加节目单」全屏页。
 *
 * 焦点同样由 `MainActivity.handleKey` 管：左栏三种方式，右边是当前方式的内容
 * （文件列表 / 二维码 / 网址与步骤）。
 */
@Composable
fun AddSourceScreen(
    type: AddType,
    methodIndex: Int,
    inContent: Boolean,
    pairingUrl: String,
    dirPath: String,
    entries: List<DirEntry>,
    entryIndex: Int,
    hint: String,
    onMethodClick: (Int) -> Unit,
    onEntryClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.background(Bg)) {
        Row(Modifier.fillMaxSize()) {
            // ---------- 左栏 ----------
            Column(
                Modifier
                    .width(240.dp)
                    .fillMaxHeight()
                    .background(Rail)
                    .padding(horizontal = 16.dp, vertical = 28.dp),
            ) {
                Text(
                    text = "添加${type.title}",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "选一种添加方式",
                    color = TvColors.TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
                )
                METHODS.forEachIndexed { i, m ->
                    MethodItem(
                        title = m.first,
                        icon = m.second,
                        selected = i == methodIndex,
                        focused = i == methodIndex && !inContent,
                        onClick = { onMethodClick(i) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                MethodItem(
                    title = "返回设置",
                    icon = Icons.Filled.ArrowBack,
                    selected = false,
                    focused = false,
                    onClick = { onMethodClick(-1) },
                )
            }

            // ---------- 右侧 ----------
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 36.dp, vertical = 28.dp),
            ) {
                val method = METHODS[methodIndex]
                Text(method.first, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = method.third,
                    color = TvColors.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                )

                when (methodIndex) {
                    0 -> LocalFiles(
                        dirPath = dirPath,
                        entries = entries,
                        entryIndex = entryIndex,
                        focused = inContent,
                        hint = hint,
                        onClick = onEntryClick,
                    )
                    1 -> PhoneScan(pairingUrl = pairingUrl)
                    else -> PcAdd(pairingUrl = pairingUrl)
                }
            }
        }
    }
}

@Composable
private fun LocalFiles(
    dirPath: String,
    entries: List<DirEntry>,
    entryIndex: Int,
    focused: Boolean,
    hint: String,
    onClick: (Int) -> Unit,
) {
    Text(
        text = if (dirPath.isBlank()) "选择起始目录" else dirPath,
        color = TvColors.TextDim,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 10.dp),
    )
    if (entries.isEmpty()) {
        Text(
            text = hint.ifBlank { "这里没有可用文件" },
            color = TvColors.TextSecondary,
            fontSize = 14.sp,
        )
    }
    entries.forEachIndexed { i, e ->
        val isFocused = focused && i == entryIndex
        val shape = RoundedCornerShape(10.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .clip(shape)
                .background(if (isFocused) CardFocused else Card)
                .border(
                    width = if (isFocused) 2.dp else 0.dp,
                    color = if (isFocused) TvColors.ChannelSelected else Color.Transparent,
                    shape = shape,
                )
                .clickable { onClick(i) }
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (e.isDir) "📁 ${e.name}" else e.name,
                color = if (e.isDir) Color.White else TvColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = if (e.isDir) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (hint.isNotBlank() && entries.isNotEmpty()) {
        Text(hint, color = TvColors.TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
    Spacer(Modifier.height(10.dp))
    Text(
        text = "确认键 打开/选择　左键或返回键 上一级",
        color = TvColors.TextDim,
        fontSize = 12.sp,
    )
}

@Composable
private fun PhoneScan(pairingUrl: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        QrCodeView(text = pairingUrl, modifier = Modifier.size(300.dp))
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text("用手机相机或浏览器扫这个码", color = Color.White, fontSize = 17.sp)
            Spacer(Modifier.height(10.dp))
            Text(
                text = "手机和盒子要在同一个局域网。扫码后会打开一个网页，" +
                    "在里面填名称和地址提交，盒子上会自动添加并切换。",
                color = TvColors.TextSecondary,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(14.dp))
            Text(pairingUrl, color = TvColors.TagAmber, fontSize = 14.sp)
        }
    }
}

@Composable
private fun PcAdd(pairingUrl: String) {
    Text("在电脑浏览器里打开下面这个地址：", color = Color.White, fontSize = 16.sp)
    Spacer(Modifier.height(10.dp))
    Text(pairingUrl, color = TvColors.TagAmber, fontSize = 20.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(18.dp))
    listOf(
        "1. 电脑和盒子连同一个路由器",
        "2. 打开网页后填写「名称」和「地址」",
        "3. 勾选「立即切换」后提交，盒子上会自动添加并播放",
        "4. 不想切换的话，取消勾选即可只保存",
    ).forEach {
        Text(it, color = TvColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
    }
    Spacer(Modifier.height(8.dp))
    Text(
        text = "网页里还能直接粘贴整份播放列表文本、导出当前配置。",
        color = TvColors.TextDim,
        fontSize = 12.sp,
    )
}

@Composable
private fun MethodItem(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    focused: Boolean,
    onClick: () -> Unit,
) {
    val bg = when {
        focused -> Pill
        selected -> PillIdle
        else -> Color.Transparent
    }
    val fg = when {
        focused -> OnPill
        selected -> Color.White
        else -> TvColors.TextSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            color = fg,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}
