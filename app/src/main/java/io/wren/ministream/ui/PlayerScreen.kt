package io.wren.ministream.ui

import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.wren.ministream.player.FrameFreezer
import io.wren.ministream.player.PlayerEngine

/** 画面比例选项，值直接对应 AspectRatioFrameLayout 的 RESIZE_MODE_*。 */
enum class AspectMode(val label: String, val value: Int) {
    FIT("适应（保留黑边）", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL("铺满（拉伸）", AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ZOOM("裁切放大", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    FIXED_WIDTH("固定 16:9 宽", AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH),
}

/**
 * 全屏视频表面。
 *
 * 关掉 ExoPlayer 自带控制条：OSD、选台浮层、底部菜单都是自己画的，
 * 两个控制条叠在一起会互相抢按键。
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    engine: PlayerEngine,
    aspect: AspectMode,
    freezer: FrameFreezer,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val playerView = remember {
        PlayerView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            useController = false
            // 关键：别让视频控件抢走方向键焦点，否则换台键会被它吞掉
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            // 换台时不清屏：播放器重置后继续显示上一帧，直到新画面顶上来
            setKeepContentOnPlayerReset(true)
        }
    }

    DisposableEffect(engine) {
        playerView.player = engine.player
        freezer.attach(playerView)
        onDispose {
            freezer.detach()
            playerView.player = null
        }
    }
    DisposableEffect(aspect) {
        playerView.resizeMode = aspect.value
        onDispose { }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(factory = { playerView }, modifier = Modifier.fillMaxSize())
    }
}
