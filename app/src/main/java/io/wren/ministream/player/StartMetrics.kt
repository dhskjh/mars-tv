package io.wren.ministream.player

/**
 * 起播耗时拆解。参考 TiviMini 的「起播拆解」：首字节 → 关键帧 → 首帧。
 * 每一项都是「发生时刻 - 按下时刻」，没发生就是 -1，不写 0，避免把「没测到」当成「0 毫秒」。
 */
class StartMetrics {
    @Volatile var requestedAt: Long = 0L
        private set
    @Volatile var firstByteAt: Long = 0L
        private set
    @Volatile var keyframeAt: Long = 0L
        private set
    @Volatile var firstFrameAt: Long = 0L
        private set
    @Volatile var decoderReadyAt: Long = 0L
        private set

    /** FCC 是否真的用上了（单播阶段收到了数据）。 */
    @Volatile var fccUsed: Boolean = false
        private set
    @Volatile var fccUnicastPackets: Int = 0
        private set

    fun markRequested() {
        requestedAt = System.currentTimeMillis()
        firstByteAt = 0L
        keyframeAt = 0L
        firstFrameAt = 0L
        decoderReadyAt = 0L
        fccUsed = false
        fccUnicastPackets = 0
    }

    fun markFirstByte() {
        if (firstByteAt == 0L && requestedAt != 0L) firstByteAt = System.currentTimeMillis()
    }

    fun markKeyframe() {
        if (keyframeAt == 0L && requestedAt != 0L) keyframeAt = System.currentTimeMillis()
    }

    fun markFirstFrame() {
        if (firstFrameAt == 0L && requestedAt != 0L) firstFrameAt = System.currentTimeMillis()
    }

    fun markDecoderReady() {
        if (decoderReadyAt == 0L && requestedAt != 0L) decoderReadyAt = System.currentTimeMillis()
    }

    fun countFccPacket() {
        fccUsed = true
        fccUnicastPackets++
    }

    val firstByteMs: Long get() = delta(firstByteAt)
    val keyframeMs: Long get() = delta(keyframeAt)
    val firstFrameMs: Long get() = delta(firstFrameAt)
    val decoderReadyMs: Long get() = delta(decoderReadyAt)

    private fun delta(at: Long): Long = if (at == 0L || requestedAt == 0L) -1L else at - requestedAt

    /** 形如「首字节 120 · 关键帧 340 · 解码就绪 520 · 首帧 610」，没测到的项显示 -。 */
    fun summary(): String {
        fun f(v: Long) = if (v < 0) "-" else "$v"
        val base = "首字节 ${f(firstByteMs)} · 关键帧 ${f(keyframeMs)} · " +
            "解码就绪 ${f(decoderReadyMs)} · 首帧 ${f(firstFrameMs)}"
        return if (fccUsed) "$base · FCC 单播 $fccUnicastPackets 包" else base
    }

    fun reset() {
        requestedAt = 0L
        firstByteAt = 0L
        keyframeAt = 0L
        firstFrameAt = 0L
        decoderReadyAt = 0L
        fccUsed = false
        fccUnicastPackets = 0
    }
}

/**
 * 在原始 TS 字节流里找「第一个关键帧」，用来填 [StartMetrics.keyframeAt]。
 *
 * 只做三件事：读 PAT 找 PMT、读 PMT 找视频 PID、在视频 PID 的载荷里找 IDR NAL。
 * 不做完整 PES 解析——起播诊断只要一个时间点，精度够用，代价必须低。
 */
class TsKeyframeScanner {

    private var pmtPid = -1
    private var videoPid = -1
    private var videoStreamType = 0
    private var found = false

