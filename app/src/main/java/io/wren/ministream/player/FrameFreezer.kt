package io.wren.ministream.player

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.ui.PlayerView
import kotlin.math.max
import kotlin.math.min

/**
 * 换台保帧：切台前把当前画面定格，新频道首帧渲染出来再撤掉，中间不黑屏。
 *
 * 做法借鉴 TiviMini（静态逆向 `io.tivimini` 的 `smali/m0.smali` + `smali/dc0.smali` 确认）：
 * 它在换台时用 `PixelCopy.request(SurfaceView, Bitmap, listener, Handler)` 把视频表面
 * 抓成一张 ARGB_8888 Bitmap 盖住画面，选项文案是「换台保留上一画面：新画面出现前定格上一台」。
 * 这里照同一思路实现，并额外配合 [PlayerView.setKeepContentOnPlayerReset]，双保险：
 * 抓帧失败或系统低于 Android 8 时，至少不会因为 shutter 关闭而闪一下黑。
 *
 * **4K 频道的坑**：机顶盒上 4K HEVC 的视频缓冲尺寸（3840x2160）和 SurfaceView 视图尺寸
 * （1920x1080）不一致，按视图尺寸抓会拿到一张黑帧（result 仍是 SUCCESS）。
 * 所以第一次抓不到有效画面时，会按 [android.view.SurfaceHolder.getSurfaceFrame] 的缓冲原尺寸
 * 再抓一次，抓到后自己缩回视图尺寸。
 *
 * 覆盖层直接挂在 SurfaceView 的父容器里并复用它的 LayoutParams，
 * 这样定格画面和视频画面的位置、比例完全一致，不会因为换台后视频尺寸变化而错位。
 */
class FrameFreezer {

    private val handler = Handler(Looper.getMainLooper())
    private var surfaceView: SurfaceView? = null
    private var overlay: ImageView? = null

    /** 每次抓帧 / 撤帧都换号，回调回来时号对不上就说明已经过期，直接丢弃。 */
    private var token = 0

    /** 上一次成功抓到的画面 + 抓到的时间：这次抓帧失败时拿它兜底，总比黑屏强。 */
    private var lastBitmap: Bitmap? = null
    private var lastBitmapAt = 0L

    /** 当前是否正盖着定格画面。 */
    val isFrozen: Boolean get() = overlay?.visibility == View.VISIBLE

