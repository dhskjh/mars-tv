package io.wren.ministream.player

import android.content.Context
import android.net.wifi.WifiManager
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.StandardProtocolFamily
import java.net.DatagramPacket
import java.net.MulticastSocket

/**
 * 本地组播端点解析 + Wi-Fi MulticastLock 管理。
 * 只做解析与 socket 准备，不在这里起线程收包（收包交给播放器数据源）。
 */
data class MulticastEndpoint(
    val url: String,
    val host: String,
    val port: Int,
    val source: String?,   // SSM 源地址（udp://@239.x?源=1.2.3.4 或 udp://239.x:port?src=...）
)

object MulticastParser {

    /** IPv4 组播地址范围 224.0.0.0 – 239.255.255.255。 */
    private val multicastRange = Regex("""^(22[4-9]|23\d)\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")

    /** M3U 里常见的 VLC 风格 `udp://@239.1.1.1:1234`，@ 会让 URI 解析出空 host。 */
    private fun normalize(url: String): String =
        url.replace("://@", "://").replace("://@@", "://")

    fun isMulticast(url: String): Boolean = extractHost(url)?.let { multicastRange.matches(it) } ?: false

    private fun extractHost(url: String): String? =
        runCatching { java.net.URI(normalize(url)).host }.getOrNull()

    fun parse(url: String): MulticastEndpoint? {
        val normalized = normalize(url)
        val uri = runCatching { java.net.URI(normalized) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (!multicastRange.matches(host)) return null
        val port = if (uri.port > 0) uri.port else 1234
        val query = uri.query.orEmpty()
        val src = Regex("""(?:src|source)=([^&]+)""").find(query)?.groupValues?.get(1)
        return MulticastEndpoint(url, host, port, src)
    }
}

/** Wi-Fi 组播锁：没它 Wi-Fi 芯片会把组播包过滤掉。 */
class MulticastLockManager(private val context: Context) {
    private val wifiManager = context.applicationContext
        .getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var lock: WifiManager.MulticastLock? = null

    val isWifiConnected: Boolean
        get() = wifiManager?.connectionInfo != null

    fun acquire() {
        if (lock == null) lock = wifiManager?.createMulticastLock("MiniStreamMulticast")?.apply {
            setReferenceCounted(false)
        }
        runCatching { lock?.acquire() }
    }

    fun release() {
        runCatching { if (lock?.isHeld == true) lock?.release() }
    }
}

/** 准备一个加入组播组的 socket。 */
object MulticastSocketFactory {
    /**
     * 绑定端口并加入组播组。
     *
     * 注意：早期版本在 SSM 分支把 null 传给 NetworkInterface.getByName，
     * 导致 joinGroup 抛异常被静默吞掉——socket 看似建好、实际没入组，
     * 表现就是「能起播但一直黑屏」。这里改为显式挑选可用接口，
     * 并且入组失败时抛 IOException 让上层收到明确错误，而不是假装成功。
     */
    fun join(endpoint: MulticastEndpoint, interfaceName: String? = null): MulticastSocket {
        val group = InetAddress.getByName(endpoint.host)
        val socket = MulticastSocket(null)
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(endpoint.port))

        val iface = interfaceName
            ?.let { runCatching { NetworkInterface.getByName(it) }.getOrNull() }
            ?: defaultMulticastInterface()

        if (iface != null) {
            socket.joinGroup(InetSocketAddress(group, endpoint.port), iface)
        } else {
            // 部分设备拿不到 NetworkInterface 信息，退回单参版本（走系统默认路由）
            socket.joinGroup(group)
        }
        return socket
    }

    /** 选一个已启用、非回环、带 IPv4 地址的接口作为组播出口。 */
    fun defaultMulticastInterface(): NetworkInterface? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { !it.isLoopback && it.isUp }
            .firstOrNull { nif ->
                nif.inetAddresses.toList().any { it is java.net.Inet4Address }
            }
    }.getOrNull()

    fun availableInterfaces(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { !it.isLoopback && it.isUp }
            .map { it.name }
    }.getOrDefault(emptyList())
}
