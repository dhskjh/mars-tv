package io.wren.ministream.player

import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * 华为平台 FCC（Fast Channel Change）快速切台。
 *
 * 原理：切台时先向 FCC 服务器发一个 RTCP Feedback 请求，服务器立刻用**单播**把含关键帧的
 * 码流推给客户端，客户端同时加入组播；一旦收到组播包，就发终止包让服务器停掉单播，
 * 之后走组播。这样首帧不用等组播里那个可能很远的关键帧。
 *
 * 协议（PT=205 Generic RTP Feedback，字节序均为网络序）：
 *
 * 请求 FMT 5（32 字节）：
 *   [0]      0x85            V=2, P=0, FMT=5
 *   [1]      205             PT
 *   [2..3]   0x0007          length = 8 words - 1
 *   [4..7]   0               Sender SSRC
 *   [8..11]  组播 IP
 *   [12..19] 0               保留
 *   [20..23] 本机 IP
 *   [24..25] 本地单播端口
 *   [26..27] 0x8000          flag
 *   [28..31] 0x20000000      支持重定向
 *
 * 响应 FMT 6：
 *   [0]&0x1F == 6，[1] == 205
 *   [12]     result（1 = 成功）
 *   [14..15] type（1 = 不需单播直接入组，2 = 单播，3 = 重定向到新服务器）
 *   type=2 时：[16..17] 首包序号，[20..21] 码率 kbps，
 *             [24] bit5 = 需要 NAT 打洞，[26..27] 服务器媒体端口，
 *             [28..31] session id，[32..35] 服务器 IP
 *
 * 终止 FMT 9（16 字节）：
 *   [0] 0x89  [1] 205  [2..3] 0x0003  [4..7] 0  [8..11] 组播 IP
 *   [12] 0x01 = 已成功入组 / 0x02 = 入组失败   [14..15] 收到的第一个组播包序号
 *
 * NAT 打洞包（8 字节）：[0..3] = 00 03 00 00，[4..7] = session id
 */
