package io.wren.ministream.player

import android.content.Context
import android.util.Log
import androidx.media3.common.util.UnstableApi
import io.wren.ministream.model.AppSettings

/**
 * 多画面（宫格）播放器管理：最多 4 个独立的 [PlayerEngine] 实例。
 *
 * 每个格子用一个完整的 PlayerEngine，直接复用组播 / FCC / 软解 / 起播指标那套逻辑，
 * 各格子的 ExoPlayer、socket、解码器完全独立，互不抢状态。
 * 代价是 4 路同时解码对机顶盒 CPU/解码器有压力，所以布局默认可由用户在设置里调，
 * 这里只按布局创建需要的格子数，不做无谓的空播放。
 */
@UnstableApi
class MultiViewEngine(
    private val context: Context,
    private val settings: AppSettings,
) {
    /** 一个画面格子。 */
    inner class Cell(val index: Int) {
        val engine: PlayerEngine = PlayerEngine(context, settings)
        @Volatile var url: String = ""
    }

    private val cells = mutableListOf<Cell>()

    /** 当前布局的格子数：1 / 2 / 4。 */
    var count: Int = 0
        private set

    fun get(index: Int): Cell? = cells.getOrNull(index)

    fun allCells(): List<Cell> = cells.toList()

    /** 按格子数重建播放器：数量变化时才真正创建/释放，避免频繁切台重建。 */
    fun setCount(desired: Int) {
        val target = desired.coerceIn(1, MAX)
        if (count == target) return
        // 多出来的格子释放掉
        while (cells.size > target) {
            cells.removeAt(cells.lastIndex).engine.release()
        }
        // 不足的补上
        while (cells.size < target) {
            cells += Cell(cells.size)
        }
        count = target
        Log.i(TAG, "多画面布局调整为 $target 宫格")
    }

    /** 让第 index 格播放指定流。 */
    fun play(index: Int, url: String, cfg: PlayConfig = PlayConfig()) {
        val cell = cells.getOrNull(index) ?: return
        if (url.isBlank()) {
            cell.engine.stop()
            cell.url = ""
            return
        }
        cell.url = url
        cell.engine.play(url, cfg)
    }

    /** 暂停/继续全部格子。 */
    fun setPlayWhenReady(value: Boolean) {
        cells.forEach { it.engine.player.playWhenReady = value }
    }

    fun release() {
        cells.forEach { it.engine.release() }
        cells.clear()
        count = 0
        Log.i(TAG, "多画面引擎已释放")
    }

    private companion object {
        const val TAG = "MARSMultiView"
        const val MAX = 4
    }
}
