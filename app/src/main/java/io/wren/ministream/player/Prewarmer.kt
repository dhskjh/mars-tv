package io.wren.ministream.player

import android.util.Log
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 预连接（预热）：提前为「下一个很可能被切到的频道」入组收包，把含关键帧的前几包缓存起来。
 *
 * 这是不依赖 FCC 时最有效的起播加速手段：正常切台要等 IGMP 入组 + 组播里那个可能很远的关键帧；
 * 预热把这两段等待挪到了用户还在看当前频道的时候，切台时直接拿缓存喂解码器，等于「按下即连」。
 *
 * 代价是占用一份码流带宽（1080p 约 9 Mbps），所以只预热一个频道，且收够关键帧就停。
 * 预热失败绝不影响正常播放——[take] 拿不到缓存时播放链路照常自己入组。
 */
class Prewarmer(
    private val lockManager: MulticastLockManager,
    private val metrics: StartMetrics,
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var socket: MulticastSocket? = null

    private val pendingLock = Any()
    @Volatile private var pendingUrl: String? = null

    @Volatile private var targetUrl: String? = null
    @Volatile private var packets: MutableList<ByteArray>? = null
    @Volatile private var ready = false

    /**
     * 延后预热。
     *
     * 切台时播放链路是在 ExoPlayer 的加载线程里 open() → take() 取缓存的，
     * 而调用方往往在 play() 之后同步调用 prewarm(下一个频道)——那一刻缓存还没被取走，
     * start() 会直接把它清掉，实测表现为「预热完成但一次都没命中」。
     * 所以这里先等缓存被取走（或超时）再开始预热下一个。
     */
    fun startDeferred(url: String, waitMs: Long = 2500L) {
        if (url.isBlank() || !MulticastParser.isMulticast(url)) return
        if (!ready && !running.get()) {
            start(url)
            return
        }
        synchronized(pendingLock) { pendingUrl = url }
        Thread({
            val deadline = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < deadline) {
                if (!running.get() && !ready) break      // 缓存已被取走
                runCatching { Thread.sleep(40) }
            }
            val p = synchronized(pendingLock) { pendingUrl }
            if (p == url) {
                synchronized(pendingLock) { pendingUrl = null }
                start(url)
            }
        }, "MiniStreamPrewarmWait").apply {
            isDaemon = true
            start()
        }
    }

    /** 预热指定地址；已在预热别的地址时会先停掉。 */
    fun start(url: String) {
        if (url.isBlank() || !MulticastParser.isMulticast(url)) return
        if (url == targetUrl && (running.get() || ready)) return
        stop()
        val ep = MulticastParser.parse(url) ?: return
        targetUrl = url
        packets = mutableListOf()
        ready = false
        running.set(true)

        thread = Thread({
            val scanner = TsKeyframeScanner()
            val buf = ByteArray(65536)
            val collected = mutableListOf<ByteArray>()
            var gotKeyframe = false
            try {
                lockManager.acquire()
                val s = MulticastSocketFactory.join(ep).apply { soTimeout = POLL_MS }
                socket = s
                val deadline = System.currentTimeMillis() + MAX_DURATION_MS
                val packet = DatagramPacket(buf, buf.size)
                while (running.get() && System.currentTimeMillis() < deadline) {
                    try {
                        s.receive(packet)
                    } catch (e: java.net.SocketTimeoutException) {
                        continue
                    } catch (e: java.io.IOException) {
                        break
                    }
                    val n = packet.length
                    if (n < 188) continue
                    val copy = buf.copyOfRange(0, n)
                    collected.add(copy)
                    // 扫关键帧：原始载荷里剥掉 RTP 头再扫，与正式播放链路一致
                    val strip = rtpHeaderLength(copy, n)
                    if (scanner.feed(copy, strip, n - strip)) {
                        gotKeyframe = true
                        break
                    }
                    if (collected.size >= MAX_PACKETS) break
                }
                if (collected.isNotEmpty()) {
                    packets = collected
                    ready = true
                    Log.i(TAG, "预热完成 $url：${collected.size} 包，关键帧=$gotKeyframe")
                }
            } catch (e: Exception) {
                Log.w(TAG, "预热失败 $url：${e.message}")
            } finally {
                runCatching { socket?.leaveGroup(InetAddress.getByName(ep.host)) }
                runCatching { socket?.close() }
                socket = null
                running.set(false)
            }
        }, "MiniStreamPrewarm").apply {
            isDaemon = true
            start()
        }
    }

    /** 取走预热缓存；地址不匹配或还没收够都返回 null。 */
    fun take(url: String): List<ByteArray>? {
        if (!ready || url != targetUrl) return null
        val p = packets ?: return null
        packets = null
        ready = false
        targetUrl = null
        return p
    }

    fun stop() {
        synchronized(pendingLock) { pendingUrl = null }
        running.set(false)
        thread?.let { runCatching { it.join(300) } }
        thread = null
        runCatching { socket?.close() }
        socket = null
        packets = null
        ready = false
        targetUrl = null
    }

    /** 与 MulticastDataSource 相同的 RTP 头长度判定。 */
    private fun rtpHeaderLength(buf: ByteArray, len: Int): Int {
        val b0 = buf[0].toInt() and 0xFF
        if (b0 == 0x47) return 0
        if (((b0 shr 6) and 0x03) != 2) return 0
        var h = 12 + 4 * (b0 and 0x0F)
        if ((b0 and 0x10) != 0 && len >= h + 4) {
            val extWords = ((buf[h + 2].toInt() and 0xFF) shl 8) or (buf[h + 3].toInt() and 0xFF)
            h += 4 + 4 * extWords
        }
        return if (h in 12 until len) h else 0
    }

    companion object {
        private const val TAG = "MiniStreamPrewarm"
        private const val POLL_MS = 200
        private const val MAX_DURATION_MS = 4000L
        private const val MAX_PACKETS = 1500
    }
}
