package com.bandwa.openadb.hishare

import android.content.Context
import android.util.Log
import java.io.File
import java.util.zip.ZipFile

/**
 * 收到的文件是不是一个能装的 APK。
 *
 * 三道校验照搬上游 `ApkInstall.verify`（用户实测过的那套）：
 * 大小、必需条目、逐条读完触发 CRC。少一条都可能把半截文件交给安装器。
 */
object HiShareApkCheck {
    private const val TAG = "HiShareApkCheck"
    private const val MIN_SIZE = 1024L
    private const val BUF = 64 * 1024

    /** 通过返回 null，否则返回给人看的原因。 */
    fun verify(apk: File): String? {
        if (!apk.isFile) return "文件不存在"
        if (apk.length() < MIN_SIZE) return "文件太小，不像安装包"
        return try {
            ZipFile(apk).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") == null) {
                    return "缺少 AndroidManifest.xml，不是有效的安装包"
                }
                if (zip.getEntry("classes.dex") == null) {
                    return "缺少 classes.dex，安装包不完整"
                }
                // 逐条读干净才会真正算 CRC；只 openStream 不 read 是查不出损坏的。
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    zip.getInputStream(entry).use { input ->
                        val buf = ByteArray(BUF)
                        while (input.read(buf) > 0) {
                            // 读空即可，内容不要
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "校验失败 ${apk.name}", e)
            "文件「${apk.name}」损坏：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 包里声明的应用名与版本，装完给用户看。读不到就返回空串。 */
    @Suppress("DEPRECATION")
    fun describe(context: Context, apk: File): String = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.absolutePath, 0) ?: return ""
        val ai = info.applicationInfo
        val label = if (ai != null) {
            ai.sourceDir = apk.absolutePath
            ai.publicSourceDir = apk.absolutePath
            runCatching { pm.getApplicationLabel(ai).toString() }.getOrNull()
        } else null
        val name = label?.takeIf { it.isNotBlank() } ?: info.packageName
        "$name ${info.versionName.orEmpty()}（${info.packageName}）".trim()
    }.getOrDefault("")
}
