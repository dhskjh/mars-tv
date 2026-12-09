package io.wren.ministream.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 配色。取自 VSTV 实机截图：深色半透明浮层盖在播放画面上，
 * 分组选中是中性灰，频道选中是饱和蓝，编码标签用琥珀色描边。
 */
object TvColors {
    /** 浮层面板底色（半透明，透出后面的播放画面）。 */
    val Panel = Color(0xA614181E)
    /** 浮层内更深一档，用于列表容器。 */
    val PanelDeep = Color(0xBE0E1116)
    /** 分组栏当前选中项。 */
    val GroupSelected = Color(0xCC5A6068)
    /** 频道列表当前选中项。 */
    val ChannelSelected = Color(0xE02B7DE9)
    /** 主文字。 */
    val TextPrimary = Color(0xFFFFFFFF)
    /** 次要文字（节目名、说明）。 */
    val TextSecondary = Color(0xFF9AA4B2)
    /** 更弱的文字（时间戳、禁用项）。 */
    val TextDim = Color(0xFF6B7480)
    /** 编码/画质标签描边与文字。 */
    val TagAmber = Color(0xFFF5A623)
    /** 中性标签底色。 */
    val TagNeutral = Color(0xFF3A414A)
    /** 底部菜单按钮底色。 */
    val MenuButton = Color(0xCC2A3038)
    /** 底部菜单选中项（白底黑字）。 */
    val MenuButtonSelected = Color(0xFFF2F4F7)
    /** 文字阴影，OSD 叠在画面上必须靠它才看得清。 */
    val Shadow = Color(0xB3000000)
    /** 错误提示。 */
    val Error = Color(0xFFFF6B6B)
}

private val DarkColors = darkColorScheme(
    primary = TvColors.ChannelSelected,
    secondary = TvColors.TextSecondary,
    background = Color(0xFF0B0E14),
    surface = Color(0xFF151A23),
    onPrimary = Color.Black,
    onBackground = Color(0xFFE6EAF0),
    onSurface = Color(0xFFE6EAF0),
)

@Composable
fun MiniStreamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
