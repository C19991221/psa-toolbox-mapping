package com.bandwa.openadb.util.tbox

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import com.bandwa.openadb.util.ADBControl
import com.bandwa.openadb.util.ShellUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

    /** 通过无线 ADB + `su 0 sh -c` 启动 root 代理，轮询其 state 文件并暴露 StateFlow。 */
object TboxRootProxyManager {

    /** 根代理状态，UI 直接收集该 StateFlow。 */
    sealed interface State {
        object Idle : State

        data class Starting(val step: String) : State

        data class Connected(
            val frame: FrameBytes? = null,
        ) : State

        data class Error(val message: String) : State
    }

    private const val TAG = "TboxRootProxy"

    private const val ASSET_NAME = "tboxproxyd"
    private const val STAGED_BINARY = "/data/local/tmp/.tboxproxyd"
    private const val PROXY_BASENAME = ".tboxproxyd"
    private const val PROXY_LOG = "/data/local/tmp/.tboxproxyd.log"
    private const val STATE_FILE_NAME = "tbox_oil_state"

    private const val PROP_ADB_TCP_PORT = "service.adb.tcp.port"
    private const val DEFAULT_ADB_PORT = 5555

    // 真车 5s 偏紧、仿真更慢，放宽到 8s。
    private const val ADB_OPEN_WAIT_MS = 8_000L
    private const val PROXY_STATE_WAIT_MS = 8_000L

    // 状态文件 ts 新鲜窗口；可作为代理存活的判据。
    internal const val STATE_FRESH_MAX_AGE_MS = 5_000L

    // 状态文件协议版本：低于该值视为旧代理，需重新部署（launch 脚本会先杀旧进程）。
    internal const val MIN_SUPPORTED_STATE_VERSION = 3

    // 默认关闭：app uid=1000 无 su 权限，关掉无线 ADB 后无法再杀代理，会残留进程。
    internal var autoCloseWirelessAdbAfterLaunch: Boolean = false

    private const val POLL_INTERVAL_MS = 500L
    private const val PROXY_ALIVE_CHECK_TICKS = 20 // 约 10s 检查一次进程

    // 连续确认“代理不存在”的次数，达到后判定退出（10s/次）。
    internal const val GONE_CONFIRM_CHECKS = 2

    // 探测脚本结束哨兵，证明通道跑通。
    internal const val PROBE_DONE_MARK = "__probe_done__"

    // 镜像无 pidof 时输出的标记，表示“未知”而非“不存在”。
    internal const val PROBE_NO_PIDOF_CMD = "__nopidof__"
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 1_500L

    // 车机上 TBOX bus 地址文件；root shell 读取后补全成完整 bus 地址。
    private const val TBOX_ADDRESS_FILE = "/tbox/.default-msgbus-session-address"

    // AVD 仿真 bus socket；真车走 /tbox 地址文件。
    private const val AVD_BUS_SOCKET = "/data/local/tmp/dbus.sock"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bootstrapGuard = AtomicBoolean(false)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<State>(State.Idle)

    val state: StateFlow<State> = _state.asStateFlow()

    private var pollJob: Job? = null

    @Volatile private var activePort: Int = DEFAULT_ADB_PORT
    @Volatile private var originalTcpPort: String = ""
    @Volatile private var adbOpenedByUs: Boolean = false
    @Volatile private var sessionActive: Boolean = false
    @Volatile private var stopRequested: Boolean = false

    private var stopJob: Job? = null

    /** 页面进入时启动 root 代理；每次页面会话只执行一次。 */
    fun ensureStarted(context: Context) {
        val appContext = context.applicationContext
        if (!bootstrapGuard.compareAndSet(false, true)) return
        stopRequested = false

        val previousStop = stopJob
        scope.launch {
            previousStop?.join()
            mutex.withLock {
                if (stopRequested) return@withLock
                try {
                    bootstrap(appContext)
                } catch (t: Throwable) {
                    Log.e(TAG, "root proxy init failed", t)
                    _state.value = State.Error(readable(t))
                }
            }
        }
    }

