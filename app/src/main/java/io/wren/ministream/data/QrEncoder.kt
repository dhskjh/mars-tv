package io.wren.ministream.data

import kotlin.math.abs
import kotlin.math.max

/**
 * 极简 QR 码生成器：字节模式、纠错等级 M、版本 1~10。
 *
 * 只为「电视上显示一个配对地址二维码」服务，不做全规格实现（不支持汉字优化分段、
 * 不支持等级 L/Q/H、不支持 10 以上版本）。配对地址一般 40~60 字节，落在版本 3~5。
 *
 * 实现参照 ISO/IEC 18004 的标准流程：数据编码 → 分块 → Reed-Solomon 纠错 → 交织 →
 * 功能图形 → 之字形填码 → 8 种掩码按惩罚分选最优。
 */
object QrEncoder {

    /**
     * 纠错等级 M 下每个版本的分块结构：
     * [版本, 每块纠错码字数, 组1块数, 组1每块数据码字, 组2块数, 组2每块数据码字]
     */
    private val SPEC_M = arrayOf(
        intArrayOf(1, 10, 1, 16, 0, 0),
        intArrayOf(2, 16, 1, 28, 0, 0),
        intArrayOf(3, 26, 1, 44, 0, 0),
        intArrayOf(4, 18, 2, 32, 0, 0),
        intArrayOf(5, 24, 2, 43, 0, 0),
        intArrayOf(6, 16, 4, 27, 0, 0),
        intArrayOf(7, 18, 4, 31, 0, 0),
        intArrayOf(8, 22, 2, 38, 2, 39),
        intArrayOf(9, 22, 3, 36, 2, 37),
        intArrayOf(10, 26, 4, 43, 1, 44),
    )

