package com.bandwa.openadb.util.tbox

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/** ADB over TCP 的最小实现：24B 包头 + payload，整数 little-endian，magic = command 按位取反。 */
object AdbProtocol {

    const val CMD_CNXN = 0x4e584e43
    const val CMD_AUTH = 0x48545541
    const val CMD_OPEN = 0x4e45504f
    const val CMD_OKAY = 0x59414b4f
    const val CMD_CLSE = 0x45534c43
    const val CMD_WRTE = 0x45545257
    const val CMD_FAIL = 0x4c494146

    const val VERSION = 0x01000000

    const val DEFAULT_MAX_DATA = 4096

    const val HEADER_SIZE = 24

    val HOST_PAYLOAD: ByteArray = "host::\u0000".toByteArray(StandardCharsets.US_ASCII)

    private val EMPTY_PAYLOAD = ByteArray(0)

    data class Header(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val dataLength: Int,
        val dataChecksum: Int,
        val magic: Int,
    ) {
        /** magic 必须等于 command 的按位取反。 */
        val isValid: Boolean get() = magic == command.inv()

        fun commandName(): String = when (command) {
            CMD_CNXN -> "CNXN"
            CMD_AUTH -> "AUTH"
            CMD_OPEN -> "OPEN"
            CMD_OKAY -> "OKAY"
            CMD_CLSE -> "CLSE"
            CMD_WRTE -> "WRTE"
            CMD_FAIL -> "FAIL"
            else -> "0x%08x".format(command)
        }
    }

    fun encode(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray = EMPTY_PAYLOAD,
    ): ByteArray {
        val packet = ByteArray(HEADER_SIZE + payload.size)
        writeLe32(packet, 0, command)
        writeLe32(packet, 4, arg0)
        writeLe32(packet, 8, arg1)
        writeLe32(packet, 12, payload.size)
        writeLe32(packet, 16, 0) // checksum：adbd 不校验，固定 0
        writeLe32(packet, 20, command.inv())
        payload.copyInto(packet, HEADER_SIZE)
        return packet
    }

    fun decodeHeader(bytes: ByteArray, offset: Int = 0): Header {
        require(offset >= 0 && offset + HEADER_SIZE <= bytes.size) {
            "ADB header too short: need ${HEADER_SIZE}B, got ${bytes.size - offset}B"
        }
        return Header(
            command = readLe32(bytes, offset),
            arg0 = readLe32(bytes, offset + 4),
            arg1 = readLe32(bytes, offset + 8),
            dataLength = readLe32(bytes, offset + 12),
            dataChecksum = readLe32(bytes, offset + 16),
            magic = readLe32(bytes, offset + 20),
        )
    }

    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (byte in payload) sum += byte.toInt() and 0xFF
        return sum
    }

    private fun writeLe32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readLe32(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF) or
            ((source[offset + 1].toInt() and 0xFF) shl 8) or
            ((source[offset + 2].toInt() and 0xFF) shl 16) or
            ((source[offset + 3].toInt() and 0xFF) shl 24)
}

/** ADB 服务端要求认证（`ro.adb.secure=1`）且本客户端没有签名密钥。 */
class AdbAuthenticationRequiredException(message: String) : IOException(message)

/** adbd 对某个 service 回了 `FAIL`。 */
class AdbServiceException(val service: String, message: String) : IOException(message)

/** 对端在操作完成前关闭连接。 */
class AdbConnectionClosedException(message: String) : IOException(message)

