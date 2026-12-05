package com.bandwa.openadb.hishare

import java.io.File
import java.util.zip.ZipFile

/**
 * 按**文件内容**判断收到的是什么，不只信后缀。
 *
 * 用户 m11094 反馈「还是没办法根据文件识别，检测到类型不符就直接拒绝」——
 * 华为分享传过来的文件名不一定可靠：可能没有后缀、可能被改名成
 * `xxx.apk.1`、也可能一张 png 却叫 `.jpg`。所以这里先看魔术字节，
 * 再看后缀，只要能确认是安装包或图片就照常处理。
 */
object HiShareFileType {
    enum class Kind { APK, IMAGE, OTHER }

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "jfif")
    private val APK_EXT = setOf("apk", "apks", "xapk")

    fun detect(file: File): Kind {
        val head = readHead(file, 512)
        val ext = file.name.substringAfterLast('.', "").lowercase()

        // 1) 后缀就是安装包，且确实是 zip（APK 是 zip 容器）
        if (ext in APK_EXT && isZip(head)) return Kind.APK

        // 2) 后缀是图片，且魔术字节对得上 —— 不要求后缀与内容一致（png 存成 .jpg 也算图片）
        if (ext in IMAGE_EXT && isImageMagic(head)) return Kind.IMAGE

        // 3) 后缀不可靠时按内容判：zip 且里面有 AndroidManifest.xml 就是安装包
        if (isZip(head) && looksLikeApk(file)) return Kind.APK

        // 4) 纯看魔术字节是不是图片
        if (isImageMagic(head)) return Kind.IMAGE

        return Kind.OTHER
    }

    /** 给日志用：`504b0304(PK..)` 这种，方便一眼看出真实类型。 */
    fun headHex(file: File, count: Int = 8): String {
        val bytes = readHead(file, count)
        if (bytes.isEmpty()) return "(空)"
        val hex = bytes.joinToString("") { "%02x".format(it) }
        val ascii = bytes.joinToString("") { b ->
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) c.toChar().toString() else "."
        }
        return "$hex($ascii)"
    }

    private fun readHead(file: File, count: Int): ByteArray =
        runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(count)
                val n = input.read(buf)
                if (n <= 0) ByteArray(0) else buf.copyOf(n)
            }
        }.getOrDefault(ByteArray(0))

    private fun isZip(head: ByteArray): Boolean {
        // "PK\x03\x04" 普通 zip、"PK\x05\x06" 空档、"PK\x07\x08" 分卷
        if (head.size < 4) return false
        if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) return false
        return (head[2].toInt() == 3 && head[3].toInt() == 4) ||
            (head[2].toInt() == 5 && head[3].toInt() == 6) ||
            (head[2].toInt() == 7 && head[3].toInt() == 8)
    }

    private fun isImageMagic(head: ByteArray): Boolean {
        if (head.size < 3) return false
        fun at(i: Int) = head[i].toInt() and 0xFF

        // JPEG: FF D8 FF
        if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return true
        // PNG: 89 50 4E 47
        if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47) return true
        // GIF: GIF8
        if (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46) return true
        // BMP: BM
        if (at(0) == 0x42 && at(1) == 0x4D) return true
        // WEBP: RIFF....WEBP
        if (head.size >= 12 &&
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
            at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50
        ) {
            return true
        }
        // HEIC/HEIF/AVIF: ....ftyp + 品牌
        if (head.size >= 12 && at(4) == 0x66 && at(5) == 0x74 && at(6) == 0x79 && at(7) == 0x70) {
            val brand = String(byteArrayOf(head[8], head[9], head[10], head[11]), Charsets.US_ASCII)
            if (brand.startsWith("hei") || brand.startsWith("mif") ||
                brand.startsWith("mif1") || brand.startsWith("avif") || brand.startsWith("msf1")
            ) {
                return true
            }
        }
        return false
    }

    /** zip 里有没有 `AndroidManifest.xml`（APK 的最小必要条件）。 */
    private fun looksLikeApk(file: File): Boolean =
        runCatching {
            ZipFile(file).use { zip ->
                zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.dex") != null
            }
        }.getOrDefault(false)
}
