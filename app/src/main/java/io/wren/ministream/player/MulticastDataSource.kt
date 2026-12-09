package io.wren.ministream.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException

/**
 * 通过 UDP 读 IPTV 码流喂给 Media3，支持组播、FCC 快速切台与预连接。
 *
 * 三个现场踩出来的坑，都表现为「能入组、网卡在收包、解码器起得来，但一直黑屏」：
 *
 * 1. **RTP 封装**：运营商组播不是裸 TS，而是 12 字节 RTP 头 + 7×188 字节 TS。
 *    TsExtractor 不认 RTP 头，每 1328 字节错位一次，永远锁不住同步。
 * 2. **数据报被截断**：不能直接往 ExoPlayer 给的读缓冲里收——它有时只给 900 多字节，
 *    1328 字节的数据报会被 DatagramPacket 截断丢弃。这里用内部 64KB 缓冲 + 余量队列。
 * 3. **杂包干扰封装判定**：偶尔会收到 3 字节的杂包，用它判封装会得出「未知」并让整条流错位，
 *    所以只在包长 ≥ 188 时才判定。
 */
@UnstableApi
class MulticastDataSource(
    private val lockManager: MulticastLockManager,
    private val metrics: StartMetrics,
    /** FCC 服务器 "ip:port"；空表示不启用。 */
    private val fccServer: String = "",
    /** 预连接器；null 表示不预热。 */
    private val prewarmer: Prewarmer? = null,
) : BaseDataSource(false) {

    private var socket: MulticastSocket? = null
    private var endpoint: MulticastEndpoint? = null
    private var fcc: FccClient? = null
    private var opened = false

    /** 首包探测出的封装：0=裸 TS，>0=需要先剥掉的字节数（RTP 头）。 */
    private var framingResolved = false
    private var stripBytes = 0
    private var isRtp = false

    /** 单播阶段还没收到组播包。 */
    private var fccUnicastActive = false
    private var fccStartedAt = 0L

    private val scanner = TsKeyframeScanner()

    /**
     * 收包用的私有缓冲。
     *
     * 不能直接往调用方给的 buffer 里收：ExoPlayer 有时只给 900 多字节的读缓冲，
     * 而 IPTV 组播数据报是 1328 字节，DatagramPacket 会把超长部分**截断丢弃**，
     * 每个包都少一截，TS 流永远拼不出完整帧——现象同样是黑屏。
     */
    private val recvBuf = ByteArray(65536)

    /** 已处理好的 TS 载荷队列；read 每次从队首交付。 */
    private val queue = ArrayDeque<ByteArray>()
    private var chunkPos = 0

    override fun open(dataSpec: DataSpec): Long {
        // 切台时上一个 socket 可能尚未关闭，先清理，避免组播组残留与句柄泄漏
        closeQuietly()

        val ep = MulticastParser.parse(dataSpec.uri.toString())
            ?: throw IOException("Not a multicast url: ${dataSpec.uri}")
        endpoint = ep
        framingResolved = false
        stripBytes = 0
        isRtp = false
        queue.clear()
        chunkPos = 0
        fccUnicastActive = false
        scanner.reset()

        lockManager.acquire()
        socket = MulticastSocketFactory.join(ep).apply { soTimeout = SOCKET_POLL_MS }
        opened = true

        // 先把预热缓存灌进来：这些包已经含关键帧，等于跳过「入组 + 等关键帧」两段等待
        prewarmer?.take(dataSpec.uri.toString())?.let { warmed ->
            var ok = 0
            warmed.forEach { pkt -> if (accept(pkt, pkt.size)) ok++ }
            Log.i(TAG, "预热命中：注入 $ok/${warmed.size} 包")
        }

        startFccIfPossible(ep)

        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    /** 尝试走 FCC；任何一步失败都静默降级为纯组播，绝不让起播卡在这里。 */
    private fun startFccIfPossible(ep: MulticastEndpoint) {
        if (fccServer.isBlank()) return
        val server = FccClient.parseServer(fccServer) ?: run {
            Log.w(TAG, "FCC 服务器格式不对：$fccServer")
            return
        }
        // 探测结果全局缓存：不可达就别每切一次台都白等 600ms
        if (!fccReachable(server)) {
            Log.i(TAG, "FCC 服务器 ${server.address.hostAddress} 不可达，使用纯组播")
            return
        }
        runCatching {
            val client = FccClient(ep, server)
            fcc = client
            client.request()
            when (client.awaitResponse()) {
                2 -> {
                    fccUnicastActive = true
                    fccStartedAt = System.currentTimeMillis()
                    Log.i(TAG, "FCC 单播阶段开始，同时监听组播")
                }
                1 -> Log.i(TAG, "FCC：直接入组")
                3 -> {
                    // 重定向：换服务器再试一次，仍不行就走组播
                    val redirectedIp = client.serverIp.hostAddress
                    client.close()
                    fcc = null
                    val redirected = FccClient.parseServer("$redirectedIp:${server.port}")
                    if (redirected != null) {
                        val c2 = FccClient(ep, redirected)
                        fcc = c2
                        c2.request()
                        if (c2.awaitResponse() == 2) {
                            fccUnicastActive = true
                            fccStartedAt = System.currentTimeMillis()
                        }
                    }
                }
                else -> {
                    client.close()
                    fcc = null
                }
            }
        }.onFailure {
            Log.w(TAG, "FCC 启动失败，降级为纯组播：${it.message}")
            runCatching { fcc?.close() }
            fcc = null
            fccUnicastActive = false
        }
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (!opened) throw IOException("DataSource not opened")

        var idle = 0L
        while (true) {
            // 队列里有数据先交付，保证调用方拿到的一定是连续的 TS 载荷
            val chunk = queue.firstOrNull()
            if (chunk != null) {
                val n = minOf(readLength, chunk.size - chunkPos)
                System.arraycopy(chunk, chunkPos, buffer, offset, n)
                chunkPos += n
                if (chunkPos >= chunk.size) {
                    queue.removeFirst()
                    chunkPos = 0
                }
                bytesTransferred(n)
                return n
            }

            if (fccUnicastActive) {
                pollFccPhase()
                continue
            }

            if (!pollMulticast(SOCKET_POLL_MS)) {
                idle += SOCKET_POLL_MS
                if (idle >= IDLE_TIMEOUT_MS) {
                    throw IOException(
                        "组播 ${endpoint?.host}:${endpoint?.port} 超过 ${IDLE_TIMEOUT_MS / 1000} 秒无数据"
                    )
                }
            } else {
                idle = 0
            }
        }
    }

    /** 单播阶段：单播优先，收到组播就发终止包并切过去。 */
    private fun pollFccPhase() {
        val client = fcc
        if (client == null) {
            fccUnicastActive = false
            return
        }
        // 1) 单播优先——它带着关键帧，是起播快的关键
        val n = client.receive(recvBuf, FCC_POLL_MS)
        if (n > 0) {
            metrics.countFccPacket()
            accept(recvBuf, n)
            return
        }

        // 2) 组播
        val ms = socket?.let { s ->
            s.soTimeout = FCC_POLL_MS
            val packet = DatagramPacket(recvBuf, recvBuf.size)
            try {
                s.receive(packet)
                packet.length
            } catch (e: SocketTimeoutException) {
                -1
            } catch (e: IOException) {
                -1
            }
        } ?: -1

        if (ms > 0) {
            val seq = if (isRtp && ms >= 4) {
                ((recvBuf[2].toInt() and 0xFF) shl 8) or (recvBuf[3].toInt() and 0xFF)
            } else 0
            client.sendTerminate(seq)
            fccUnicastActive = false
            Log.i(TAG, "已收到组播包（序号 $seq），切换为纯组播")
            accept(recvBuf, ms)
            return
        }

        // 3) 单播阶段拖太久（比如 FCC 给了单播但组播迟迟不来）就放弃单播
        if (System.currentTimeMillis() - fccStartedAt > FCC_UNICAST_MAX_MS) {
            Log.w(TAG, "FCC 单播阶段超过 ${FCC_UNICAST_MAX_MS}ms 仍无组播，放弃单播")
            client.sendTerminate(0)
            fccUnicastActive = false
        }
    }

    private fun pollMulticast(timeoutMs: Int): Boolean {
        val s = socket ?: return false
        val packet = DatagramPacket(recvBuf, recvBuf.size)
        return try {
            s.soTimeout = timeoutMs
            s.receive(packet)
            accept(recvBuf, packet.length)
        } catch (e: SocketTimeoutException) {
            false
        } catch (e: IOException) {
            throw e
        }
    }

    /** 收到一个包：判封装、剥头、扫关键帧、放进队列。返回是否有效。 */
    private fun accept(buf: ByteArray, length: Int): Boolean {
        var n = length
        if (n <= 0) return false
        metrics.markFirstByte()

        // 只在收到足够长的包时才判封装：现场遇到过 3 字节的杂包（0x80 开头），
        // 用它做判定会得出「未知」并让整条流错位。
        if (!framingResolved && n >= 188) {
            resolveFraming(buf, 0, n)
            framingResolved = true
        }

        if (isRtp) {
            // RTP padding 位：最后一个字节是填充长度
            val pad = buf[n - 1].toInt() and 0xFF
            if ((buf[0].toInt() and 0x20) != 0 && pad in 1 until n) n -= pad
            // 连 RTP 头都不够长的杂包直接丢掉，不要污染 TS 流
            if (n <= stripBytes) return false
        }
        val from = if (stripBytes in 1 until n) stripBytes else 0
        if (n - from <= 0) return false

        if (scanner.feed(buf, from, n - from)) metrics.markKeyframe()

        queue.addLast(buf.copyOfRange(from, n))
        return true
    }

    /** 首包判定封装：0x47 开头是裸 TS；0x80 开头是 RTP v2。 */
    private fun resolveFraming(buf: ByteArray, off: Int, len: Int) {
        val b0 = buf[off].toInt() and 0xFF
        if (b0 == 0x47) {
            isRtp = false
            stripBytes = 0
            Log.i(TAG, "组播封装=裸 TS")
            return
        }
        val version = (b0 shr 6) and 0x03
        if (version == 2) {
            var h = 12 + 4 * (b0 and 0x0F)                    // 固定头 + CSRC
            val hasExt = (b0 and 0x10) != 0
            if (hasExt && len >= h + 4) {                     // 头扩展
                val extWords = ((buf[off + h + 2].toInt() and 0xFF) shl 8) or
                    (buf[off + h + 3].toInt() and 0xFF)
                h += 4 + 4 * extWords
            }
            if (h >= 12 && h < len) {
                isRtp = true
                stripBytes = h
                Log.i(TAG, "组播封装=RTP，剥离 $h 字节头，载荷 $len 字节")
                return
            }
            Log.w(TAG, "RTP 头长度异常 h=$h len=$len ext=$hasExt")
        }
        // 认不出来就原样交给 ExoPlayer，让它自己报错，好过静默吞掉
        isRtp = false
        stripBytes = 0
        Log.w(TAG, "组播封装未知，首字节=0x%02X len=%d".format(b0, len))
    }

    override fun getUri() = endpoint?.url?.let { android.net.Uri.parse(it) }

    override fun close() {
        closeQuietly()
    }

    private fun closeQuietly() {
        runCatching { fcc?.close() }
        fcc = null
        fccUnicastActive = false

        socket?.let { s ->
            endpoint?.let { ep ->
                runCatching { s.leaveGroup(InetAddress.getByName(ep.host)) }
            }
            runCatching { s.close() }
        }
        socket = null
        endpoint = null
        queue.clear()
        chunkPos = 0
        if (opened) {
            transferEnded()
            opened = false
        }
        lockManager.release()
    }

    companion object {
        private const val TAG = "MiniStreamMc"

        /** 单次 receive 的轮询超时，决定读线程响应粒度。 */
        private const val SOCKET_POLL_MS = 500

        /** 累计无数据多久判定流中断。 */
        private const val IDLE_TIMEOUT_MS = 10_000L

        /** FCC 单播阶段的轮询间隔，要足够短才能抢在组播前面拿到关键帧。 */
        private const val FCC_POLL_MS = 5

        /** 单播阶段最长持续时间，超了就放弃单播走组播。 */
        private const val FCC_UNICAST_MAX_MS = 2000L

        /** FCC 可达性探测结果缓存：服务器 → 是否可达。 */
        private val probeCache = HashMap<String, Boolean>()

        @Synchronized
        private fun fccReachable(server: java.net.InetSocketAddress): Boolean {
            val key = "${server.address.hostAddress}:${server.port}"
            probeCache[key]?.let { return it }
            val ok = FccClient.probe(server)
            probeCache[key] = ok
            Log.i(TAG, "FCC 探测 $key → ${if (ok) "可达" else "不可达"}")
            return ok
        }

        /** 网络变化后清掉探测缓存，允许重新探测。 */
        @Synchronized
        fun clearProbeCache() = probeCache.clear()
    }
}
