package com.bandwa.openadb.hishare

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

/**
 * 进程级单例：拉起 Rust 协议层、上报网卡。
 *
 * 与上游 huaweishare 的 ShareCore 等价，去掉发送/改名等与「车机只收不装」无关的部分。
 */
object HiShareCore {
    private const val TAG = "HiShareCore"

    /** 协议里 type 字段：14 = 手机，鸿蒙端会画成手机图标而不是电脑。 */
    private const val DEVICE_TYPE_PHONE = 14

    @Volatile
    private var ready = false

    @Volatile
    var identity: String = ""
        private set

    private var multicastLock: WifiManager.MulticastLock? = null

    val isReady: Boolean get() = ready

    /**
     * 初始化（幂等）。
     *
     * @return 初始化成功返回 true；native 库加载失败或初始化报错返回 false
     */
    @Synchronized
    fun bootstrap(context: Context, deviceName: String): Boolean {
        val app = context.applicationContext
        if (ready) {
            refreshNics(app)
            return true
        }
        val receiveDir = receiveDir(app).apply { mkdirs() }
        val homeDir = File(app.filesDir, "hishare").apply { mkdirs() }

        val reply = try {
            HiShareNative.nativeInit(receiveDir.absolutePath, homeDir.absolutePath, deviceName)
        } catch (t: Throwable) {
            Log.e(TAG, "native 初始化失败", t)
            return false
        }
        Log.i(TAG, "init -> $reply")
        identity = runCatching {
            org.json.JSONObject(reply).optString("identity", "")
        }.getOrDefault("")
        if (!runCatching { org.json.JSONObject(reply).optBoolean("ok") }.getOrDefault(false)) {
            Log.w(TAG, "native init 返回失败: $reply")
            return false
        }

        // ⚠ 顺序要紧：refreshNics 里会判 ready，必须先把 ready 置起来再报网卡，
        // 否则发现了也发不出广播（第一版就是这个 bug，手机永远搜不到车机）。
        ready = true

        acquireMulticast(app)
        refreshNics(app)
        runCatching {
            HiShareNative.nativeSetDeviceType(DEVICE_TYPE_PHONE)
            HiShareNative.nativeStartDiscovery()
            HiShareNative.nativeStartReceive()
            // 只在这一刻放行：两个开关都关掉时会调 nativeSetReceiveEnabled(false)，
            // 那之后进来的连接在落盘之前就被丢掉（端口本身由协议层一直绑着）。
            HiShareNative.nativeSetReceiveEnabled(true)
        }.onFailure { Log.e(TAG, "启动发现/接收失败", it) }

        Log.i(TAG, "协议层已就绪，接收目录 ${receiveDir.absolutePath}")
        return true
    }

    /**
     * 关闭：让协议层闭嘴。
     *
     * Rust 侧没有 stop 接口，发现线程与接收线程都是死循环、随进程退出才结束。
     * 但发现线程每轮广播前都会重新取一次网卡列表（`net::lans()`），
     * 所以**把网卡清空**就等于「不再对外广播」——手机列表里过一会儿就看不到这台车机。
     * 这必须在 `ready = false` 之前调，因为 refreshNics 会判 ready。
     */
    @Synchronized
    fun shutdown() {
        // 先关接收闸门，再清网卡：闸门关了以后哪怕端口还连着，也不会再落盘文件。
        runCatching { HiShareNative.nativeSetReceiveEnabled(false) }
        runCatching { HiShareNative.nativeSetNics("") }
        runCatching {
            multicastLock?.let { if (it.isHeld) it.release() }
        }
        multicastLock = null
        ready = false
    }

    /** 接收目录：应用专属外部目录，无需任何权限。 */
    fun receiveDir(context: Context): File {
        val base = context.getExternalFilesDir("received")
            ?: File(context.filesDir, "received")
        return File(base, "HiShare")
    }

    /**
     * 把本机所有 up 状态的非 loopback IPv4 报给 Rust。
     *
     * Rust 侧没有 Android 的网卡枚举能力，WiFi 一变就必须重报，否则广播发不出去。
     * 用 [NetworkInterface] 而不是 WifiManager：后者在 Android 12 上要定位权限，而且拿不到掩码。
     */
    fun refreshNics(@Suppress("UNUSED_PARAMETER") context: Context) {
        if (!ready) return
        val sb = StringBuilder()
        runCatching {
            for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                // 只报局域网网卡。车机上还有三个蜂窝网卡（ccmni1~3，10.139.x/10.209.x），
                // 报上去协议层会往 10.255.255.255 广播（纯浪费），而且 net::allows()
                // 会因此放行 10.x 段的连接。第一版就是全报，实测日志里能看到这两行。
                if (!isLanInterface(nif.name)) continue
                for (addr in Collections.list(nif.getInetAddresses())) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val prefix = prefixLength(nif)
                    if (prefix <= 0 || prefix >= 32) continue
                    if (sb.isNotEmpty()) sb.append(',')
                    sb.append(addr.hostAddress).append('/').append(prefixToMask(prefix))
                }
            }
        }.onFailure { Log.w(TAG, "枚举网卡失败", it) }
        val rows = sb.toString()
        Log.i(TAG, "nics -> ${rows.ifEmpty { "(无)" }}")
        runCatching { HiShareNative.nativeSetNics(rows) }
    }

    /** 诊断用：当前报给协议层的网卡行。 */
    fun describeNics(): String = runCatching { HiShareNative.nativeNics() }.getOrDefault("(读不到)")

    /** 组播锁：不加系统会丢掉 224.0.0.1 的发现包，手机就搜不到车机。 */
    private fun acquireMulticast(context: Context) {
        runCatching {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = wm.createMulticastLock("psa:hishare")
            lock.setReferenceCounted(false)
            lock.acquire()
            multicastLock = lock
        }.onFailure { Log.w(TAG, "组播锁获取失败", it) }
    }

    /**
     * 只认局域网网卡：WiFi（`wlan0`/`wlan1`/`ap0`/`swlan0`）、以太网（`eth0`）、
     * 以及华为/高通的 `wifi` 别名。
     *
     * 车机上有 `ccmni1~3` 三个蜂窝网卡（10.139.x/10.209.x）与 `p2p0`（WiFi Direct，
     * 地址是假的），这些都不该参与华为分享发现：广播到 10.255.255.255 是纯浪费，
     * 而且协议层 `net::allows()` 用的是这份网卡列表，放进来等于放行 10.x 段。
     */
    private fun isLanInterface(name: String): Boolean {
        val n = name.lowercase()
        if (n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap")) return true
        if (n.startsWith("swlan") || n.startsWith("wifi")) return true
        return false
    }

    private fun prefixLength(nif: NetworkInterface): Int =
        runCatching {
            nif.interfaceAddresses.firstOrNull { it.address is Inet4Address }
                ?.networkPrefixLength?.toInt()
        }.getOrNull()?.takeIf { it in 1..31 } ?: 24

    private fun prefixToMask(prefix: Int): String {
        val mask = if (prefix == 0) 0 else (0xFFFFFFFF shl (32 - prefix))
        return String.format(
            java.util.Locale.US, "%d.%d.%d.%d",
            (mask ushr 24) and 0xFF, (mask ushr 16) and 0xFF,
            (mask ushr 8) and 0xFF, mask and 0xFF,
        )
    }

    /** 车机固定报「电脑」以外，也让对端知道我们支持接收。 */
    @Suppress("unused")
    private fun androidVersionHint(): String =
        if (Build.VERSION.SDK_INT >= 29) "10+" else "9"
}
