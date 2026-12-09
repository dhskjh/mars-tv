package io.wren.ministream.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import io.wren.ministream.model.AppSettings
import io.wren.ministream.model.DecodeMode

/** 按 URI 分发：udp:// 组播走 MulticastDataSource，其余走 HTTP/本地。 */
@UnstableApi
private class RoutingDataSource(
    private val http: DataSource.Factory,
    private val lockManager: MulticastLockManager,
    private val metrics: StartMetrics,
    private val prewarmer: Prewarmer?,
    private val configProvider: () -> PlayConfig,
    private val onBytes: (Int) -> Unit,
) : BaseDataSource(false) {
    private var selected: DataSource? = null

    override fun open(dataSpec: DataSpec): Long {
        val isMulticast = MulticastParser.isMulticast(dataSpec.uri.toString())
        // 每次新建实例：MulticastDataSource 持有 socket/endpoint 状态，共享会互相覆盖
        val ds = if (isMulticast) {
            MulticastDataSource(lockManager, metrics, configProvider().fcc, prewarmer)
        } else {
            http.createDataSource()
        }
        selected = ds
        transferStarted(dataSpec)
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        val ds = selected ?: throw java.io.IOException("not opened")
        val n = ds.read(buffer, offset, readLength)
        if (n > 0) {
            bytesTransferred(n)
            onBytes(n)
        }
        return n
    }

    override fun getUri(): Uri? = selected?.uri

    override fun close() {
        selected?.close()
        selected = null
        transferEnded()
    }
}

/** 一次播放请求的附加配置。 */
data class PlayConfig(
    val fcc: String = "",
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 渲染器工厂：按「解码方式」挂解码器选择器，并在 MediaCodec 音频渲染器之后追加 FFmpeg 软解音频渲染器。
 *
 * 广电组播的音频轨多为 MPEG-1 Layer II（Media3 报 audio/mpeg-L2），
 * Android 的 MediaCodec 没有这个解码器，不加软解就一直无声。
 * 顺序放在 MediaCodec 之后，AAC 这类有硬解的仍然走硬解。
 */
@UnstableApi
private class MiniStreamRenderersFactory(
    context: Context,
    private val mode: DecodeMode,
    private val selector: ModeCodecSelector,
) : DefaultRenderersFactory(context) {

    init {
        // 关键：解码器选择设在 RenderersFactory 上，而不是 ExoPlayer.Builder
        setMediaCodecSelector(selector)
        // 只有「自动」允许硬解起不来时往后回落软解；系统硬解 / 软解都锁死在自己那一类
        setEnableDecoderFallback(mode == DecodeMode.AUTO)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out,
        )
        if (FfmpegLibrary.isAvailable()) {
            out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            Log.i("MiniStreamPlayer", "FFmpeg 软解音频已启用：${FfmpegLibrary.getVersion()}")
        } else {
            Log.w("MiniStreamPlayer", "FFmpeg 扩展不可用，MP2 音轨将无声")
        }
    }
}

/**
 * 播放器封装：把「机顶盒硬解优先」「本地组播」「FCC 快速切台」「预连接」接到 ExoPlayer 上，
 * 并把起播耗时拆解成可观测指标。
 */
