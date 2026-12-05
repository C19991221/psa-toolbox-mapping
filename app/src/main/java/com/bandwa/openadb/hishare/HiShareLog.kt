package com.bandwa.openadb.hishare

import android.content.Context
import android.util.Log
import com.bandwa.openadb.util.Utils
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 运行日志：只在需要排错时用，界面上不提供入口（用户 m10937 明确不要）。
 *
 * Rust 侧自己也写 `hishare.log`（kind\ttext），这里记 App 侧的判定。
 * 两处都落到接收目录，跟收到的文件在一起，方便一次性捞走。
 */
object HiShareLog {
    private const val TAG = "HiShareLog"
    private const val MAX_BYTES = 256L * 1024

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun fileOf(context: Context): File =
        File(HiShareCore.receiveDir(context), "app.log")

    @Synchronized
    fun write(context: Context, tag: String, message: String) {
        Log.i(TAG, "[$tag] $message")
        runCatching {
            val f = fileOf(context)
            f.parentFile?.mkdirs()
            if (f.length() > MAX_BYTES) f.delete()
            FileOutputStream(f, true).use { out ->
                out.write("${stamp.format(Date())}\t$tag\t$message\n".toByteArray())
            }
        }
    }

    /** 把协议层日志与 App 日志拼成一段（只给开发排查用，不暴露给用户）。 */
    fun dump(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("机型：${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}")
        sb.appendLine("收APK：${HiShareSwitch.apkOn(context)}  收图片：${HiShareSwitch.imageOn(context)}")
        sb.appendLine("就绪：${HiShareCore.isReady}  网卡：${runCatching { HiShareNative.nativeNics() }.getOrDefault("?")}")
        val rust = File(HiShareCore.receiveDir(context), "hishare.log")
        sb.appendLine("==== 协议层 ====")
        sb.appendLine(if (rust.isFile) rust.readText().takeLast(60_000) else "（没有）")
        val app = fileOf(context)
        sb.appendLine("==== App ====")
        sb.appendLine(if (app.isFile) app.readText().takeLast(30_000) else "（没有）")
        return sb.toString()
    }

    /** 清空两份日志（切换开关时调用，避免日志无限增长）。 */
    fun clear(context: Context) {
        runCatching { fileOf(context).delete() }
        runCatching { File(HiShareCore.receiveDir(context), "hishare.log").delete() }
    }

    @Suppress("unused")
    private fun prefs(context: Context) =
        context.getSharedPreferences(Utils.PREFS_NAME, Context.MODE_PRIVATE)
}
