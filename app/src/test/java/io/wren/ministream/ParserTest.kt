package io.wren.ministream

import io.wren.ministream.data.M3uParser
import io.wren.ministream.player.MulticastParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 针对本次修复的几个真实缺陷做回归测试。
 * 这些用例对应「编译通过但运行时会错」的问题，不再依赖真机才能发现。
 */
class ParserTest {

    private val sample = """
        #EXTM3U
        #EXTINF:-1 tvg-id="cctv1" tvg-logo="http://logo/1.png" group-title="央视",CCTV-1 综合
        http://example.com/cctv1.m3u8
        #EXTINF:-1 tvg-id="cctv1" group-title="央视",CCTV-1 综合
        http://example.com/cctv1-hd.m3u8
        #EXTINF:-1 group-title="卫视",湖南卫视
        http://example.com/hunan.m3u8
        #EXTGRP:地方
        #EXTINF:-1,北京卫视
        http://example.com/beijing.m3u8
    """.trimIndent()

    @Test
    fun `频道名取自最后一个逗号之后，而不是退化成 URL`() {
        val channels = M3uParser.parse(sample)
        assertTrue("应解析出频道", channels.isNotEmpty())
        assertTrue("频道名应为 CCTV-1 综合，实际=${channels.map { it.name }}",
            channels.any { it.name == "CCTV-1 综合" })
        assertFalse("不应出现以 http 开头的频道名",
            channels.any { it.name.startsWith("http") })
    }

    @Test
    fun `同名频道合并为多线路而不是重复项`() {
        val channels = M3uParser.parse(sample)
        val cctv1 = channels.filter { it.name == "CCTV-1 综合" }
        assertEquals("CCTV-1 只有一个条目", 1, cctv1.size)
        assertEquals("CCTV-1 应有两条线路", 2, cctv1.first().streams.size)
    }

    @Test
    fun `group-title 与 EXTGRP 都能生效`() {
        val channels = M3uParser.parse(sample)
        assertEquals("央视", channels.first { it.name == "CCTV-1 综合" }.group)
        assertEquals("卫视", channels.first { it.name == "湖南卫视" }.group)
        assertEquals("#EXTGRP 应作用于后续频道", "地方", channels.first { it.name == "北京卫视" }.group)
    }

    @Test
    fun `EXTGRP 持续作用于后续多个频道直到下一个 EXTGRP`() {
        val text = """
            #EXTM3U
            #EXTGRP:地方
            #EXTINF:-1,北京卫视
            http://example.com/bj.m3u8
            #EXTINF:-1,天津卫视
            http://example.com/tj.m3u8
            #EXTGRP:央视
            #EXTINF:-1,CCTV1
            http://example.com/c1.m3u8
        """.trimIndent()
        val ch = M3uParser.parse(text)
        assertEquals("地方", ch.first { it.name == "北京卫视" }.group)
        assertEquals("地方", ch.first { it.name == "天津卫视" }.group)
        assertEquals("央视", ch.first { it.name == "CCTV1" }.group)
    }

    @Test
    fun `id 全局唯一，避免 LazyColumn 重复 key 崩溃`() {
        val channels = M3uParser.parse(sample)
        val ids = channels.map { it.id }
        assertEquals("id 不允许重复：$ids", ids.size, ids.toSet().size)
    }

    @Test
    fun `logo 与 tvg-id 属性正确提取`() {
        val first = M3uParser.parse(sample).first { it.name == "CCTV-1 综合" }
        assertEquals("http://logo/1.png", first.logo)
    }

    @Test
    fun `无 EXTINF 的裸 URL 也能生成频道`() {
        val channels = M3uParser.parse("#EXTM3U\nhttp://example.com/raw.m3u8")
        assertEquals(1, channels.size)
        assertEquals("raw.m3u8", channels.first().name)
    }

    @Test
    fun `组播地址识别覆盖 224-239，且排除 240 以上`() {
        assertTrue(MulticastParser.isMulticast("udp://239.1.1.1:1234"))
        assertTrue(MulticastParser.isMulticast("udp://@239.255.0.1:8000"))
        assertTrue(MulticastParser.isMulticast("udp://224.0.0.1:1234"))
        assertFalse("240.1.1.1 不是组播", MulticastParser.isMulticast("udp://240.1.1.1:1234"))
        assertFalse(MulticastParser.isMulticast("http://example.com/a.m3u8"))
    }

    @Test
    fun `VLC 风格的 udp 双斜杠加 at 也能解析出 host 与端口`() {
        val ep = MulticastParser.parse("udp://@239.255.0.1:8000")
        assertNotNull("应能解析", ep)
        assertEquals("239.255.0.1", ep!!.host)
        assertEquals(8000, ep.port)
    }

    @Test
    fun `SSM 源地址从 query 提取`() {
        val ep = MulticastParser.parse("udp://239.1.1.1:1234?src=10.0.0.1")
        assertNotNull(ep)
        assertEquals("10.0.0.1", ep!!.source)
    }

    @Test
    fun `非组播地址返回 null`() {
        assertNull(MulticastParser.parse("http://example.com/x.m3u8"))
    }

    @Test
    fun `默认端口缺省为 1234`() {
        val ep = MulticastParser.parse("udp://239.1.1.1")
        assertNotNull(ep)
        assertEquals(1234, ep!!.port)
    }
}
