package com.bandwa.openadb.util

object ADBControl {
    private const val ADB_TCP_PORT_KEY = "service.adb.tcp.port"
    private const val ADB_TCP_PORT_OPEN_VALUE = "5555"
    private const val ADB_TCP_PORT_CLOSE_VALUE = "0"
    private const val STOP_ADB_KEY = "ctl.stop"
    private const val STOP_ADB_VALUE = "adbd"
    private const val START_ADB_KEY = "ctl.start"
    private const val START_ADB_VALUE = "adbd"

    /** 打开无线 ADB；null 表示成功，否则返回含退出码/输出的错误描述。 */
    fun openADB(): String? = applyPort(ADB_TCP_PORT_OPEN_VALUE)

    /** 关闭无线 ADB；返回值语义同 [openADB]。 */
    fun closeADB(): String? = applyPort(ADB_TCP_PORT_CLOSE_VALUE)

    fun isAdbWirelessEnabled(): Boolean {
        val adbTcpPort = ShellUtils.exec("getprop $ADB_TCP_PORT_KEY").output.trim()
        return adbTcpPort == ADB_TCP_PORT_OPEN_VALUE
    }

    private fun applyPort(port: String): String? {
        val commands = listOf(
            "setprop $ADB_TCP_PORT_KEY $port",
            "setprop $STOP_ADB_KEY $STOP_ADB_VALUE",
            "setprop $START_ADB_KEY $START_ADB_VALUE",
        )
        for (command in commands) {
            val result = ShellUtils.exec(command)
            val output = result.output.trim()
            // ShellUtils 合并 stderr；个别 init 版本失败仍 exit=0，故同时检查输出关键字与退出码。
            val failed = !result.isSuccess ||
                output.contains("failed", ignoreCase = true) ||
                output.contains("error", ignoreCase = true)
            if (failed) {
                return "exit=${result.exitCode}, cmd=$command, output=${output.take(160)}"
            }
        }
        return null
    }
}