    /** 各版本的校正图形中心坐标。 */
    private val ALIGN = arrayOf(
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50),
    )

    // GF(256)，本原多项式 0x11D
    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    /** 生成多项式 (x-α^0)(x-α^1)…，系数从高次到低次，首项恒为 1。 */
    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], EXP[i])
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, ecLen: Int): ByteArray {
        val gen = rsGenerator(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            for (i in 0 until ecLen - 1) rem[i] = rem[i + 1] xor gfMul(gen[i + 1], factor)
            rem[ecLen - 1] = gfMul(gen[ecLen], factor)
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private class Bits {
        private val list = ArrayList<Boolean>()
        val size: Int get() = list.size

        fun append(value: Int, len: Int) {
            for (i in len - 1 downTo 0) list.add(((value ushr i) and 1) == 1)
        }

        fun toBytes(): ByteArray {
            val out = ByteArray(list.size / 8)
            for (i in out.indices) {
                var v = 0
                for (b in 0 until 8) if (list[i * 8 + b]) v = v or (1 shl (7 - b))
                out[i] = v.toByte()
            }
            return out
        }
    }

    private fun capacity(spec: IntArray): Int {
        val totalData = spec[2] * spec[3] + spec[4] * spec[5]
        val overhead = 4 + if (spec[0] < 10) 8 else 16
        return (totalData * 8 - overhead) / 8
    }

    /** 生成矩阵，true = 深色。内容超长会抛 IllegalArgumentException。 */
    fun encode(text: String): Array<BooleanArray> {
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = SPEC_M.firstOrNull { capacity(it) >= payload.size }
            ?: throw IllegalArgumentException("内容太长（${payload.size} 字节），最多支持 213 字节")
        val version = spec[0]
        val ecLen = spec[1]
        val totalData = spec[2] * spec[3] + spec[4] * spec[5]

        // ---- 1. 数据编码：模式指示 0100 + 字符数 + 内容 + 结束符 + 填充 ----
        val bits = Bits()
        bits.append(0b0100, 4)
        bits.append(payload.size, if (version < 10) 8 else 16)
        payload.forEach { bits.append(it.toInt() and 0xFF, 8) }
        val capBits = totalData * 8
        bits.append(0, minOf(4, capBits - bits.size))
        while (bits.size % 8 != 0) bits.append(0, 1)
        val data = bits.toBytes().toMutableList()
        var pad = 0
        while (data.size < totalData) {
            data += if (pad % 2 == 0) 0xEC.toByte() else 0x11.toByte()
            pad++
        }

        // ---- 2. 分块 + 纠错 ----
        val blocks = ArrayList<ByteArray>()
        var off = 0
        repeat(spec[2]) { blocks += data.subList(off, off + spec[3]).toByteArray(); off += spec[3] }
        repeat(spec[4]) { blocks += data.subList(off, off + spec[5]).toByteArray(); off += spec[5] }
        val ecs = blocks.map { rsRemainder(it, ecLen) }

        // ---- 3. 交织 ----
        val all = ArrayList<Byte>(totalData + ecLen * blocks.size)
        val maxLen = blocks.maxOf { it.size }
        for (i in 0 until maxLen) for (b in blocks) if (i < b.size) all += b[i]
        for (i in 0 until ecLen) for (e in ecs) all += e[i]

        return buildMatrix(version, all.toByteArray())
    }

    private fun buildMatrix(version: Int, codewords: ByteArray): Array<BooleanArray> {
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }

        fun setFunc(row: Int, col: Int, dark: Boolean) {
            modules[row][col] = dark
            isFunc[row][col] = true
        }

        // ---- 功能图形 ----
        // 时序图形先画满整行整列，后面会被定位/校正图形覆盖
        for (i in 0 until size) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        fun finder(centerRow: Int, centerCol: Int) {
            for (dr in -4..4) for (dc in -4..4) {
                val r = centerRow + dr
                val c = centerCol + dc
                if (r !in 0 until size || c !in 0 until size) continue
                val dist = max(abs(dr), abs(dc))
                setFunc(r, c, dist != 2 && dist != 4)
            }
        }
        finder(3, 3)
        finder(3, size - 4)
        finder(size - 4, 3)

        val centers = ALIGN[version - 1]
        for (i in centers.indices) for (j in centers.indices) {
            val corner = (i == 0 && j == 0) ||
                (i == 0 && j == centers.lastIndex) ||
                (i == centers.lastIndex && j == 0)
            if (corner) continue
            val cr = centers[i]
            val cc = centers[j]
            for (dr in -2..2) for (dc in -2..2) {
                setFunc(cr + dr, cc + dc, max(abs(dr), abs(dc)) != 1)
            }
        }

        // 版本信息（版本 7 起才有）
        if (version >= 7) {
            var rem = version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val bits = (version shl 12) or rem
            for (i in 0 until 18) {
                val bit = ((bits ushr i) and 1) == 1
                val a = size - 11 + i % 3
                val b = i / 3
                setFunc(b, a, bit)
                setFunc(a, b, bit)
            }
        }

        // 先用掩码 0 把格式信息的位置占住（标记成功能区）
        drawFormat(modules, isFunc, size, 0)

        // ---- 数据码字：从右下角开始的两列之字形 ----
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val col = right - j
                    val upward = ((right + 1) and 2) == 0
                    val row = if (upward) size - 1 - vert else vert
                    if (!isFunc[row][col] && bitIndex < totalBits) {
                        val b = codewords[bitIndex ushr 3].toInt() and 0xFF
                        modules[row][col] = ((b ushr (7 - (bitIndex and 7))) and 1) == 1
                        bitIndex++
                    }
                }
            }
            right -= 2
        }

        // ---- 8 种掩码逐个试，取惩罚分最低的 ----
        var bestScore = Int.MAX_VALUE
        var best: Array<BooleanArray>? = null
        for (mask in 0..7) {
            val m = Array(size) { r -> modules[r].clone() }
            for (r in 0 until size) for (c in 0 until size) {
                if (!isFunc[r][c] && maskBit(mask, r, c)) m[r][c] = !m[r][c]
            }
            drawFormat(m, isFunc, size, mask)
            val score = penalty(m)
            if (score < bestScore) {
                bestScore = score
                best = m
            }
        }
        return best!!
    }

    /** 格式信息：纠错等级 M 的等级位是 0，15 位 BCH，异或 0x5412。 */
    private fun drawFormat(
        m: Array<BooleanArray>,
        isFunc: Array<BooleanArray>,
        size: Int,
        mask: Int,
    ) {
        val data = mask // (levelBits 0 << 3) or mask
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        val bits = ((data shl 10) or rem) xor 0x5412

        fun set(row: Int, col: Int, dark: Boolean) {
            m[row][col] = dark
            isFunc[row][col] = true
        }

        fun bit(i: Int) = ((bits ushr i) and 1) == 1

        // 第一份
        for (i in 0..5) set(i, 8, bit(i))
        set(7, 8, bit(6))
        set(8, 8, bit(7))
        set(8, 7, bit(8))
        for (i in 9 until 15) set(8, 14 - i, bit(i))
        // 第二份
        for (i in 0 until 8) set(8, size - 1 - i, bit(i))
        for (i in 8 until 15) set(size - 15 + i, 8, bit(i))
        // 固定深色模块
        set(size - 8, 8, true)
    }

    /**
     * 掩码条件。i = 行，j = 列（ISO/IEC 18004 的写法）。
     * 注意掩码 4 是「行/2 + 列/3」，写反成「列/2 + 行/3」时生成的码扫不出来
     * （只有选了掩码 4 的内容会失败，其它掩码照常可扫）。
     */
    private fun maskBit(mask: Int, row: Int, col: Int): Boolean = when (mask) {
        0 -> (row + col) % 2 == 0
        1 -> row % 2 == 0
        2 -> col % 3 == 0
        3 -> (row + col) % 3 == 0
        4 -> (row / 2 + col / 3) % 2 == 0
        5 -> row * col % 2 + row * col % 3 == 0
        6 -> (row * col % 2 + row * col % 3) % 2 == 0
        else -> ((row + col) % 2 + row * col % 3) % 2 == 0
    }

    /** 掩码惩罚分（四条规则）。分数只影响选哪个掩码，选错也仍然可被识别。 */
    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var score = 0

        fun runScore(get: (Int) -> Boolean): Int {
            var s = 0
            var run = 1
            for (i in 1 until n) {
                if (get(i) == get(i - 1)) {
                    run++
                    if (run == 5) s += 3 else if (run > 5) s += 1
                } else {
                    run = 1
                }
            }
            return s
        }

        // 规则 1：行/列里连续 5 个以上同色
        for (r in 0 until n) score += runScore { m[r][it] }
        for (c in 0 until n) score += runScore { m[it][c] }

        // 规则 2：2×2 同色块
        for (r in 0 until n - 1) for (c in 0 until n - 1) {
            val v = m[r][c]
            if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) score += 3
        }

        // 规则 3：类似定位图形的 1:1:3:1:1，且一侧有 4 个浅色
        val pattern = booleanArrayOf(true, false, true, true, true, false, true)
        fun hasPattern(get: (Int) -> Boolean, i: Int): Boolean {
            for (k in 0..6) if (get(i + k) != pattern[k]) return false
            var before = true
            for (k in 1..4) {
                val idx = i - k
                if (idx < 0 || get(idx)) { before = false; break }
            }
            var after = true
            for (k in 7..10) {
                val idx = i + k
                if (idx >= n || get(idx)) { after = false; break }
            }
            return before || after
        }
        for (r in 0 until n) for (c in 0..n - 7) if (hasPattern({ m[r][it] }, c)) score += 40
        for (c in 0 until n) for (r in 0..n - 7) if (hasPattern({ m[it][c] }, r)) score += 40

        // 规则 4：深色比例偏离 50%
        var dark = 0
        for (r in 0 until n) for (c in 0 until n) if (m[r][c]) dark++
        val total = n * n
        val k = ((abs(dark * 20 - total * 10) + total - 1) / total) - 1
        score += k * 10

        return score
    }
}
