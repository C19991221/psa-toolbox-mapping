package com.bandwa.openadb.util.lb

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 排行榜协议编解码的单元测试。
 *
 * 这些函数是纯 JVM 的（不碰 Context、不碰网络），所以能直接单测 ——
 * 服务端返回的报文格式一变，这里先红，不用等装到车上才发现。
 */
class LeaderboardTest {

    @Test
    fun normalizeNickRemovesControlCharsAndCollapsesSpaces() {
        assertEquals("张 三", LbJson.normalizeNick("  张\n\t三  "))
        assertEquals("", LbJson.normalizeNick("   \n  "))
        assertEquals("车主", LbJson.normalizeNick("车主\u0000"))
    }

    @Test
    fun normalizeNickTruncatesToMaxLength() {
        val long = "一二三四五六七八九十十一十二十三"
        val normalized = LbJson.normalizeNick(long)
        assertEquals(LbJson.MAX_NICK_LENGTH, normalized.length)
        assertEquals(long.substring(0, LbJson.MAX_NICK_LENGTH), normalized)
    }

    @Test
    fun normalizeNickKeepsInnerSpaces() {
        assertEquals("A B C", LbJson.normalizeNick("A  B   C"))
    }

    @Test
    fun displayNickFallsBackToPlaceholder() {
        assertEquals("匿名车主", LbJson.displayNick(""))
        assertEquals("匿名车主", LbJson.displayNick("   \n "))
        assertEquals("老王", LbJson.displayNick(" 老王 "))
    }

    @Test
    fun encodeSubmitWritesAllFields() {
        val text = LbJson.encodeSubmit(deviceId = "abc123def456", nick = "老王", km = 12345, ts = 1765500000L)
        val root = JSONObject(text)
        assertEquals("abc123def456", root.getString("d"))
        assertEquals("老王", root.getString("n"))
        assertEquals(12345, root.getInt("k"))
        assertEquals(1765500000L, root.getLong("t"))
    }

    @Test
    fun encodeSubmitUsesPlaceholderForBlankNick() {
        val root = JSONObject(LbJson.encodeSubmit("abc12345", "  ", 1, 0L))
        assertEquals("匿名车主", root.getString("n"))
    }

    @Test
    fun decodeTopParsesEntriesAndRanks() {
        val text = """
            {"top":[{"n":"老王","k":123456},{"n":"小李","k":999}],"total":128,"myRank":3}
        """.trimIndent()
        val board = LbJson.decodeTop(text)
        assertEquals(2, board.top.size)
        assertEquals(LbEntry("老王", 123456), board.top[0])
        assertEquals(LbEntry("小李", 999), board.top[1])
        assertEquals(128, board.total)
        assertEquals(3, board.myRank)
    }

    @Test
    fun decodeTopSkipsEntriesWithBadMileage() {
        val text = """{"top":[{"n":"坏的"},{"n":"好的","k":10}],"total":2}"""
        val board = LbJson.decodeTop(text)
        assertEquals(1, board.top.size)
        assertEquals("好的", board.top[0].nick)
    }

    @Test
    fun decodeTopToleratesMissingFields() {
        val board = LbJson.decodeTop("""{"top":[]}""")
        assertTrue(board.top.isEmpty())
        assertEquals(0, board.total)
        assertEquals(0, board.myRank)
    }

    @Test
    fun decodeSubmitReturnsRankOnSuccess() {
        val board = LbJson.decodeSubmit("""{"ok":true,"rank":7,"total":99}""")
        assertEquals(7, board.myRank)
        assertEquals(99, board.total)
    }

    @Test
    fun decodeSubmitThrowsWithServerReason() {
        val error = runCatching {
            LbJson.decodeSubmit("""{"ok":false,"reason":"里程跳变过大，已忽略"}""")
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("里程跳变过大，已忽略", error?.message)
    }

    @Test
    fun decodeSubmitFallsBackWhenReasonMissing() {
        val error = runCatching { LbJson.decodeSubmit("""{"ok":false}""") }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("服务器拒绝了这次上传", error?.message)
    }
}