class FccClient(
    private val endpoint: MulticastEndpoint,
    private val server: InetSocketAddress,
) {
    /** 单播收包 socket，同时充当请求里的「本地端口」。 */
    private var socket: DatagramSocket? = null
    private var localIp: InetAddress? = null
    private var sessionId: Int = 0
    private var mediaPort: Int = 0
    var serverIp: InetAddress = server.address
        private set

    val localPort: Int get() = socket?.localPort ?: 0

    /** 打开本地单播 socket 并发送 FCC 请求。失败抛 IOException，由调用方降级为纯组播。 */
    @Throws(IOException::class)
    fun request(): Int {
        close()
        val s = DatagramSocket().apply { soTimeout = RESPONSE_TIMEOUT_MS }
        socket = s
        localIp = MulticastSocketFactory.defaultMulticastInterface()
            ?.inetAddresses?.toList()?.firstOrNull { it is Inet4Address }
            ?: InetAddress.getByName("0.0.0.0")

        val pkt = buildRequest(endpoint.host, localIp!!, s.localPort)
        s.send(DatagramPacket(pkt, pkt.size, server))
        Log.i(TAG, "FCC 请求已发 → ${server.address.hostAddress}:${server.port}，本地 ${localIp!!.hostAddress}:${s.localPort}")
        return s.localPort
    }

    /**
     * 等服务器响应。返回：
     *   1 = 不需要单播，直接入组
     *   2 = 服务器会推单播
     *   3 = 重定向（[serverIp]/[mediaPort] 已更新，调用方应重新 request）
     *   0 = 失败/超时，调用方降级为纯组播
     */
    fun awaitResponse(): Int {
        val s = socket ?: return 0
        val buf = ByteArray(2048)
        val packet = DatagramPacket(buf, buf.size)
        val deadline = System.currentTimeMillis() + RESPONSE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            try {
                s.receive(packet)
            } catch (e: java.net.SocketTimeoutException) {
                break
            } catch (e: IOException) {
                Log.w(TAG, "FCC 收响应失败：${e.message}")
                return 0
            }
            if (packet.length < 16) continue
            val fmt = buf[0].toInt() and 0x1F
            if (fmt != FMT_RESP) continue
            if ((buf[1].toInt() and 0xFF) != PT_FEEDBACK) continue

            val result = buf[12].toInt() and 0xFF
            val type = ((buf[14].toInt() and 0xFF) shl 8) or (buf[15].toInt() and 0xFF)
            if (result != 1) {
                Log.w(TAG, "FCC 服务器拒绝 result=$result type=$type，降级为纯组播")
                return 0
            }
            when (type) {
                1 -> {
                    Log.i(TAG, "FCC：服务器说不需要单播，直接入组")
                    return 1
                }
                2 -> {
                    if (packet.length >= 36) {
                        val needNat = ((buf[24].toInt() and 0xFF) shr 5) and 0x01
                        mediaPort = ((buf[26].toInt() and 0xFF) shl 8) or (buf[27].toInt() and 0xFF)
                        sessionId = ByteBuffer.wrap(buf, 28, 4).int
                        val ipBytes = buf.copyOfRange(32, 36)
                        if (ipBytes.any { it.toInt() != 0 }) {
                            serverIp = InetAddress.getByAddress(ipBytes)
                        }
                        val bitrate = ((buf[20].toInt() and 0xFF) shl 8) or (buf[21].toInt() and 0xFF)
                        Log.i(TAG, "FCC：单播就绪 码率=${bitrate}kbps 服务器=$serverIp:$mediaPort session=0x${sessionId.toString(16)} nat=$needNat")
                        if (needNat == 1 && sessionId != 0) sendNatPunch()
                    } else {
                        Log.i(TAG, "FCC：单播就绪（响应不含 NAT 字段）")
                    }
                    return 2
                }
                3 -> {
                    if (packet.length >= 36) {
                        mediaPort = ((buf[26].toInt() and 0xFF) shl 8) or (buf[27].toInt() and 0xFF)
                        val ipBytes = buf.copyOfRange(32, 36)
                        if (ipBytes.any { it.toInt() != 0 }) serverIp = InetAddress.getByAddress(ipBytes)
                        Log.i(TAG, "FCC：重定向到 $serverIp:$mediaPort")
                        return 3
                    }
                    return 0
                }
                else -> {
                    Log.w(TAG, "FCC：未知 type=$type，降级为纯组播")
                    return 0
                }
            }
        }
        Log.w(TAG, "FCC：等待响应超时（${RESPONSE_TIMEOUT_MS}ms），降级为纯组播")
        return 0
    }

    /** 收一个单播包，返回 payload 长度；没有数据返回 -1（不阻塞超过 [timeoutMs]）。 */
    fun receive(buf: ByteArray, timeoutMs: Int): Int {
        val s = socket ?: return -1
        return try {
            s.soTimeout = timeoutMs
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            p.length
        } catch (e: java.net.SocketTimeoutException) {
            -1
        } catch (e: IOException) {
            -1
        }
    }

    /** 已成功收到组播包，通知服务器停掉单播。 */
    fun sendTerminate(firstMulticastSeq: Int) {
        val s = socket ?: return
        val pkt = buildTerminate(endpoint.host, firstMulticastSeq)
        runCatching {
            s.send(DatagramPacket(pkt, pkt.size, InetSocketAddress(serverIp, server.port)))
            Log.i(TAG, "FCC 终止包已发（组播首包序号 $firstMulticastSeq）")
        }.onFailure { Log.w(TAG, "FCC 终止包发送失败：${it.message}") }
    }

    private fun sendNatPunch() {
        val s = socket ?: return
        val pkt = ByteBuffer.allocate(8).apply {
            put(0x00); put(0x03); put(0x00); put(0x00)
            putInt(sessionId)
        }.array()
        val port = if (mediaPort != 0) mediaPort else server.port
        runCatching {
            s.send(DatagramPacket(pkt, pkt.size, InetSocketAddress(serverIp, port)))
            Log.i(TAG, "FCC NAT 打洞包已发 → $serverIp:$port")
        }.onFailure { Log.w(TAG, "FCC NAT 打洞失败：${it.message}") }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        private const val TAG = "MiniStreamFcc"

        private const val PT_FEEDBACK = 205
        private const val FMT_REQ = 5
        private const val FMT_RESP = 6
        private const val FMT_TERM = 9

        private const val LEN_REQ = 32
        private const val LEN_TERM = 16

        /** 等响应上限。FCC 的意义就是快，等不起。 */
        private const val RESPONSE_TIMEOUT_MS = 400

        /** 探测服务器是否可达：发请求后等这么久，没有任何回包就认为不可用。 */
        const val PROBE_TIMEOUT_MS = 600

        private fun buildRequest(multicastIp: String, localIp: InetAddress, localPort: Int): ByteArray {
            val buf = ByteBuffer.allocate(LEN_REQ)
            buf.put((0x80 or FMT_REQ).toByte())
            buf.put(PT_FEEDBACK.toByte())
            buf.putShort(7)                          // length = 8 words - 1
            buf.putInt(0)                            // Sender SSRC
            buf.put(InetAddress.getByName(multicastIp).address)   // Media Source SSRC = 组播地址
            buf.putLong(0)                           // 保留 8 字节
            buf.put(localIp.address)                 // 本机 IP
            buf.putShort(localPort.toShort())        // 本地单播端口
            buf.putShort(0x8000.toShort())           // flag
            buf.putInt(0x20000000)                   // 支持重定向
            return buf.array()
        }

        private fun buildTerminate(multicastIp: String, seq: Int): ByteArray {
            val buf = ByteBuffer.allocate(LEN_TERM)
            buf.put((0x80 or FMT_TERM).toByte())
            buf.put(PT_FEEDBACK.toByte())
            buf.putShort(3)                          // length = 4 words - 1
            buf.putInt(0)
            buf.put(InetAddress.getByName(multicastIp).address)
            buf.put(0x01)                            // 已成功入组
            buf.put(0x00)
            buf.putShort(seq.toShort())
            return buf.array()
        }

        /**
         * 探测 FCC 服务器是否可达。不可达就整个跳过 FCC——
         * 这在家庭网络里很常见：组播靠 IGMP 二层转发能通，但 FCC 单播要三层路由，
         * 路由器没有到 IPTV 专网网段的路由时就是不通。
         */
        fun probe(server: InetSocketAddress): Boolean = runCatching {
            DatagramSocket().use { s ->
                s.soTimeout = PROBE_TIMEOUT_MS
                val pkt = buildRequest("239.0.0.1", InetAddress.getByName("0.0.0.0"), s.localPort)
                s.send(DatagramPacket(pkt, pkt.size, server))
                val buf = ByteArray(512)
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                p.length > 0
            }
        }.getOrDefault(false)

        /** 解析 "192.0.2.1:8027" 形式。 */
        fun parseServer(text: String): InetSocketAddress? {
            if (text.isBlank()) return null
            val parts = text.trim().split(':')
            if (parts.size != 2) return null
            val port = parts[1].toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return runCatching { InetSocketAddress(InetAddress.getByName(parts[0]), port) }.getOrNull()
        }
    }
}
