package com.bandwa.openadb.util.tbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TboxFrameBytesTest {

    private fun frame(size: Int, fill: (Int) -> Int = { 0 }): List<Int> =
        List(size) { fill(it) }

    @Test
    fun `parseHex accepts lowercase and uppercase`() {
        assertEquals(listOf(0x24, 0x10, 0xab, 0xCD), TboxFrameBytes.parseHex("2410abCD"))
        assertEquals(listOf(0x00, 0xff), TboxFrameBytes.parseHex("00ff"))
    }

    @Test
    fun `parseHex rejects invalid input`() {
        assertNull(TboxFrameBytes.parseHex(""))
        assertNull(TboxFrameBytes.parseHex("   "))
        assertNull(TboxFrameBytes.parseHex("241"))
        assertNull(TboxFrameBytes.parseHex("24zz"))
        assertNull(TboxFrameBytes.parseHex("0x2410"))
    }

    @Test
    fun `extract reads both temperatures from frame bytes`() {
        // 41B 是测试用合成帧；真车 0x24/0x10 为 33B，偏移同为数组下标 11/12。
        val bytes = frame(41) { 0x11 }.toMutableList()
        bytes[0] = 0x24
        bytes[1] = 0x10
        bytes[11] = 118
        bytes[12] = 90

        val parsed = TboxFrameBytes.extract(bytes)!!

        assertEquals(118, parsed.coolantTempRaw)
        assertEquals(90, parsed.oilTempRaw)
    }

    @Test
    fun `extract always uses fixed frame offsets`() {
        // 50B 数组也按帧内固定偏移读取，不做任何特殊分支。
        val bytes = frame(50) { 0x00 }.toMutableList()
        bytes[0] = 0x03
        bytes[1] = 0x0A
        bytes[11] = 118
        bytes[12] = 90

        val parsed = TboxFrameBytes.extract(bytes)!!

        assertEquals(118, parsed.coolantTempRaw)
        assertEquals(90, parsed.oilTempRaw)
    }

    @Test
    fun `extract rejects short frame`() {
        assertNull(TboxFrameBytes.extract(frame(15)))
        assertNull(TboxFrameBytes.extract(emptyList()))
    }

    @Test
    fun `extract reads boundary temperature values`() {
        val low = frame(16) { 0x00 }
        val high = frame(16) { 0x00 }.toMutableList().also {
            it[11] = 0xFF
            it[12] = 0xFF
        }

        assertEquals(0, TboxFrameBytes.extract(low)!!.coolantTempRaw)
        assertEquals(0, TboxFrameBytes.extract(low)!!.oilTempRaw)
        assertEquals(255, TboxFrameBytes.extract(high)!!.coolantTempRaw)
        assertEquals(255, TboxFrameBytes.extract(high)!!.oilTempRaw)
    }

    @Test
    fun `fromHex parses state hex field`() {
        val hex = "2410" + "11".repeat(9) + "76" + "5a" + "37" + "c8" + "0000abcd" + "00".repeat(22)
        val parsed = TboxFrameBytes.fromHex(hex)!!

        assertEquals(0x76, parsed.coolantTempRaw)
        assertEquals(0x5a, parsed.oilTempRaw)
        assertNull(TboxFrameBytes.fromHex(null))
        assertNull(TboxFrameBytes.fromHex("zz"))
        assertNull(TboxFrameBytes.fromHex("2410"))
    }
}
