package com.bandwa.openadb.util.tbox

/** 同一帧内解析出的温度原始字节：冷却液温度 +0x0B，油温 +0x0C。 */
data class FrameBytes(
    val oilTempRaw: Int,
    val coolantTempRaw: Int,
)

object TboxFrameBytes {

    /** 十六进制字符串转字节；空串、奇数长度或含非法字符返回 null。 */
    fun parseHex(hex: String): List<Int>? {
        val text = hex.trim()
        if (text.isEmpty() || text.length % 2 != 0) return null
        val bytes = ArrayList<Int>(text.length / 2)
        var index = 0
        while (index < text.length) {
            val high = digit(text[index])
            val low = digit(text[index + 1])
            if (high < 0 || low < 0) return null
            bytes.add(high * 16 + low)
            index += 2
        }
        return bytes
    }

    // 短于 16 字节的帧覆盖不到两路温度，视为不可用。
    fun extract(bytes: List<Int>): FrameBytes? {
        if (bytes.size < 16) return null
        return FrameBytes(oilTempRaw = bytes[12], coolantTempRaw = bytes[11])
    }

    fun fromHex(hex: String?): FrameBytes? {
        val bytes = hex?.let { parseHex(it) } ?: return null
        return extract(bytes)
    }

    private fun digit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
