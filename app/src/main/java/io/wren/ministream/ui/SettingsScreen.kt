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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 设置页的左栏菜单。顺序即显示顺序。 */
enum class SettingsCategory(val title: String, val subtitle: String) {
    SOURCES("直播源", "播放列表地址与重新加载"),
    EPG("节目单", "节目预告的数据来源与状态"),
    PLAYBACK("播放", "解码、缓冲与换台体验"),
    MENU("菜单", "原来主菜单里的功能入口"),
    NETWORK("网络与配对", "快速切台服务器与手机配对"),
    ADVANCED("高级", "请求头、缓存与重置"),
    EXTRA("扩展功能", "开机自启、画中画、多画面"),
    ABOUT("关于", "版本与已知限制"),
}

/** 需要用键盘输入的设置项。 */
enum class SettingsField { PLAYLIST_URL, EPG_URL, FCC, PAIRING_PORT, PAIRING_TOKEN, HEADERS, BACKUP_DIR }

/** 右侧内容区的一行。 */
sealed class SettingsRow {
    abstract val title: String
    abstract val desc: String

    /** 只读信息，右侧显示 value。 */
    data class Info(
        override val title: String,
        override val desc: String,
        val value: String,
    ) : SettingsRow()

    /** 开关，确认键切换。 */
    data class Toggle(
        override val title: String,
        override val desc: String,
        val checked: Boolean,
        val onToggle: (Boolean) -> Unit,
    ) : SettingsRow()

    /** 多选一，确认键在候选值里循环。 */
    data class Choice(
        override val title: String,
        override val desc: String,
        val value: String,
        val onCycle: () -> Unit,
    ) : SettingsRow()

    /** 文本，确认键进入编辑。 */
    data class Text(
        override val title: String,
        override val desc: String,
        val value: String,
        val field: SettingsField,
        val multiline: Boolean = false,
        val numeric: Boolean = false,
    ) : SettingsRow()

    /** 动作，确认键执行。 */
    data class Action(
        override val title: String,
        override val desc: String,
        val value: String = "",
        val onRun: () -> Unit,
    ) : SettingsRow()

    /**
     * 已保存的直播源 / 节目单列表里的一条。
     *
     * 确认键 = 切换到这一条；行尾带「删除」键（右键把焦点移过去，再按确认键删除）。
     */
    data class SourceItem(
        override val title: String,
        override val desc: String,
        /** 是否正在使用（正在播放的源 / 正在用的节目单）。 */
        val active: Boolean,
        val onUse: () -> Unit,
        val onDelete: () -> Unit,
    ) : SettingsRow()
}

private val Bg = Color(0xFF0C0F13)
private val Rail = Color(0xFF11151B)
private val Card = Color(0xFF1A1F27)
private val CardFocused = Color(0xFF202836)
private val Pill = Color(0xFFF2F4F7)
private val PillIdle = Color(0xFF2A3038)
private val OnPill = Color(0xFF10141A)

private val SettingsCategory.icon: ImageVector
    get() = when (this) {
        SettingsCategory.SOURCES -> Icons.Filled.List
        SettingsCategory.EPG -> Icons.Filled.DateRange
        SettingsCategory.PLAYBACK -> Icons.Filled.PlayArrow
        SettingsCategory.MENU -> Icons.Filled.Menu
        SettingsCategory.NETWORK -> Icons.Filled.Phone
        SettingsCategory.ADVANCED -> Icons.Filled.Build
        SettingsCategory.EXTRA -> Icons.Filled.PlayArrow
        SettingsCategory.ABOUT -> Icons.Filled.Info
    }

/**
 * 全屏设置页：左栏菜单 + 右侧内容。
 *
 * 焦点不走 Compose 焦点系统，而是由 Activity 统一拦键（`MainActivity.handleKey`），
 * 否则视频控件会抢方向键。这里只负责把「当前栏目 / 当前行 / 是否在内容区」画出来。
 * 只有文本编辑态需要真正的输入焦点，交给 [EditDialog] 里的输入框。
 */
