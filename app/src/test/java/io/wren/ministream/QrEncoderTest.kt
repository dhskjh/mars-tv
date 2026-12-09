package io.wren.ministream

import io.wren.ministream.data.QrEncoder
import org.junit.Test
import java.io.File

/** 把二维码矩阵落到 build/qr-*.txt，方便用外部解码器（zxing / OpenCV）验证正确性。 */
class QrEncoderTest {

    private val texts = listOf(
        "http://192.0.2.20:8899/?k=",
        "http://192.0.2.20:8899/?k=abc123",
        "HELLO WORLD 123",
        "http://192.0.2.20:8899/?k=0123456789abcdef0123456789abcdef",
        "http://10.0.0.5:8899/",
        "A",
        "http://192.0.2.20:8899/?k=" + "x".repeat(100),
        "中文测试 http://192.0.2.20:8899/",
    )

    @Test
    fun dumpMatrix() {
        texts.forEachIndexed { i, t ->
            val m = QrEncoder.encode(t)
            val sb = StringBuilder()
            m.forEach { row ->
                sb.append(row.joinToString("") { if (it) "1" else "0" }).append('\n')
            }
            val out = File("build/qr-$i.txt")
            out.parentFile?.mkdirs()
            out.writeText(sb.toString())
            println("qr-$i size=${m.size} bytes=${t.toByteArray().size} text=$t")
        }
    }
}