    /** 绑定到播放控件；视频表面不是 SurfaceView 时静默降级。 */
    fun attach(playerView: PlayerView) {
        val sv = playerView.videoSurfaceView as? SurfaceView
        if (sv == null) {
            Log.w(TAG, "视频表面不是 SurfaceView，保帧只保留内容不清屏")
            return
        }
        val parent = sv.parent as? ViewGroup
        if (parent == null) {
            Log.w(TAG, "找不到视频表面的父容器，保帧降级")
            return
        }
        surfaceView = sv
        if (overlay?.parent === parent) return

        val lp = sv.layoutParams
        val copy: ViewGroup.LayoutParams = when (lp) {
            is FrameLayout.LayoutParams -> FrameLayout.LayoutParams(lp.width, lp.height).apply {
                gravity = lp.gravity
                setMargins(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
            }
            is ViewGroup.LayoutParams -> ViewGroup.LayoutParams(lp.width, lp.height)
            else -> ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val iv = ImageView(playerView.context).apply {
            layoutParams = copy
            // SurfaceView 本身就是把缓冲铺满自己的范围，这里同样铺满即可完全重合
            scaleType = ImageView.ScaleType.FIT_XY
            isFocusable = false
            isFocusableInTouchMode = false
            visibility = View.GONE
        }
        parent.addView(iv)
        overlay = iv
    }

    fun detach() {
        release()
        overlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlay = null
        surfaceView = null
        lastBitmap = null
    }

    /**
     * 切台前调用：抓当前画面盖上去，抓完再回调 [onReady] 去切流。
     *
     * 抓帧必须赶在切流之前完成：PixelCopy 是异步的，如果先切流再抓，
     * 拿到的往往是解码器重置后的黑底。所以这里等回调（通常一两帧），
     * 并且带超时兜底，绝不会把换台卡住。
     */
    fun freeze(onReady: () -> Unit = {}) {
        val sv = surfaceView
        if (sv == null || overlay == null ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            !sv.holder.surface.isValid
        ) {
            onReady()
            return
        }

        val w = sv.width
        val h = sv.height
        if (w <= 0 || h <= 0) {
            onReady()
            return
        }

        // 1080p 的 ARGB_8888 约 8MB，按最长边封顶，避免占内存
        val scale = min(1f, MAX_EDGE / max(w, h).toFloat())
        val bw = max(1, (w * scale).toInt())
        val bh = max(1, (h * scale).toInt())

        val mine = ++token
        var fired = false
        val done = {
            if (!fired) {
                fired = true
                onReady()
            }
        }
        // 兜底：抓帧迟迟不回来也不能卡住换台
        handler.postDelayed(done, CAPTURE_TIMEOUT_MS)

        // 第一抓：按视图尺寸。1080p 频道到这里就结束了。
        request(sv, bw, bh) { bmp, result ->
            if (mine != token) {
                bmp?.recycle()
                done()
                return@request
            }
            if (bmp != null && !isDark(bmp)) {
                commit(bmp, "视图尺寸")
                done()
                return@request
            }
            val firstBright = bmp?.let { brightness(it) } ?: -1
            bmp?.recycle()

            // 第二抓：4K HEVC 的缓冲尺寸和视图不一致，按缓冲原尺寸再试一次
            val frame = runCatching { sv.holder.surfaceFrame }.getOrNull()
            val fw = frame?.width() ?: 0
            val fh = frame?.height() ?: 0
            Log.w(
                TAG,
                "按视图 ${bw}x$bh 抓帧无效（result=$result 亮度=$firstBright），缓冲尺寸 ${fw}x$fh",
            )
            if (fw <= 0 || fh <= 0 || (fw == bw && fh == bh)) {
                useFallback()
                done()
                return@request
            }
            request(sv, fw, fh) { bmp2, result2 ->
                if (mine != token) {
                    bmp2?.recycle()
                    done()
                    return@request
                }
                if (bmp2 != null && !isDark(bmp2)) {
                    val small = shrink(bmp2, bw, bh)
                    if (small !== bmp2) bmp2.recycle()
                    commit(small, "缓冲原尺寸 ${fw}x$fh")
                } else {
                    Log.w(
                        TAG,
                        "按缓冲 ${fw}x$fh 抓帧也无效（result=$result2 " +
                            "亮度=${bmp2?.let { brightness(it) } ?: -1}）",
                    )
                    bmp2?.recycle()
                    useFallback()
                }
                done()
            }
        }
    }

    /** 新画面已经出来（或播放已停）：撤掉定格。 */
    fun release() {
        token++
        hide()
    }

    /**
     * 新台首帧已渲染后调用：稍等一下再撤。
     *
     * 首帧回调只代表解码器已经把帧交给 Surface，真正上屏还要等一次合成；
     * 立刻撤掉定格画面有可能和合成抢在同一帧，闪一下黑。
     */
    fun releaseSoon(delayMs: Long = RELEASE_DELAY_MS) {
        val mine = ++token
        handler.postDelayed({ if (mine == token) hide() }, delayMs)
    }

    private fun hide() {
        overlay?.let {
            it.visibility = View.GONE
            it.setImageDrawable(null)
        }
        Log.i(TAG, "撤掉定格")
    }

    private fun show(bmp: Bitmap) {
        overlay?.let {
            it.setImageBitmap(bmp)
            it.visibility = View.VISIBLE
            it.bringToFront()
        }
        Log.i(TAG, "定格上屏 ${bmp.width}x${bmp.height}")
    }

    /** 抓帧成功：记下来当兜底，并盖到画面上。 */
    private fun commit(bmp: Bitmap, source: String) {
        lastBitmap = bmp
        lastBitmapAt = SystemClock.elapsedRealtime()
        show(bmp)
        Log.i(TAG, "已定格上一画面 ${bmp.width}x${bmp.height}（$source）")
    }

    /**
     * 抓不到有效画面时的兜底。
     *
     * 只用「刚抓不久」的画面：连按换台时表面已经被清黑，用上一台画面顶一下比黑屏强；
     * 但如果那是好几个台之前的旧图，宁可不盖——拿旧画面冒充当前台比黑屏更误导人。
     */
    private fun useFallback() {
        val fb = lastBitmap
        val age = SystemClock.elapsedRealtime() - lastBitmapAt
        if (fb != null && age in 0..FRESH_WINDOW_MS) {
            show(fb)
            Log.w(TAG, "沿用 ${age}ms 前抓到的画面")
        } else {
            Log.w(TAG, "没有可用的定格画面（${if (fb == null) "从未抓到" else "旧图已过期"}），保持播放器内容")
        }
    }

    /**
     * 发一次 PixelCopy。回调里给的是「成功且非空」的位图，失败时已经把位图回收掉。
     * 回调在主线程。
     */
    private fun request(sv: SurfaceView, w: Int, h: Int, cb: (Bitmap?, Int) -> Unit) {
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            Log.w(TAG, "创建 ${w}x$h 定格位图失败", t)
            cb(null, -1)
            return
        }
        try {
            PixelCopy.request(sv, bmp, { result ->
                if (result == PixelCopy.SUCCESS) {
                    cb(bmp, result)
                } else {
                    bmp.recycle()
                    cb(null, result)
                }
            }, handler)
        } catch (t: Throwable) {
            Log.w(TAG, "PixelCopy 异常", t)
            bmp.recycle()
            cb(null, -1)
        }
    }

    /** 把位图缩到目标尺寸；已经是目标尺寸就原样返回。 */
    private fun shrink(src: Bitmap, w: Int, h: Int): Bitmap = try {
        if (src.width == w && src.height == h) src
        else Bitmap.createScaledBitmap(src, w, h, true)
    } catch (t: Throwable) {
        Log.w(TAG, "缩放定格位图失败", t)
        src
    }

    private fun isDark(bmp: Bitmap): Boolean = brightness(bmp) < DARK_THRESHOLD

    /** 粗略亮度（0~255）：抽样 16×9 个点，够判断是不是黑帧。 */
    private fun brightness(bmp: Bitmap): Int {
        var sum = 0L
        var n = 0
        val stepX = max(1, bmp.width / 16)
        val stepY = max(1, bmp.height / 9)
        var y = stepY / 2
        while (y < bmp.height) {
            var x = stepX / 2
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                sum += (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
                n += 3
                x += stepX
            }
            y += stepY
        }
        return if (n == 0) 0 else (sum / n).toInt()
    }

    private companion object {
        const val TAG = "MiniStreamFreeze"

        /** 定格位图最长边上限，够用又不至于吃掉太多内存。 */
        const val MAX_EDGE = 1920f

        /** 首帧渲染后延迟撤帧的时长，留给 SurfaceFlinger 完成合成。 */
        const val RELEASE_DELAY_MS = 140L

        /** 抽样平均亮度低于它就算黑帧。 */
        const val DARK_THRESHOLD = 12

        /** 抓帧最多等这么久（两抓合计），超时直接放行换台。 */
        const val CAPTURE_TIMEOUT_MS = 260L

        /** 兜底画面超过这么久就认为是旧台画面，不再拿来顶。 */
        const val FRESH_WINDOW_MS = 4000L
    }
}