/** 最小 ADB over TCP 客户端：直连 127.0.0.1:5555，不依赖 host adb；提权由调用方通过 su 完成（见 RootShell）。 */
class LocalAdbClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 5555,
    private val connectTimeoutMs: Int = 3_000,
    private val readTimeoutMs: Int = 8_000,
) : Closeable {

    private companion object {
        const val MAX_PACKET_PAYLOAD = 1 shl 20
        const val MAX_SHELL_OUTPUT = 1 shl 20

        /** 单次 shell 最多容忍的残留包数；超过视为连接错位，断开让上层重连。 */
        const val MAX_FOREIGN_PACKETS = 64
    }

    private var channel: AdbChannel? = null
    private var localIdSeed = 0
    private var remoteMaxData = AdbProtocol.DEFAULT_MAX_DATA

    @Volatile
    private var connected = false

    internal constructor(channel: AdbChannel, readTimeoutMs: Int = 8_000) : this(
        host = "",
        port = 0,
        connectTimeoutMs = 0,
        readTimeoutMs = readTimeoutMs,
    ) {
        this.channel = channel
    }

    val isConnected: Boolean get() = connected

    /** 建立 TCP 连接并发送 CNXN；收到 AUTH 或非 CNXN 回复时抛异常，重复调用幂等。 */
    fun connect(timeoutMs: Int = connectTimeoutMs) {
        if (connected) return

        val current = channel ?: SocketChannel(openSocket(timeoutMs)).also { channel = it }
        try {
            current.setReadTimeout(readTimeoutMs)
            current.write(
                AdbProtocol.encode(
                    AdbProtocol.CMD_CNXN,
                    AdbProtocol.VERSION,
                    AdbProtocol.DEFAULT_MAX_DATA,
                    AdbProtocol.HOST_PAYLOAD,
                )
            )

            val deadline = System.currentTimeMillis() + readTimeoutMs
            val header = readHeader(deadline)
            when (header.command) {
                AdbProtocol.CMD_CNXN -> {
                    // adbd 返回的 maxdata 才是对端允许的包大小；保底 256，避免异常值。
                    remoteMaxData = header.arg1.coerceIn(256, AdbProtocol.DEFAULT_MAX_DATA)
                    // CNXN 的 payload 是设备 banner，必须消费掉，否则会被当成下一包头。
                    readPayload(header)
                    connected = true
                }

                AdbProtocol.CMD_AUTH -> throw AdbAuthenticationRequiredException(
                    "adbd requires auth (ro.adb.secure=1); no signing key available"
                )

                else -> throw IOException(
                    "ADB handshake failed: expected CNXN, got ${header.commandName()}"
                )
            }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /** 打开 shell：入站包 arg1 是本端 localId、arg0 是对端 remoteId；只有 arg1 匹配才处理，否则消费后忽略。 */
    @Synchronized
    fun shell(command: String, timeoutMs: Int = 10_000): String {
        val current = requireChannel()
        val localId = nextLocalId()
        val openPayload = "shell:$command\u0000".toByteArray(StandardCharsets.US_ASCII)
        // OPEN payload 不得超过 adbd 在 CNXN 里声明的 maxdata，否则部分 adbd 直接断开。
        if (openPayload.size > remoteMaxData) {
            throw IOException(
                "shell command too long: OPEN payload ${openPayload.size}B exceeds adbd maxdata ${remoteMaxData}B",
            )
        }
        current.write(AdbProtocol.encode(AdbProtocol.CMD_OPEN, localId, 0, openPayload))

        val deadline = System.currentTimeMillis() + timeoutMs
        val output = ByteArrayOutputStream()
        var remoteId = -1
        var foreignPackets = 0

        try {
            while (true) {
                val header = readHeader(deadline)
                // arg1 是本端 localId、arg0 是对端 remoteId；只有 arg1 匹配才是本通道的包。
                val mine = header.arg1 == localId
                when (header.command) {
                    AdbProtocol.CMD_OKAY -> {
                        // 正常为 0 字节；即使异常实现带 payload 也要吃掉，保持包对齐。
                        readPayload(header)
                        if (mine) {
                            remoteId = header.arg0
                        } else {
                            foreignPackets += 1
                        }
                    }

                    AdbProtocol.CMD_WRTE -> {
                        val payload = readPayload(header)
                        if (mine) {
                            if (remoteId < 0) remoteId = header.arg0
                            if (output.size() + payload.size > MAX_SHELL_OUTPUT) {
                                throw IOException("shell output exceeds ${MAX_SHELL_OUTPUT}B, aborted")
                            }
                            output.write(payload)
                            sendOkay(localId, remoteId)
                        } else {
                            foreignPackets += 1
                        }
                    }

                    AdbProtocol.CMD_CLSE -> {
                        readPayload(header)
                        if (mine) {
                            if (remoteId >= 0) trySendClse(localId, remoteId)
                            return output.toString(StandardCharsets.UTF_8.name())
                        }
                        foreignPackets += 1
                    }

                    AdbProtocol.CMD_FAIL -> {
                        val message = readPayload(header).toString(StandardCharsets.UTF_8)
                        if (mine) {
                            throw AdbServiceException(
                                "shell",
                                message.ifBlank { "adbd rejected shell request" },
                            )
                        }
                        foreignPackets += 1
                    }

                    AdbProtocol.CMD_AUTH -> throw AdbAuthenticationRequiredException(
                        "adbd requires auth after shell request (ro.adb.secure=1)"
                    )

                    else -> throw IOException(
                        "unexpected packet on shell: ${header.commandName()}"
                    )
                }

                if (foreignPackets > MAX_FOREIGN_PACKETS) {
                    throw IOException(
                        "shell received $foreignPackets foreign packets, " +
                            "connection desynced, reopening",
                    )
                }
            }
        } catch (e: AdbServiceException) {
            // 服务被拒（FAIL）不代表连接损坏，保留连接交给上层决定是否重试。
            throw e
        } catch (t: Throwable) {
            // 超时/断链/协议错位后，接收队列里可能残留半包或他通道包，继续复用连接会再次串线。
            close()
            throw t
        }
    }

    override fun close() {
        connected = false
        try {
            channel?.close()
        } catch (_: Throwable) {
        }
        channel = null
    }

    private fun openSocket(timeoutMs: Int): Socket {
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = readTimeoutMs
        return socket
    }

    private fun requireChannel(): AdbChannel {
        if (!connected) throw IOException("ADB not connected")
        return channel ?: throw IOException("ADB channel closed")
    }

    private fun nextLocalId(): Int {
        localIdSeed += 1
        if (localIdSeed <= 0) localIdSeed = 1
        return localIdSeed
    }

    private fun readHeader(deadline: Long): AdbProtocol.Header {
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0) throw IOException("ADB read timeout (${readTimeoutMs}ms)")
        val current = channel ?: throw AdbConnectionClosedException("ADB channel closed")
        current.setReadTimeout(remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

        val bytes = current.readExactly(AdbProtocol.HEADER_SIZE)
            ?: throw AdbConnectionClosedException("ADB connection closed")
        val header = AdbProtocol.decodeHeader(bytes)
        if (!header.isValid) {
            throw IOException(
                "ADB bad magic: ${header.commandName()} magic=0x%08x".format(header.magic)
            )
        }
        if (header.dataLength < 0 || header.dataLength > MAX_PACKET_PAYLOAD) {
            throw IOException("invalid ADB packet length: ${header.dataLength}")
        }
        return header
    }

    private fun readPayload(header: AdbProtocol.Header): ByteArray {
        if (header.dataLength == 0) return ByteArray(0)
        val current = channel ?: throw AdbConnectionClosedException("ADB channel closed")
        return current.readExactly(header.dataLength)
            ?: throw AdbConnectionClosedException(
                "connection closed while reading payload (expected ${header.dataLength}B)"
            )
    }

    private fun sendOkay(localId: Int, remoteId: Int) {
        val current = channel ?: return
        try {
            current.write(AdbProtocol.encode(AdbProtocol.CMD_OKAY, localId, remoteId))
        } catch (_: IOException) {
        }
    }

    private fun trySendClse(localId: Int, remoteId: Int) {
        val current = channel ?: return
        try {
            current.write(AdbProtocol.encode(AdbProtocol.CMD_CLSE, localId, remoteId))
        } catch (_: IOException) {
        }
    }
}

// 最小字节通道抽象，便于单测注入脚本化响应。
internal interface AdbChannel : Closeable {
    /** 精确读取 size 字节；流起始即 EOF 返回 null，读到一半 EOF 抛 IOException。 */
    fun readExactly(size: Int): ByteArray?

    fun write(bytes: ByteArray)

    fun setReadTimeout(millis: Int)
}

private class SocketChannel(private val socket: Socket) : AdbChannel {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()

    override fun readExactly(size: Int): ByteArray? {
        if (size == 0) return ByteArray(0)
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(buffer, offset, size - offset)
            if (read < 0) {
                if (offset == 0) return null
                throw IOException("ADB connection closed after ${offset}B of ${size}B")
            }
            if (read == 0) continue
            offset += read
        }
        return buffer
    }

    override fun write(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    override fun setReadTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    override fun close() {
        socket.close()
    }
}