@UnstableApi
class PlayerEngine(
    context: Context,
    settings: AppSettings,
) {
    val lockManager = MulticastLockManager(context)
    val metrics = StartMetrics()
    val prewarmer = Prewarmer(lockManager, metrics)

    /** 本次播放用的解码方式；播放信息面板要显示。 */
    val decodeMode: DecodeMode = settings.decodeMode

    /** 解码器选择器：记录实际选中的解码器，面板靠它显示「硬解 / 软解」。 */
    private val codecSelector = ModeCodecSelector(settings.decodeMode)

    @Volatile private var config = PlayConfig()

    /** 累计收到的码流字节数，UI 用它算实时网速。 */
    @Volatile var bytesReceived: Long = 0L
    private var lastBytes = 0L
    private var lastSampleAt = 0L

    /** 最近一次采样得到的收包速率（字节/秒）。 */
    @Volatile var bytesPerSecond: Long = 0L

    /**
     * 实测帧率。TS 直播流的 Format 里基本不带 frameRate，
     * 只能靠渲染回调数帧，播放信息面板才有真实帧率可显示。
     */
    @Volatile var measuredFps: Float = 0f
    private var frameCount = 0L
    private var lastFrameCount = 0L

    /** 当前视频轨格式，供播放信息面板显示。 */
    @Volatile var videoFormat: Format? = null
    @Volatile var audioFormat: Format? = null

    /** 视频编码名（H.264 / H.265 / MPEG-2）。 */
    @Volatile var videoCodec: String = ""

    /** 实际选中的解码器组件名。 */
    @Volatile var videoDecoderName: String = ""

    /** 视频是否走硬件解码。 */
    @Volatile var isHardwareDecoded: Boolean = false

    /** 音频由谁解码，供「解码与码流」面板显示。 */
    @Volatile var audioDecoderName: String = ""

    /** 新频道首帧已渲染（主线程）。换台保帧靠它撤掉定格画面。 */
    @Volatile var onFirstFrameRendered: (() -> Unit)? = null

    /** 播放出错（主线程）。定格画面不该一直盖着。 */
    @Volatile var onPlaybackFailed: (() -> Unit)? = null

    private val httpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent(USER_AGENT)
        .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
        .setReadTimeoutMs(READ_TIMEOUT_MS)
        .setAllowCrossProtocolRedirects(true)

    private val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

    private val mediaSourceFactory = DefaultMediaSourceFactory(context)
        .setDataSourceFactory(object : DataSource.Factory {
            override fun createDataSource(): DataSource =
                RoutingDataSource(
                    dataSourceFactory, lockManager, metrics, prewarmer,
                    { config }, { n -> bytesReceived += n }
                )
        })
        // 实时流重试 3 次没意义：线路不通要尽快交给上层自动切线路，
        // 在这里退避等待只会让「换台失败」卡好几秒。改成 1 次快速失败。
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(1))

    val player: ExoPlayer = run {
        // 关键：解码器选择在 RenderersFactory 上设置，而不是 ExoPlayer.Builder
        val renderersFactory = MiniStreamRenderersFactory(context, settings.decodeMode, codecSelector)
        val bufferMs = settings.bufferMs
        // 起播阈值（bufferForPlayback）才是决定「按下到出画」的关键：
        // 之前把它和 minBuffer 一起设成 1500ms，等于强制攒够 1.5 秒数据才开播，
        // 实测首帧被拖到 1 秒以上。组播是实时流，攒缓冲没有意义，降到 150ms。
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufferMs.coerceIn(500, 10000),
                (bufferMs * 5).coerceIn(5000, 30000),
                START_BUFFER_MS,
                REBUFFER_START_MS,
            )
            .build()

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .build()
            .apply { playWhenReady = true }
    }

    /**
     * 监听器单独挂：写在 `val player` 的初始化器里时，Kotlin 会把对同类属性的赋值
     * 解析成对捕获的合成 val 赋值，报 "'val' cannot be reassigned"。
     */
    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            var v: Format? = null
            var a: Format? = null
            tracks.groups.forEach { g ->
                val formats = (0 until g.length).map {
                    val f = g.getTrackFormat(it)
                    "${f.sampleMimeType ?: "?"}(${f.codecs ?: "-"}/${f.width}x${f.height})"
                }
                Log.i(TAG, "轨道 type=${g.type} supported=${g.isSupported} ${formats.joinToString()}")
                if (g.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && g.isSupported) {
                    v = g.getTrackFormat(0)
                }
                if (g.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && g.isSupported) {
                    a = g.getTrackFormat(0)
                }
            }
            videoFormat = v
            audioFormat = a
            videoCodec = v?.let { codecNameOf(it) }.orEmpty()
            audioDecoderName = audioRendererNameOf(a)
            isHardwareDecoded = codecSelector.lastVideoSelectionHardware
            videoDecoderName = codecSelector.lastVideoDecoderName
            metrics.markDecoderReady()
        }

        override fun onRenderedFirstFrame() {
            metrics.markFirstFrame()
            Log.i(TAG, "首帧已渲染：${metrics.summary()}")
            onFirstFrameRendered?.invoke()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "播放错误 ${error.errorCodeName}: ${error.message}", error)
            onPlaybackFailed?.invoke()
        }

        override fun onPlaybackStateChanged(state: Int) {
            Log.i(TAG, "播放状态=$state")
        }
    }

    private val sampler = Handler(Looper.getMainLooper())
    private val sampleTask = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val elapsed = now - lastSampleAt
            if (elapsed > 0 && lastSampleAt != 0L) {
                bytesPerSecond = ((bytesReceived - lastBytes) * 1000L / elapsed).coerceAtLeast(0L)
                val frames = frameCount
                measuredFps = ((frames - lastFrameCount) * 1000f / elapsed).coerceAtLeast(0f)
                lastFrameCount = frames
            }
            lastBytes = bytesReceived
            lastSampleAt = now
            sampler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    init {
        player.addListener(listener)
        player.setVideoFrameMetadataListener { _, _, _, _ -> frameCount++ }
        sampler.postDelayed(sampleTask, SAMPLE_INTERVAL_MS)
    }

    /**
     * 切台。调用前先 [metrics.markRequested]，这样各项耗时才有基准。
     */
    fun play(url: String, cfg: PlayConfig = PlayConfig()) {
        if (url.isBlank()) return
        config = cfg
        httpFactory.setDefaultRequestProperties(cfg.headers.ifEmpty { mapOf("User-Agent" to USER_AGENT) })
        metrics.markRequested()

        // UDP 组播没有文件后缀，ExoPlayer 的 sniff 可能猜错容器；
        // 组播流基本都是 MPEG-TS，显式声明 MIME 让它直接用 TsExtractor。
        val isMulticast = MulticastParser.isMulticast(url)
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (isMulticast) setMimeType(MimeTypes.VIDEO_MP2T) }
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
    }

    /** 预连接下一个频道；失败不影响播放。 */
    fun prewarm(url: String?) {
        if (url.isNullOrBlank()) {
            prewarmer.stop()
            return
        }
        prewarmer.startDeferred(url)
    }

    /** 编码名，供播放信息面板显示。 */
    private fun codecNameOf(f: Format): String {
        val mime = f.sampleMimeType.orEmpty()
        return when {
            mime.contains("avc") -> "H.264"
            mime.contains("hevc") -> "H.265"
            mime.contains("mpeg2") -> "MPEG-2"
            else -> mime.substringAfter('/')
        }
    }

    /** 音频由哪个渲染器负责，用于在面板里确认软解是否真的生效。 */
    private fun audioRendererNameOf(f: Format?): String {
        val mime = f?.sampleMimeType ?: return ""
        return when (mime) {
            MimeTypes.AUDIO_MPEG_L1, MimeTypes.AUDIO_MPEG_L2 ->
                if (FfmpegLibrary.isAvailable()) "FFmpeg 软解" else "无解码器"
            else -> "MediaCodec"
        }
    }

    fun stop() {
        player.stop()
        prewarmer.stop()
        lockManager.release()
        onPlaybackFailed?.invoke()
    }

    fun release() {
        sampler.removeCallbacks(sampleTask)
        prewarmer.stop()
        player.release()
        lockManager.release()
    }

    companion object {
        private const val TAG = "MiniStreamPlayer"
        private const val CONNECT_TIMEOUT_MS = 8000
        private const val READ_TIMEOUT_MS = 8000
        private const val USER_AGENT = "okhttp/4.12.0"
        private const val SAMPLE_INTERVAL_MS = 1000L

        /** 起播所需的缓冲时长：实时组播流越小越快，150ms 足够喂饱解码器。 */
        private const val START_BUFFER_MS = 150

        /** 卡顿后恢复播放所需的缓冲。 */
        private const val REBUFFER_START_MS = 400
    }
}
