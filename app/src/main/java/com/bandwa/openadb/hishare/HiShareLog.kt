package com.bandwa.openadb.hishare

import android.content.Context
import android.util.Log
import com.bandwa.openadb.util.Utils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 收件诊断：把协议层看到的每一步都落到一个文件里，用户发回来就能查。
 *
 * Rust 侧自己也在写 `filesDir/hishare/hishare.log`（kind\ttext），
 * 这里额外记 App 侧的判定（校验/安装/开关），两边拼起来才完整。
 */
object HiShareLog {
    private const val TAG = "HiShareLog"
    private const val MAX_BYTES = 512L * 1024

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun fileOf(context: Context): File {
        val dir = File(context.filesDir, "hishare").apply { mkdirs() }
        return File(dir, "app.log")
    }

    @Synchronized
    fun write(context: Context, tag: String, message: String) {
        Log.i(TAG, "[$tag] $message")
        runCatching {
            val f = fileOf(context)
            if (f.length() > MAX_BYTES) {
                // 切一半：直接删掉旧文件比实现滚动简单，用户要的是「最近这次」。
                f.delete()
            }
            f.appendText("${stamp.format(Date())}\t$tag\t$message\n")
        }
    }

    /** 打成一份可以直接发出去的文本：协议日志 + App 日志 + 环境。 */
    fun export(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("PSA工具箱 · 华为分享接收诊断")
        sb.appendLine("时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("机型：${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
        sb.appendLine("开关：${if (HiShareSwitch.isOn(context)) "开" else "关"}")
        sb.appendLine("协议层就绪：${HiShareCore.isReady}")
        sb.appendLine("本机标识：${HiShareCore.identity.take(16)}")
        sb.appendLine("网络：${HiShareCore.describeNics()}")
        sb.appendLine("接收目录：${HiShareCore.receiveDir(context).absolutePath}")
        sb.appendLine("私钥路径：${File(context.filesDir, "hishare").absolutePath}")
        sb.appendLine()

        sb.appendLine("==== 协议层日志（hishare.log）====")
        // nativeInit 的 filesDir 我们传的是接收目录，所以 Rust 那份日志落在接收目录里；
        // 老版本传的是 filesDir/hishare，两个位置都找一遍，别让用户以为协议层没起来。
        val rustLog = listOf(
            File(HiShareCore.receiveDir(context), "hishare.log"),
            File(File(context.filesDir, "hishare"), "hishare.log"),
        ).firstOrNull { it.isFile }
        sb.appendLine(rustLog?.readText()?.takeLast(120_000) ?: "（没有，协议层可能没起来）")
        sb.appendLine()

        sb.appendLine("==== App 侧日志（app.log）====")
        val appLog = fileOf(context)
        sb.appendLine(if (appLog.isFile) appLog.readText().takeLast(60_000) else "（没有）")
        sb.appendLine()

        sb.appendLine("==== 收到的记录 ====")
        val records = HiSharePump.snapshot()
        if (records.isEmpty()) {
            sb.appendLine("（还没收到过任何文件）")
        } else {
            records.forEach { r ->
                sb.appendLine("${stamp.format(Date(r.timeMs))}\t${r.status}\t${r.name}\t${r.sizeText}\t${r.detail}")
            }
        }
        return sb.toString()
    }

    /** 导出到用户能拿到的地方：先试 /sdcard/PSA，失败退应用私有目录。 */
    fun exportToFile(context: Context): File? = runCatching {
        val name = "hishare_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
        val outDir = File("/sdcard/PSA").apply { mkdirs() }
        val target = if (outDir.isDirectory && outDir.canWrite()) {
            File(outDir, name)
        } else {
            File(context.getExternalFilesDir(null) ?: context.filesDir, name)
        }
        target.writeText(export(context))
        target
    }.onFailure { Log.w(TAG, "导出失败", it) }.getOrNull()

    /** 清空两份日志。 */
    fun clear(context: Context) {
        runCatching { fileOf(context).delete() }
        runCatching { File(File(context.filesDir, "hishare"), "hishare.log").delete() }
        runCatching { File(HiShareCore.receiveDir(context), "hishare.log").delete() }
        HiSharePump.clear()
    }

    @Suppress("unused")
    private fun prefs(context: Context) =
        context.getSharedPreferences(Utils.PREFS_NAME, Context.MODE_PRIVATE)
}
