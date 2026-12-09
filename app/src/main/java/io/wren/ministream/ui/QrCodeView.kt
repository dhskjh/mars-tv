package io.wren.ministream.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.wren.ministream.data.QrEncoder

/** 把一段文本画成二维码。内容超长（>213 字节）时显示提示而不是崩溃。 */
@Composable
fun QrCodeView(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { runCatching { QrEncoder.encode(text) }.getOrNull() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        val m = matrix
        if (m == null) {
            Text("内容太长，无法生成二维码", color = Color.Black, fontSize = 13.sp)
        } else {
            val n = m.size
            val quiet = 4
            Canvas(Modifier.size(300.dp)) {
                val total = n + quiet * 2
                val cell = size.minDimension / total
                val offset = (size.minDimension - cell * total) / 2f
                for (r in 0 until n) {
                    for (c in 0 until n) {
                        if (m[r][c]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(offset + (c + quiet) * cell, offset + (r + quiet) * cell),
                                size = Size(cell, cell),
                            )
                        }
                    }
                }
            }
        }
    }
}
