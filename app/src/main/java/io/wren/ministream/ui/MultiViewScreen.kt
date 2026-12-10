package io.wren.ministream.ui

import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.wren.ministream.player.MultiViewEngine

/**
 * 多画面宫格：1/2/4 格，每格挂一个独立 PlayerView。
 *
 * 焦点格用高亮边框标出；确认键在「当前格」进入选台浮层换台。
 */
@OptIn(UnstableApi::class)
@Composable
fun MultiViewScreen(
    vm: MultiViewEngine,
    focused: Int,
    cellNames: List<String>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cells = vm.allCells()
    if (cells.isEmpty()) return

    // 列数：1 格=1，2 格=2（并排），4 格=2x2
    val columns = if (cells.size == 1) 1 else 2
    val rows = (cells.size + columns - 1) / columns

    Column(
        modifier = modifier.fillMaxSize().background(Color.Black),
        verticalArrangement = Arrangement.Top,
    ) {
        for (r in 0 until rows) {
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.Start,
            ) {
                for (c in 0 until columns) {
                    val index = r * columns + c
                    if (index >= cells.size) {
                        // 空格子（比如 3 格布局不用，但当前只用 1/2/4，不会出现）
                        Box(modifier = Modifier.weight(1f).fillMaxSize().background(Color.Black))
                        continue
                    }
                    val cell = cells[index]
                    val playerView = remember(cell) {
                        PlayerView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            useController = false
                            isFocusable = false
                            isFocusableInTouchMode = false
                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                            setKeepContentOnPlayerReset(true)
                        }
                    }
                    DisposableEffect(cell) {
                        playerView.player = cell.engine.player
                        onDispose { playerView.player = null }
                    }
                    val isFocused = index == focused
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .border(
                                border = BorderStroke(if (isFocused) 3.dp else 1.dp,
                                    if (isFocused) Color(0xFF4FC3F7) else Color(0x33FFFFFF)),
                            )
                            .background(Color.Black),
                    ) {
                        AndroidView(factory = { playerView }, modifier = Modifier.fillMaxSize())
                        // 角标：格子序号 + 当前频道名
                        Text(
                            text = "${index + 1}  ${cellNames.getOrNull(index).orEmpty()}",
                            color = if (isFocused) Color(0xFF4FC3F7) else Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .background(Color(0x99000000)),
                        )
                    }
                }
            }
        }
    }
}
