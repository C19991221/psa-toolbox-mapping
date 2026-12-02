package com.bandwa.openadb.util.tbox

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LocalAdbClientTest {

    @Test
    fun `encode cnxn produces golden little endian bytes`() {
        val packet = AdbProtocol.encode(
            AdbProtocol.CMD_CNXN,
            AdbProtocol.VERSION,
            AdbProtocol.DEFAULT_MAX_DATA,
            AdbProtocol.HOST_PAYLOAD,
        )

        val expectedHeader = byteArrayOf(
            0x43, 0x4e, 0x58, 0x4e, // 'CNXN' little-endian
            0x00, 0x00, 0x00, 0x01, // version 0x01000000
            0x00, 0x10, 0x00, 0x00, // maxdata 4096
            0x07, 0x00, 0x00, 0x00, // payload length 7
            0x00, 0x00, 0x00, 0x00, // checksum 固定 0
            0xbc.toByte(), 0xb1.toByte(), 0xa7.toByte(), 0xb1.toByte(), // magic = ~0x4e584e43
        )
        assertArrayEquals(expectedHeader, packet.copyOfRange(0, AdbProtocol.HEADER_SIZE))
        assertArrayEquals(AdbProtocol.HOST_PAYLOAD, packet.copyOfRange(AdbProtocol.HEADER_SIZE, packet.size))
        assertEquals(7, AdbProtocol.HOST_PAYLOAD.size)
    }

    @Test
    fun `decode header round trips all fields`() {
        val payload = "uid=0\n".toByteArray(StandardCharsets.US_ASCII)
        val packet = AdbProtocol.encode(AdbProtocol.CMD_WRTE, 7, 3, payload)

        val header = AdbProtocol.decodeHeader(packet)
        assertEquals(AdbProtocol.CMD_WRTE, header.command)
        assertEquals(7, header.arg0)
        assertEquals(3, header.arg1)
        assertEquals(payload.size, header.dataLength)
        assertEquals(0, header.dataChecksum)
        assertTrue(header.isValid)
        assertEquals("WRTE", header.commandName())
    }

    @Test
    fun `decode header rejects short buffer`() {
        try {
            AdbProtocol.decodeHeader(ByteArray(10))
            fail("应当抛出 IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("header too short"))
        }
    }

    @Test
    fun `magic must invert command`() {
        val good = AdbProtocol.decodeHeader(AdbProtocol.encode(AdbProtocol.CMD_OKAY, 1, 2))
        assertTrue(good.isValid)

        val corrupted = good.copy(magic = 0x12345678)
        assertTrue(!corrupted.isValid)
    }

    @Test
    fun `checksum sums unsigned bytes`() {
        assertEquals(0, AdbProtocol.checksum(ByteArray(0)))
        assertEquals(0x1FE, AdbProtocol.checksum(byteArrayOf(0xFF.toByte(), 0xFF.toByte())))
    }

    @Test
    fun `connect sends cnxn host banner and accepts cnxn reply`() {
        val channel = ScriptedChannel(deviceCnxn())
        val client = LocalAdbClient(channel)

        client.connect()

        assertTrue(client.isConnected)
        val sent = AdbProtocol.decodeHeader(channel.writes.first())
        assertEquals(AdbProtocol.CMD_CNXN, sent.command)
        assertEquals(AdbProtocol.VERSION, sent.arg0)
        assertEquals(AdbProtocol.DEFAULT_MAX_DATA, sent.arg1)
        assertArrayEquals(
            AdbProtocol.HOST_PAYLOAD,
            channel.writes.first().copyOfRange(AdbProtocol.HEADER_SIZE, channel.writes.first().size),
        )
    }

    @Test
    fun `connect raises authentication exception on auth packet`() {
        val auth = AdbProtocol.encode(AdbProtocol.CMD_AUTH, 1, 0)
        val client = LocalAdbClient(ScriptedChannel(auth))

        try {
            client.connect()
            fail("应当抛出 AdbAuthenticationRequiredException")
        } catch (expected: AdbAuthenticationRequiredException) {
            assertTrue(expected.message!!.contains("ro.adb.secure=1"))
        }
        assertTrue(!client.isConnected)
    }

    @Test
    fun `shell requires a connected client`() {
        val client = LocalAdbClient(ScriptedChannel())
        try {
            client.shell("id")
            fail("应当抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("not connected"))
        }
    }

    @Test
    fun `shell opens service streams write payloads and acks each packet`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "uid=0(root) gid=0(root)\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "context=u:r:su:s0\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        val output = client.shell("id")

        assertEquals("uid=0(root) gid=0(root)\ncontext=u:r:su:s0\n", output)

        val open = AdbProtocol.decodeHeader(channel.writes[1])
        assertEquals(AdbProtocol.CMD_OPEN, open.command)
        assertEquals("shell:id\u0000", payloadText(channel.writes[1]))

        // 两个 WRTE 各回一个 OKAY（local id = 1，remote id = 5）；CLSE 另有一条收尾包
        val acks = channel.writes.drop(2)
            .map { AdbProtocol.decodeHeader(it) }
            .filter { it.command == AdbProtocol.CMD_OKAY }
        assertEquals(2, acks.size)
        acks.forEach {
            assertEquals(AdbProtocol.CMD_OKAY, it.command)
            assertEquals(1, it.arg0)
            assertEquals(5, it.arg1)
        }
    }

    @Test
    fun `shell returns empty string when adbd closes without output`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        assertEquals("", client.shell("true"))
    }

    @Test
    fun `shell raises service exception on fail packet`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(
                AdbProtocol.CMD_FAIL,
                5,
                1,
                "unknown service: shell:bad".toByteArray(),
            ),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        try {
            client.shell("bad")
            fail("应当抛出 AdbServiceException")
        } catch (expected: AdbServiceException) {
            assertEquals("shell", expected.service)
            assertTrue(expected.message!!.contains("unknown service"))
        }
    }

    @Test
    fun `shell raises connection closed before clse`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "partial".toByteArray()),
            // 没有 CLSE，EOF
        )
        val client = LocalAdbClient(channel)
        client.connect()

        try {
            client.shell("id")
            fail("应当抛出 AdbConnectionClosedException")
        } catch (expected: AdbConnectionClosedException) {
            assertTrue(expected.message!!.contains("connection closed"))
        }
    }

    /** 按 arg1 == localId 分派：外来通道的残留 WRTE/CLSE 必须被忽略。 */
    @Test
    fun `shell ignores leftover packets from previous channel`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            // id 通道（localId=1）：正常收尾
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "uid=2000(shell)\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
            // id 通道的残留包
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "stale\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
            // su 通道（localId=2）：真实响应
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 6, 2),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 6, 2, "uid=0(root)\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 6, 2),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        assertEquals("uid=2000(shell)\n", client.shell("id"))

        val writesBefore = channel.writes.size
        assertEquals("uid=0(root)\n", client.shell("su 0 sh -c 'id'"))

        // 残包不应被确认：只为本通道那一个 WRTE 回 OKAY(localId=2, remoteId=6)
        val acks = channel.writes.drop(writesBefore)
            .map { AdbProtocol.decodeHeader(it) }
            .filter { it.command == AdbProtocol.CMD_OKAY }
        assertEquals(1, acks.size)
        assertEquals(2, acks[0].arg0)
        assertEquals(6, acks[0].arg1)
    }

    @Test
    fun `shell does not end on clse for another channel`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            // localId=1 的 shell，先收到别的通道（arg1=7）的 CLSE
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 9, 7),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "ok\n".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        assertEquals("ok\n", client.shell("echo ok"))
    }

    @Test
    fun `shell ignores fail packet for another channel`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(AdbProtocol.CMD_FAIL, 5, 7, "unknown service".toByteArray()),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_CLSE, 5, 1),
        )
        val client = LocalAdbClient(channel)
        client.connect()

        assertEquals("", client.shell("true"))
    }

    /** 读超时/断链后连接可能残留半包，复用会再次串线：shell 必须关闭连接，由上层重连。 */
    @Test
    fun `shell closes connection after read error`() {
        val channel = ScriptedChannel(
            deviceCnxn(),
            AdbProtocol.encode(AdbProtocol.CMD_OKAY, 5, 1),
            AdbProtocol.encode(AdbProtocol.CMD_WRTE, 5, 1, "partial".toByteArray()),
            // 没有 CLSE，EOF ⇒ 读错误
        )
        val client = LocalAdbClient(channel)
        client.connect()

        try {
            client.shell("id")
            fail("应当抛出 AdbConnectionClosedException")
        } catch (expected: AdbConnectionClosedException) {
            // 预期
        }

        assertTrue("读错误后连接应被毒化", !client.isConnected)
        try {
            client.shell("id")
            fail("连接已关闭，应当抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("not connected"))
        }
    }

    /** 单包 payload 不得超过 adbd 声明的 maxdata；超长要在发 OPEN 前报错，而非被静默断开。 */
    @Test
    fun `shell rejects open payload larger than adbd maxdata`() {
        val channel = ScriptedChannel(deviceCnxn(maxData = 512))
        val client = LocalAdbClient(channel)
        client.connect()

        try {
            client.shell("x".repeat(2_000))
            fail("应当抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("too long"))
            assertTrue(expected.message!!.contains("maxdata"))
        }

        // 命令被本地拒绝，未发出 OPEN，连接仍可用
        assertTrue(client.isConnected)
        assertEquals(1, channel.writes.size)
    }

    private fun deviceCnxn(maxData: Int = AdbProtocol.DEFAULT_MAX_DATA): ByteArray = AdbProtocol.encode(
        AdbProtocol.CMD_CNXN,
        AdbProtocol.VERSION,
        maxData,
        "device::ro.product.name=test;ro.product.model=test;\u0000".toByteArray(),
    )

    private fun payloadText(packet: ByteArray): String =
        String(
            packet,
            AdbProtocol.HEADER_SIZE,
            packet.size - AdbProtocol.HEADER_SIZE,
            StandardCharsets.US_ASCII,
        )

    // 按脚本返回预置 ADB 包的内存 channel；writes 记录客户端发出的包。
    private class ScriptedChannel(vararg packets: ByteArray) : AdbChannel, Closeable {

        private val incoming = ArrayDeque(packets.toList())
        private var current = ByteArray(0)
        private var offset = 0
        private var closed = false

        val writes = mutableListOf<ByteArray>()

        @Synchronized
        override fun readExactly(size: Int): ByteArray? {
            if (size == 0) return ByteArray(0)
            val result = ByteArrayOutputStream(size)
            while (result.size() < size) {
                if (offset >= current.size) {
                    if (incoming.isEmpty()) {
                        return if (result.size() == 0) null else throw IOException(
                            "channel EOF after ${result.size()}B, expected ${size}B",
                        )
                    }
                    current = incoming.removeFirst()
                    offset = 0
                }
                val take = minOf(size - result.size(), current.size - offset)
                result.write(current, offset, take)
                offset += take
            }
            return result.toByteArray()
        }

        @Synchronized
        override fun write(bytes: ByteArray) {
            if (closed) throw IOException("channel closed")
            writes += bytes.copyOf()
        }

        override fun setReadTimeout(millis: Int) {
            // 内存 channel 不实现超时；脚本数据是确定性的
        }

        @Synchronized
        override fun close() {
            closed = true
        }
    }
}