@Composable
fun SettingsScreen(
    categoryIndex: Int,
    inContent: Boolean,
    rows: List<SettingsRow>,
    rowIndex: Int,
    editing: Boolean,
    editTitle: String,
    editValue: String,
    editMultiline: Boolean,
    editNumeric: Boolean,
    onEditChange: (String) -> Unit,
    onEditCommit: () -> Unit,
    onCategoryClick: (Int) -> Unit,
    onRowClick: (Int) -> Unit,
    version: String,
    modifier: Modifier = Modifier,
    appName: String = "MARS TV",
    /** 焦点是否落在当前行的「删除」键上。 */
    deleteFocused: Boolean = false,
    onDeleteClick: () -> Unit = {},
) {
    val cats = SettingsCategory.entries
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
                Text("设置", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "$appName $version",
                    color = TvColors.TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
                )
                cats.forEachIndexed { i, c ->
                    MenuItem(
                        title = c.title,
                        icon = c.icon,
                        selected = i == categoryIndex,
                        focused = i == categoryIndex && !inContent,
                        onClick = { onCategoryClick(i) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                MenuItem(
                    title = "返回直播",
                    icon = Icons.Filled.ArrowBack,
                    selected = categoryIndex == cats.size,
                    focused = categoryIndex == cats.size && !inContent,
                    onClick = { onCategoryClick(cats.size) },
                )
            }

            // ---------- 右侧 ----------
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 36.dp, vertical = 28.dp),
            ) {
                val cat = cats.getOrNull(categoryIndex)
                Text(
                    text = cat?.title ?: "返回直播",
                    color = Color.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = cat?.subtitle ?: "回到播放画面",
                    color = TvColors.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 18.dp),
                )
                // 行数变多后（直播源 / 节目单分组有 7-8 行）必须能滚动，
                // 否则最后几行被挤出屏幕，光标走得到却看不见。
                val listState = rememberLazyListState()
                LaunchedEffect(categoryIndex) { listState.scrollToItem(0) }
                // 瞬时滚动：用 animateScrollToItem 会在每次移动光标后跑一段动画，
                // 连续按遥控时动画排队、互相打断，体感就是「卡顿、跟不上手」。
                LaunchedEffect(rowIndex, inContent, categoryIndex) {
                    if (inContent) listState.scrollToItem((rowIndex - 2).coerceAtLeast(0))
                }
                if (rows.isEmpty()) {
                    Text("按确认键回到播放", color = TvColors.TextDim, fontSize = 14.sp)
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f),
                    ) {
                        itemsIndexed(rows) { i, row ->
                            RowCard(
                                row = row,
                                focused = inContent && i == rowIndex,
                                onClick = { onRowClick(i) },
                                deleteFocused = inContent && i == rowIndex && deleteFocused,
                                onDeleteClick = onDeleteClick,
                            )
                        }
                    }
                }            }
        }

        if (editing) {
            EditDialog(
                title = editTitle,
                value = editValue,
                multiline = editMultiline,
                numeric = editNumeric,
                onChange = onEditChange,
                onCommit = onEditCommit,
            )
        }
    }
}

@Composable
private fun MenuItem(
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

@Composable
private fun RowCard(
    row: SettingsRow,
    focused: Boolean,
    onClick: () -> Unit,
    deleteFocused: Boolean = false,
    onDeleteClick: () -> Unit = {},
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(shape)
            .background(if (focused) CardFocused else Card)
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) TvColors.ChannelSelected else Color.Transparent,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                if (row is SettingsRow.SourceItem && row.active) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "使用中",
                        color = Color(0xFF10141A),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(TvColors.TagAmber)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (row.desc.isNotBlank()) {
                Text(
                    text = row.desc,
                    color = TvColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        when (row) {
            is SettingsRow.Toggle -> Switch(checked = row.checked, onCheckedChange = row.onToggle)
            is SettingsRow.Info -> ValueText(row.value)
            is SettingsRow.Text -> {
                ValueText(row.value.ifBlank { "未设置" })
                Chevron()
            }
            is SettingsRow.Choice -> {
                ValueText(row.value)
                Chevron()
            }
            is SettingsRow.Action -> {
                if (row.value.isNotBlank()) ValueText(row.value)
                Chevron()
            }
            is SettingsRow.SourceItem -> {
                // 行尾的删除键：遥控器上按右键把焦点移过来，再按确认键删除
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (deleteFocused) Color(0xFFE5484D) else PillIdle)
                        .border(
                            width = if (deleteFocused) 2.dp else 0.dp,
                            color = if (deleteFocused) Color.White else Color.Transparent,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .clickable(onClick = onDeleteClick)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "删除",
                        color = if (deleteFocused) Color.White else TvColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = if (deleteFocused) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun ValueText(text: String) {
    Text(
        text = text,
        color = TvColors.TextSecondary,
        fontSize = 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 400.dp),
    )
}

@Composable
private fun Chevron() {
    Icon(
        imageVector = Icons.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = TvColors.TextDim,
        modifier = Modifier.size(20.dp),
    )
}

/**
 * 文本编辑弹窗：进入时自己抢焦点并弹软键盘。
 *
 * 注意：软键盘弹出时，返回键和确认键会**先被输入法吃掉**（第一次返回只是收起键盘）。
 * 所以单行输入把「完成」直接接到保存；多行输入只能先收键盘，再按确认键保存。
 */
@Composable
private fun EditDialog(
    title: String,
    value: String,
    multiline: Boolean,
    numeric: Boolean,
    onChange: (String) -> Unit,
    onCommit: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        runCatching { requester.requestFocus() }
        keyboard?.show()
    }
    // 弹窗关掉时别把软键盘留在屏幕上
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { keyboard?.hide() }
    }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xAA000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(760.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF161B22))
                .padding(28.dp),
        ) {
            Text("编辑 · $title", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                modifier = Modifier.fillMaxWidth().focusRequester(requester),
                singleLine = !multiline,
                maxLines = if (multiline) 6 else 1,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                    imeAction = if (multiline) ImeAction.Default else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onCommit() }),
                textStyle = LocalTextStyle.current.copy(fontSize = 16.sp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (multiline) {
                    "返回键收起键盘，再按确认键保存；再按返回键取消"
                } else {
                    "键盘「完成」直接保存；返回键收起键盘，再按返回键取消"
                },
                color = TvColors.TextDim,
                fontSize = 12.sp,
            )
        }
    }
}