    /** 喂一段已对齐的 TS 数据；遇到关键帧返回 true（只返回一次）。 */
    fun feed(buf: ByteArray, off: Int, len: Int): Boolean {
        if (found) return false
        var i = off
        val end = off + len
        while (i + 188 <= end) {
            if (buf[i] != TS_SYNC) { i++; continue }
            val pusi = (buf[i + 1].toInt() and 0x40) != 0
            val pid = ((buf[i + 1].toInt() and 0x1F) shl 8) or (buf[i + 2].toInt() and 0xFF)
            val afc = (buf[i + 3].toInt() shr 4) and 0x03
            if (afc == 2 || afc == 0) { i += 188; continue }      // 无载荷
            var p = i + 4
            if (afc == 3) {
                if (p >= i + 188) { i += 188; continue }
                p += 1 + (buf[p].toInt() and 0xFF)
            }
            if (p >= i + 188) { i += 188; continue }
            val payloadLen = i + 188 - p

            when {
                pid == 0 && pusi -> readPat(buf, p, payloadLen)
                pid == pmtPid && pusi && pmtPid > 0 -> readPmt(buf, p, payloadLen)
                pid == videoPid && videoPid > 0 -> {
                    if (hasIdr(buf, p, payloadLen)) {
                        found = true
                        return true
                    }
                }
            }
            i += 188
        }
        return false
    }

    private fun readPat(buf: ByteArray, p: Int, len: Int) {
        if (len < 1) return
        val pointer = buf[p].toInt() and 0xFF
        var s = p + 1 + pointer
        if (s + 8 > p + len) return
        val sectionLen = ((buf[s + 1].toInt() and 0x0F) shl 8) or (buf[s + 2].toInt() and 0xFF)
        val bodyStart = s + 8
        val bodyEnd = minOf(s + 3 + sectionLen - 4, p + len)
        var i = bodyStart
        while (i + 4 <= bodyEnd) {
            val programNumber = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            val pid = ((buf[i + 2].toInt() and 0x1F) shl 8) or (buf[i + 3].toInt() and 0xFF)
            if (programNumber != 0) {
                pmtPid = pid
                return
            }
            i += 4
        }
    }

    private fun readPmt(buf: ByteArray, p: Int, len: Int) {
        if (len < 1) return
        val pointer = buf[p].toInt() and 0xFF
        var s = p + 1 + pointer
        if (s + 12 > p + len) return
        val sectionLen = ((buf[s + 1].toInt() and 0x0F) shl 8) or (buf[s + 2].toInt() and 0xFF)
        val programInfoLen = ((buf[s + 10].toInt() and 0x0F) shl 8) or (buf[s + 11].toInt() and 0xFF)
        var i = s + 12 + programInfoLen
        val end = minOf(s + 3 + sectionLen - 4, p + len)
        while (i + 5 <= end) {
            val streamType = buf[i].toInt() and 0xFF
            val pid = ((buf[i + 1].toInt() and 0x1F) shl 8) or (buf[i + 2].toInt() and 0xFF)
            val esInfoLen = ((buf[i + 3].toInt() and 0x0F) shl 8) or (buf[i + 4].toInt() and 0xFF)
            if (streamType == ST_H264 || streamType == ST_HEVC || streamType == ST_MPEG2_VIDEO) {
                videoPid = pid
                videoStreamType = streamType
                return
            }
            i += 5 + esInfoLen
        }
    }

    /** 在载荷里扫 NAL 起始码，找 IDR。 */
    private fun hasIdr(buf: ByteArray, p: Int, len: Int): Boolean {
        var i = p
        val end = p + len - 4
        while (i < end) {
            if (buf[i] == 0.toByte() && buf[i + 1] == 0.toByte() && buf[i + 2] == 1.toByte()) {
                val nalHeader = buf[i + 3].toInt() and 0xFF
                val isIdr = if (videoStreamType == ST_HEVC) {
                    val t = (nalHeader shr 1) and 0x3F
                    t == 19 || t == 20          // IDR_W_RADL / IDR_N_LP
                } else {
                    (nalHeader and 0x1F) == 5    // H.264 IDR slice
                }
                if (isIdr) return true
                i += 3
            } else {
                i++
            }
        }
        return false
    }

    fun reset() {
        pmtPid = -1
        videoPid = -1
        videoStreamType = 0
        found = false
    }

    companion object {
        private const val TS_SYNC: Byte = 0x47
        private const val ST_MPEG2_VIDEO = 0x02
        private const val ST_H264 = 0x1b
        private const val ST_HEVC = 0x24
    }
}
