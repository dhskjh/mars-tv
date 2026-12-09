package io.wren.ministream.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.R

/**
 * 冷启动 / 加载中 / 播放失败时的占位画面。
 *
 * 蓝底白色线框电视（`drawable-nodpi/splash_tv.png`，1920x1080），
 * 画面中央偏下显示「正在加载中」，下面附当前具体状态。
 * 用 weight 定位而不是固定 dp，避免不同分辨率的电视上文字压到电视图案上。
 */
@Composable
fun SplashScreen(hint: String, modifier: Modifier = Modifier) {
    Box(modifier) {
        Image(
            painter = painterResource(R.drawable.splash_tv),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.68f))
            Text(
                text = "正在加载中",
                color = Color.White,
                fontSize = 42.sp,
                fontWeight = FontWeight.Bold,
            )
            if (hint.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = hint,
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.weight(0.32f))
        }
    }
}
