package com.bandwa.openadb.hishare

/**
 * Rust 协议层（HiShare / 华为分享）的 JNI 入口。
 *
 * 类名与方法名**不能改**：native 侧导出的是
 * `Java_com_bandwa_openadb_hishare_HiShareNative_xxx`，改名就找不到符号。
 * 混淆也必须 keep（见 proguard-rules.pro）。
 */
object HiShareNative {

    init {
        System.loadLibrary("hishare_mobile")
    }

    /** {"version":..., "arch":...} */
    external fun nativeVersion(): String

    /**
     * 初始化，必须最先调用且只调一次。
     *
     * @param filesDir   接收落盘目录
     * @param homeDir    私有目录，放身份密钥
     * @param deviceName 局域网里显示的名字
     */
    external fun nativeInit(filesDir: String, homeDir: String, deviceName: String): String

    /** 上报本机 IPv4/掩码，格式 "192.168.1.10/255.255.255.0"，多条逗号分隔。 */
    external fun nativeSetNics(rows: String)

    /** 改局域网显示名，立刻生效。 */
    external fun nativeSetDeviceName(name: String): String

    /** 覆盖对外广播的设备类型：12=电脑 14=手机 17=平板。 */
    external fun nativeSetDeviceType(kind: Int)

    /** 立刻重新广播一遍。 */
    external fun nativeRequestScan()

    /** 起 UDP 发现线程（幂等）。 */
    external fun nativeStartDiscovery(): String

    /** 起 TCP 接收线程（幂等）。 */
    external fun nativeStartReceive(): String

    /**
     * 开关接收。
     *
     * 端口无论如何都绑着（协议层的监视线程不会退出），
     * 但传 false 之后进来的连接会被直接关掉、不落盘任何文件。
     * 两个开关都关时必须传 false（用户 m10937 要求「全关就搜不到」）。
     */
    external fun nativeSetReceiveEnabled(enabled: Boolean): String

    /** 当前在线设备数组（JSON）。 */
    external fun nativePeers(): String

    /** 协议层现在实际持有的网卡行（诊断用）。 */
    external fun nativeNics(): String

    /** 拉取积压事件：{"events":[{"kind","text"}...],"peers":[...],"active":N} */
    external fun nativePoll(): String
}
