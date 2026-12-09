package io.wren.ministream.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 台标图片缓存。
 *
 * 运营商台标动辄上百个（http://192.0.2.10:4025/ic001.png 这类），
 * 列表滚动时不能每帧都去拉，所以用 LruCache 存解码后的位图。
 * 加载失败只显示频道名首字，不影响选台。
 */
object LogoCache {
    private val cache = object : LruCache<String, ImageBitmap>(300) {}
    private val failed = HashSet<String>()

    suspend fun load(url: String): ImageBitmap? {
        if (url.isBlank()) return null
        cache.get(url)?.let { return it }
        if (url in failed) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "okhttp/4.12.0")
                }
                try {
                    if (conn.responseCode !in 200..299) {
                        synchronized(failed) { failed.add(url) }
                        return@runCatching null
                    }
                    val bytes = conn.inputStream.readBytes()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        ?.also { cache.put(url, it) }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }
    }
}

/** 台标；加载中或失败时显示频道名首字。 */
@Composable
fun LogoImage(
    url: String,
    fallbackText: String,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, url) {
        value = LogoCache.load(url)
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(TvColors.TagNeutral),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size),
            )
        } else {
            Text(
                text = fallbackText.take(1),
                color = TvColors.TextSecondary,
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