    fun stopAndRestore(context: Context) {
        stopRequested = true
        bootstrapGuard.set(false)

        stopJob = scope.launch {
            mutex.withLock {
                pollJob?.cancel()
                pollJob = null

                if (!sessionActive) {
                    deleteStateFiles(context)
                    _state.value = State.Idle
                    return@withLock
                }

                val port = activePort
                val openedByUs = adbOpenedByUs
                var client: LocalAdbClient? = null
                try {
                    client = LocalAdbClient(
                        port = port,
                        connectTimeoutMs = 1_500,
                        readTimeoutMs = 5_000,
                    )
                    client.connect()
                } catch (t: Throwable) {
                    Log.i(TAG, "cannot connect 127.0.0.1:$port while stopping (already closed?): ${readable(t)}")
                    client?.close()
                    client = null
                }

                restoreAdbState(
                    client = client,
                    originalTcpPort = originalTcpPort,
                    openedByUs = openedByUs,
                )
                client?.close()

                deleteStateFiles(context)

                adbOpenedByUs = false
                sessionActive = false
                _state.value = State.Idle
                Log.i(
                    TAG,
                    if (openedByUs) {
                        "diagnostics page closed: proxy stopped, temporary wireless ADB restored"
                    } else {
                        "diagnostics page closed: proxy stopped (adbd not restarted)"
                    },
                )
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun bootstrap(context: Context) {
        val stateFile = stateFile(context)
        val reading = readState(stateFile)
        val now = System.currentTimeMillis()
        val freshOk = reading?.ok == true && isProxyStateUsable(reading, now)

        if (isProxyAlive(context) && freshOk) {
            Log.i(TAG, "proxy already running (fresh state), skip elevation")
            val current = reading!!
            _state.value = State.Connected(
                frame = TboxFrameBytes.fromHex(current.frameHex),
            )
            startPolling(stateFile)
            return
        }

        if (isProxyAlive(context)) {
            // 旧进程由 launch 脚本以 root 杀掉；这里只清旧状态文件，避免被 waitForStateFile 骗过。
            Log.i(
                TAG,
                "proxy process alive but state stale (ts=${reading?.timestampMillis}), restart proxy",
            )
        } else if (stateFile.exists()) {
            Log.i(TAG, "clear stale state file: ${stateFile.absolutePath}")
        }
        deleteStateFiles(context)

        var lastFailure: RootProxyFailure? = null
        var attemptsUsed = 0
        for (attempt in 1..MAX_ATTEMPTS) {
            attemptsUsed = attempt
            try {
                elevateAndLaunch(context, stateFile)
                return
            } catch (e: RootProxyFailure) {
                lastFailure = e
                Log.w(
                    TAG,
                    "root proxy failed (attempt $attempt/$MAX_ATTEMPTS, stage=${e.stage}): ${e.message}",
                )
                if (!shouldRetry(e, attempt)) break
                delay(RETRY_DELAY_MS)
            }
        }

        val failureMessage = lastFailure?.message ?: "root proxy failed to start"
        _state.value = State.Error(
            if (attemptsUsed > 1) {
                "root proxy failed after $attemptsUsed attempts: $failureMessage"
            } else {
                failureMessage
            },
        )
        bootstrapGuard.set(false)
    }

    private suspend fun elevateAndLaunch(context: Context, stateFile: File) {
        val startedAtMillis = System.currentTimeMillis()
        sessionActive = true
        originalTcpPort = getProp(PROP_ADB_TCP_PORT)
        var adbPort = originalTcpPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_ADB_PORT
        activePort = adbPort
        adbOpenedByUs = false

        var success = false
        var adbClient: LocalAdbClient? = null
        var access: RootAccess? = null

        try {
            _state.value = State.Starting("检查无线 ADB（端口 $adbPort）…")
            adbClient = tryConnect(adbPort, 1_500)

            if (adbClient == null) {
                _state.value = State.Starting("开启无线 ADB…")
                val openError = ADBControl.openADB()
                if (openError != null) {
                    throw RootProxyFailure(
                        "open wireless ADB failed: $openError",
                        retryable = true,
                        stage = "ADB",
                    )
                }
                adbOpenedByUs = true
                adbPort = DEFAULT_ADB_PORT
                activePort = adbPort

                adbClient = waitForPort(adbPort, ADB_OPEN_WAIT_MS)
                    ?: throw RootProxyFailure(
                        "wireless ADB port $DEFAULT_ADB_PORT not ready within ${ADB_OPEN_WAIT_MS}ms; enable it first",
                        retryable = true,
                        stage = "ADB",
                    )
            }

            _state.value = State.Starting("检查 root 权限（su）…")
            access = detectRootAccess(adbPort, adbClient)
            adbClient = null

            Log.i(TAG, "elevation: su 0 sh -c (no adb root, adbd not restarted)")

            _state.value = State.Starting("部署 root 代理…")
            val binary = stageBinary(context)
            val busAddress = resolveBusAddress()
            val launchOutput = try {
                shellAsRoot(
                    access = access,
                    script = buildLaunchCommand(binary, stateFile, busAddress),
                    timeoutMs = 15_000,
                )
            } catch (e: IOException) {
                throw RootProxyFailure(
                    "deploy proxy via root shell failed: ${readable(e)}",
                    retryable = false,
                    stage = "DEPLOY",
                )
            }
            Log.i(TAG, "proxy launch output: ${launchOutput.trim()}")

            if (!waitForStateFile(stateFile, PROXY_STATE_WAIT_MS)) {
                throw RootProxyFailure(
                    "proxy did not write state file. ${proxyLogHint()}",
                    retryable = true,
                    stage = "STATE",
                )
            }

            closeWirelessAdbAfterLaunch(access, startedAtMillis)

            _state.value = State.Starting("root 代理已启动，等待 TBOX D-Bus 帧…")
            startPolling(stateFile)
            success = true
        } finally {
            adbClient?.close()

            // 仅恢复本次会话临时开启的无线 ADB。
            if (!success) {
                val cleanup = access
                if (cleanup != null || adbOpenedByUs) {
                    restoreAdbState(
                        client = cleanup?.client,
                        originalTcpPort = originalTcpPort,
                        openedByUs = adbOpenedByUs,
                    )
                }
                sessionActive = false
            }
            access?.client?.close()
        }
    }

    private fun tryConnect(port: Int, timeoutMs: Int): LocalAdbClient? {
        val client = LocalAdbClient(
            port = port,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = 5_000,
        )
        return try {
            client.connect()
            client
        } catch (e: Exception) {
            Log.d(TAG, "connect ADB port $port failed: ${readable(e)}")
            client.close()
            null
        }
    }

    private suspend fun waitForPort(port: Int, timeoutMs: Long): LocalAdbClient? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            tryConnect(port, 1_000)?.let { return it }
            delay(300)
        }
        return null
    }

    private class RootAccess(
        val client: LocalAdbClient,
    )

    // 探测 root 通道：只信 sentinel 之间的 uid=0；缺 sentinel 视为通道错位，重连重试一次。
    private suspend fun detectRootAccess(adbPort: Int, initial: LocalAdbClient): RootAccess {
        var client = initial

        fun reconnect() {
            client.close()
            client = tryConnect(adbPort, 1_500)
                ?: throw RootProxyFailure(
                    "cannot re-establish wireless ADB after root probe (port $adbPort)",
                    retryable = false,
                    stage = "SU",
                )
        }

        var lastOutput = ""
        var lastError: IOException? = null

        repeat(2) { attempt ->
            try {
                val raw = client.shell(RootShell.probeScript("id 2>&1"), timeoutMs = 5_000)
                val inner = RootShell.extractBetween(raw)
                if (inner != null) {
                    lastOutput = inner.trim()
                    Log.i(TAG, "su probe: ${lastOutput.take(120)}")
                    if (RootShell.isRoot(lastOutput)) return RootAccess(client)
                } else {
                    lastOutput = raw.trim()
                    lastError = IOException("probe output missing sentinel (channel mismatch)")
                    Log.w(TAG, "root probe output mismatch: ${raw.trim().take(160)}")
                }
            } catch (e: IOException) {
                lastOutput = e.message.orEmpty()
                lastError = e
                Log.w(TAG, "root probe command failed: ${readable(e)}")
            }
            if (attempt == 0) reconnect()
        }

        throw RootProxyFailure(
            "root elevation failed: su returned no uid=0" +
                " (last output: ${lastOutput.trim().take(120)}, " +
                "error: ${lastError?.let { readable(it) } ?: "none"})",
            retryable = false,
            stage = "SU",
        )
    }

    private fun shellAsRoot(access: RootAccess, script: String, timeoutMs: Int): String =
        access.client.shell(RootShell.wrap(script), timeoutMs = timeoutMs)

    private fun stageBinary(context: Context): File {
        val target = File(context.filesDir, ASSET_NAME)
        try {
            context.assets.open(ASSET_NAME).use { input ->
                FileOutputStream(target).use { output ->
                    input.copyTo(output)
                }
            }
        } catch (e: IOException) {
            throw RootProxyFailure("extract root proxy from APK failed: ${readable(e)}", retryable = false)
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
        if (target.length() <= 0L) {
            throw RootProxyFailure("root proxy asset is empty: ${target.absolutePath}", retryable = false)
        }
        return target
    }

    private fun buildLaunchCommand(binary: File, stateFile: File, busAddress: String): String {
        val statePath = shellQuote(stateFile.absolutePath)

        return buildString {
            append("set -e\n")
    // 旧代理必须先杀，否则 cp 报 "Text file busy"，且进程会累积。
            append("pidof .tboxproxyd 2>/dev/null | xargs -r kill -9 2>/dev/null || true\n")
            append("cp ").append(shellQuote(binary.absolutePath)).append(' ').append(STAGED_BINARY).append('\n')
            append("chmod 755 ").append(STAGED_BINARY).append('\n')

            if (busAddress.isNotBlank()) {
                append("BUS=").append(shellQuote(busAddress)).append('\n')
            } else {
                append("BUS=''\n")
                append("ADDR_FILE=").append(shellQuote(TBOX_ADDRESS_FILE)).append('\n')
                append("if [ -f \"\$ADDR_FILE\" ]; then\n")
                append("  BUS=\$(head -n 1 \"\$ADDR_FILE\" 2>/dev/null | tr -d '\\r\\n')\n")
                append("  if [ -n \"\$BUS\" ]; then\n")
                append("    case \"\$BUS\" in\n")
                append("      *:*) ;;\n")
                append("      *) BUS=\"unix:path=\$BUS\" ;;\n")
                append("    esac\n")
                append("  fi\n")
                append("fi\n")
                // /tbox 地址文件偶尔不可读：从 /proc/net/unix 找 mcu 创建的 abstract
                // dbus socket（@/tmp/dbus-...，排除 dbus-volt），拼 unix:abstract=...
                append("if [ -z \"\$BUS\" ]; then\n")
                append("  ABSTRACT=\$(grep -a '@/tmp/dbus-' /proc/net/unix 2>/dev/null")
                append(" | grep -av 'dbus-volt' | head -n 1 | sed 's/.*@//')\n")
                append("  if [ -n \"\$ABSTRACT\" ]; then BUS=\"unix:abstract=\$ABSTRACT\"; fi\n")
                append("fi\n")
            }

            append("rm -f ").append(statePath).append('\n')
            append("chmod 666 ").append(statePath).append(" 2>/dev/null || true\n")
            // setsid：让代理脱离 adbd 的会话；env 只把 LD_LIBRARY_PATH 传给 32 位代理，
            // 64 位的 setsid/env 不会继承该变量（否则会加载到 32 位 liblog）。
            append("(setsid env LD_LIBRARY_PATH=/system/lib ").append(STAGED_BINARY)
                .append(" \"\$BUS\" ").append(statePath)
                .append(" > ").append(PROXY_LOG).append(" 2>&1 < /dev/null &)\n")
            append("sleep 0.3\n")
            append("ps -A -o PID,ARGS 2>/dev/null | grep '[.]tboxproxyd' || true\n")
        }
    }

    private fun resolveBusAddress(): String {
        if (canConnectUnixSocket(AVD_BUS_SOCKET)) {
            Log.i(TAG, "use AVD TBOX bus: $AVD_BUS_SOCKET")
            return "unix:path=$AVD_BUS_SOCKET"
        }
        return ""
    }

    private fun canConnectUnixSocket(path: String): Boolean {
        if (!File(path).exists()) return false
        return try {
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    private suspend fun waitForStateFile(file: File, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (file.exists() && file.length() > 0L) return true
            delay(100)
        }
        return file.exists() && file.length() > 0L
    }

    private fun restoreAdbState(
        client: LocalAdbClient?,
        originalTcpPort: String,
        openedByUs: Boolean,
    ) {
        val tcp = originalTcpPort.ifBlank { "0" }
        val script = buildString {
            append("pidof .tboxproxyd 2>/dev/null | xargs -r kill -9 2>/dev/null || true\n")
            if (openedByUs) {
                append("setprop ").append(PROP_ADB_TCP_PORT).append(' ').append(shellQuote(tcp)).append('\n')
                append("setprop ctl.restart adbd\n")
            }
        }

        if (client != null && client.isConnected) {
            try {
                client.shell(RootShell.wrap(script), timeoutMs = 5_000)
                Log.i(
                    TAG,
                    if (openedByUs) "stopped proxy via root shell and restored wireless ADB (tcp=$tcp)"
                    else "stopped proxy via root shell (adbd not restarted)",
                )
            } catch (e: Exception) {
            // ctl.restart adbd 会打断当前 shell，属预期。
                Log.i(TAG, "connection dropped while stopping (expected): ${readable(e)}")
            }
            return
        }

        if (openedByUs) {
            val closeError = ADBControl.closeADB()
            if (closeError == null) {
                Log.w(TAG, "cannot connect ADB to stop proxy, closing wireless ADB via ADBControl (tcp=$tcp)")
            } else {
                Log.w(TAG, "close wireless ADB failed: $closeError")
            }
        } else {
            Log.w(TAG, "skip proxy cleanup: ADB not connected (proxy may remain)")
        }
    }

    private fun startPolling(stateFile: File) {
        if (pollJob?.isActive == true) return

        pollJob = scope.launch {
            var tick = 0
            var lastReportedMessage = ""
            var failedReads = 0
        // 仅当状态文件不新鲜且通道明确报“不存在”时才累加；通道异常不累加也不清零。
            var goneChecks = 0

            while (isActive) {
                val now = System.currentTimeMillis()
                val reading = readState(stateFile)

                if (reading != null && reading.ok) {
                    failedReads = 0
        // 仅在状态新鲜时清零死亡计数，避免旧 ok=1 状态让探测永远累计不到阈值。
                    if (isStateFresh(reading.timestampMillis, now)) goneChecks = 0
                    lastReportedMessage = ""
                    _state.value = State.Connected(
                        frame = TboxFrameBytes.fromHex(reading.frameHex),
                    )
                } else if (reading != null) {
                    failedReads = 0
                    if (isStateFresh(reading.timestampMillis, now)) goneChecks = 0
                    // 诊断态（ok=0）：代理活着但还没收到合法帧，必须展示代理写入的诊断 msg
                    // （comdata len=/bad-argtype/signals/connected mcu=0），不能被“进程已退出”覆盖。
                    val message = reading.message.ifBlank { "等待 D-Bus 信号" }
                    when {
                        message.contains("Failed", ignoreCase = true) ||
                            message.contains("拒绝", ignoreCase = true) ||
                            message.contains("No such", ignoreCase = true) ||
                            message.contains("no bus address", ignoreCase = true) ||
                            message.contains("does not contain", ignoreCase = true) -> {
                            if (message != lastReportedMessage) {
                                _state.value = State.Error("root 代理无法读取 TBOX D-Bus：$message")
                                lastReportedMessage = message
                            }
                        }

                        else -> {
                            val step = when (message) {
                                "connected" -> "已连接 TBOX D-Bus，等待 MCU 上报帧"
                                "connecting" -> "正在连接 TBOX D-Bus…"
                                "disconnected" -> "D-Bus 断开，正在重连…"
                                else -> message
                            }
                            _state.value = State.Starting("root 代理：$step")
                        }
                    }
                } else {
                    failedReads += 1
                    if (failedReads == 4) {
                        Log.w(TAG, "state file unreadable 4 times, keep checking proxy and root channel")
                    }
                }

                tick += 1
                if (tick % PROXY_ALIVE_CHECK_TICKS == 0) {
                    // 每约 10s 检查一次：状态文件新鲜就视为存活（不论 ok），
                    // 否则用 root 通道探测进程；连续 GONE_CONFIRM_CHECKS 次确认不存在才报错。
                    val checkNow = System.currentTimeMillis()
                    val current = readState(stateFile)
                    val stateActive = current != null &&
                        isStateFresh(current.timestampMillis, checkNow)
                    if (stateActive) {
                        goneChecks = 0
                    } else {
                        val probe = probeRootProcess()
                        if (shouldReportProxyGone(stateActive, probe, goneChecks + 1)) {
                            Log.w(
                                TAG,
                                "proxy process confirmed gone (${goneChecks + 1}/$GONE_CONFIRM_CHECKS), reporting no response",
                            )
                            _state.value = State.Error(
                                "root 代理无响应（状态未知）。${proxyLogHint()}",
                            )
                            return@launch
                        }
                        when (probe) {
                            PidProbe.ABSENT -> {
                                goneChecks += 1
                                Log.w(
                                    TAG,
                                    "proxy probe: gone ($goneChecks/$GONE_CONFIRM_CHECKS)",
                                )
                            }

                            PidProbe.ALIVE -> {
                                goneChecks = 0
                                Log.i(TAG, "proxy probe: alive (state stale, diagnostic state expected)")
                            }

                            PidProbe.UNKNOWN -> {
                                Log.w(TAG, "proxy probe: unknown (channel unavailable), keep alive")
                            }
                        }
                    }
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }

    internal data class ProxyReading(
        val timestampMillis: Long,
        val ok: Boolean,
        val rawValue: Int,
        val frameLength: Int,
        val message: String,
        val signalCount: Int = 0,
        val comdataCount: Int = 0,
        val stateVersion: Int = 0, // 旧代理不写 `ver=`，解析为 0。
        val frameHex: String? = null,
    )

    // 解析状态文件；缺 raw/len 视为不可用，返回 null。
    private fun readState(file: File): ProxyReading? {
        val text = try {
            if (!file.exists()) return null
            file.readText()
        } catch (t: Throwable) {
            return null
        }
        return parseStateText(text)
    }

    internal fun parseStateText(text: String): ProxyReading? {
        if (text.isBlank()) return null

        val line = text.lineSequence().lastOrNull { it.isNotBlank() } ?: return null
        val messageIndex = line.indexOf(" msg=")
        val head = if (messageIndex >= 0) line.substring(0, messageIndex) else line
        val message = if (messageIndex >= 0) line.substring(messageIndex + " msg=".length) else ""

        val fields = HashMap<String, String>()
        for (token in head.split(' ')) {
            val equals = token.indexOf('=')
            if (equals > 0) {
                fields[token.substring(0, equals)] = token.substring(equals + 1)
            }
        }

        val raw = fields["raw"]?.toIntOrNull() ?: return null
        val length = fields["len"]?.toIntOrNull() ?: return null
        val timestamp = fields["ts"]?.toLongOrNull() ?: 0L
        val frameHex = fields["hex"]?.takeIf { value ->
            TboxFrameBytes.parseHex(value) != null
        }
        return ProxyReading(
            timestampMillis = timestamp,
            ok = fields["ok"] == "1",
            rawValue = raw,
            frameLength = length,
            message = message.trim(),
            signalCount = fields["sigs"]?.toIntOrNull() ?: 0,
            comdataCount = fields["comdata"]?.toIntOrNull() ?: 0,
            stateVersion = fields["ver"]?.toIntOrNull() ?: 0,
            frameHex = frameHex,
        )
    }

    // 存活判据：state 文件可用（ver≥3 且新鲜）或 root 通道 pidof 返回 ALIVE。
    private suspend fun isProxyAlive(context: Context): Boolean {
        // 状态文件新鲜即可证明存活，不要求 ok=1：诊断态同样活着，否则会被误判死亡并重复部署。
        val stateReading = readState(File(context.filesDir, STATE_FILE_NAME))
        val now = System.currentTimeMillis()
        val stateAlive = isProxyStateUsable(stateReading, now)
        if (stateAlive) {
            Log.d(TAG, "isProxyAlive: stateFile=true (ver=${stateReading?.stateVersion}, ok not required)")
            return true
        }
        if (stateReading != null && isStateFresh(stateReading.timestampMillis, now)) {
            Log.i(
                TAG,
                "state version too old (ver=${stateReading.stateVersion}, need $MIN_SUPPORTED_STATE_VERSION), restarting proxy",
            )
        }
        val pidProbe = probeRootProcess()
        Log.d(TAG, "isProxyAlive: stateFile=false pid=$pidProbe")
        return pidProbe == PidProbe.ALIVE
    }

    private suspend fun probeRootProcess(): PidProbe {
        val client = withContext(Dispatchers.IO) { tryConnect(activePort, 1_500) }
            ?: return PidProbe.UNKNOWN
        return try {
            val script = buildString {
                append("command -v pidof >/dev/null 2>&1 || echo ").append(PROBE_NO_PIDOF_CMD).append('\n')
                append("pidof ").append(PROXY_BASENAME).append(" 2>/dev/null\n")
                append("pidof ").append(ASSET_NAME).append(" 2>/dev/null\n")
                append("echo ").append(PROBE_DONE_MARK).append('\n')
            }
            val output = withContext(Dispatchers.IO) {
                client.shell(RootShell.wrap(script), timeoutMs = 4_000)
            }
            parseProbeOutput(output)
        } catch (e: Exception) {
            Log.w(TAG, "probe proxy via ADB failed: ${readable(e)}")
            PidProbe.UNKNOWN
        } finally {
            client.close()
        }
    }

    private fun proxyLogHint(): String {
        val text = try {
            val file = File(PROXY_LOG)
            if (!file.exists() || !file.canRead()) return ""
            file.readLines().takeLast(3).joinToString(" ").trim()
        } catch (t: Throwable) {
            return ""
        }
        if (text.isBlank()) return ""
        return "proxy log: ${text.take(240)}"
    }

    private fun getProp(name: String): String =
        ShellUtils.exec("getprop $name").output.trim()

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun readable(t: Throwable): String {
        val message = t.message
        return if (message.isNullOrBlank()) t.javaClass.simpleName
        else "${t.javaClass.simpleName}: $message"
    }

    internal enum class PidProbe { ALIVE, ABSENT, UNKNOWN }

    // 解析 pidof 探测：有 pid=ALIVE，无 pid=ABSENT，命令/权限异常=UNKNOWN。
    internal fun parsePidProbe(exitCode: Int, output: String): PidProbe {
        if (output.contains(PROBE_NO_PIDOF_CMD)) return PidProbe.UNKNOWN
        val hasPid = output.lineSequence().any { line ->
            val token = line.trim()
            token.isNotEmpty() && token.all { it.isDigit() }
        }
        if (hasPid) return PidProbe.ALIVE
        // 命令跑通却没有任何 pid → 进程确实不存在；非 0 说明 su/pidof/shell 不可用 → 未知。
        return if (exitCode == 0) PidProbe.ABSENT else PidProbe.UNKNOWN
    }

    // 要求输出含结束哨兵才解析，避免拾取错位通道的输出。
    internal fun parseProbeOutput(output: String): PidProbe {
        if (!output.contains(PROBE_DONE_MARK)) return PidProbe.UNKNOWN
        return parsePidProbe(0, output)
    }

    internal fun shouldReportProxyGone(
        stateAlive: Boolean,
        pidProbe: PidProbe,
        consecutiveGoneChecks: Int,
        requiredChecks: Int = GONE_CONFIRM_CHECKS,
    ): Boolean = !stateAlive && pidProbe == PidProbe.ABSENT &&
        consecutiveGoneChecks >= requiredChecks

    internal fun isProxyStateUsable(reading: ProxyReading?, nowMillis: Long): Boolean =
        reading != null &&
            reading.stateVersion >= MIN_SUPPORTED_STATE_VERSION &&
            isStateFresh(reading.timestampMillis, nowMillis)

    internal fun isStateFresh(
        timestampMillis: Long,
        nowMillis: Long,
        maxAgeMs: Long = STATE_FRESH_MAX_AGE_MS,
    ): Boolean = timestampMillis > 0 && nowMillis >= timestampMillis &&
        nowMillis - timestampMillis <= maxAgeMs

    internal fun shouldRetry(
        failure: RootProxyFailure,
        attempt: Int,
        maxAttempts: Int = MAX_ATTEMPTS,
    ): Boolean = failure.retryable && attempt < maxAttempts

    internal fun shouldCloseWirelessAdb(
        openedByUs: Boolean,
        autoCloseEnabled: Boolean = autoCloseWirelessAdbAfterLaunch,
    ): Boolean = openedByUs && autoCloseEnabled

    private fun closeWirelessAdbAfterLaunch(access: RootAccess, startedAtMillis: Long) {
        if (!adbOpenedByUs) {
            Log.i(TAG, "wireless ADB not opened by us, keep as is")
            return
        }
        if (!autoCloseWirelessAdbAfterLaunch) {
            Log.i(TAG, "auto close wireless ADB disabled, keep as is")
            return
        }
        val script = buildString {
            append("setprop ").append(PROP_ADB_TCP_PORT).append(' ')
                .append(shellQuote(originalTcpPort.ifBlank { "0" })).append('\n')
            append("setprop ctl.restart adbd\n")
        }
        try {
            access.client.shell(RootShell.wrap(script), timeoutMs = 5_000)
            Log.i(
                TAG,
                "proxy ready, closed temporary wireless ADB (exposure ~${System.currentTimeMillis() - startedAtMillis}ms)",
            )
        } catch (e: Exception) {
            Log.i(TAG, "connection dropped while closing wireless ADB (expected): ${readable(e)}")
        } finally {
            adbOpenedByUs = false
        }
        if (ADBControl.isAdbWirelessEnabled()) {
            Log.w(TAG, "service.adb.tcp.port=5555 still set after close, best effort done")
        }
    }

    private fun deleteStateFiles(context: Context) {
        try {
            context.filesDir.listFiles()?.forEach { file ->
                if (file.name == STATE_FILE_NAME || file.name.startsWith("$STATE_FILE_NAME.")) {
                    if (!file.delete()) Log.w(TAG, "delete state file failed: ${file.absolutePath}")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "clear state file failed: ${readable(t)}")
        }
    }

    private fun stateFile(context: Context): File = File(context.filesDir, STATE_FILE_NAME)

    internal class RootProxyFailure(
        message: String,
        val retryable: Boolean = false,
        val stage: String = "",
    ) : Exception(message)
}
