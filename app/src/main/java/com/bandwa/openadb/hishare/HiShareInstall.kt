package com.bandwa.openadb.hishare

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import com.bandwa.openadb.util.Utils
import java.io.File

/**
 * 静默安装收到的 APK。
 *
 * 车机上是 `android.uid.system`，`PackageInstaller` 直接装不用弹确认框；
 * 而且我们**故意不把 STATUS_PENDING_USER_ACTION 当失败**——那说明系统要用户点一下，
 * 这时拉一个确认界面出来，用户点了就算装完。
 */
object HiShareInstall {
    private const val TAG = "HiShareInstall"
    private const val SESSION_NAME = "psa-hishare"

    /**
     * 安装回执 action。
     *
     * 用**固定**字符串而不是拼时间戳：动态注册的接收器只能按精确 action 匹配，
     * 每次变的 action 收不到回执（第一版踩过）。
     */
    const val RESULT_ACTION = Utils.ACTION_INSTALL_COMMIT + ".hishare"

    sealed interface Result {
        data class Ok(val packageName: String) : Result
        data class Failed(val reason: String) : Result
    }

    /**
     * 用 PackageInstaller 装一个 APK。
     *
     * 走的是「写 session → commit → 等广播回执」，与 [com.bandwa.openadb.service.install.ApkInstaller]
     * 不同：本工具在 **app 进程**里跑，不能依赖 service 模块的安装服务，所以自己写一遍。
     *
     * @param expectedPkg 从 APK 里读出来的包名，用于日志与回执核对；可为 null
     */
    fun install(context: Context, apk: File, expectedPkg: String?): Result {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            // 车机固件 targetSdk 低，不设这些也不会被拦；设了反而在老系统上报错
            runCatching { setAppPackageName(expectedPkg) }
        }

        var sessionId = -1
        try {
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite(SESSION_NAME, 0, apk.length()).use { out ->
                        input.copyTo(out, 128 * 1024)
                        session.fsync(out)
                    }
                }
                val action = RESULT_ACTION
                val intent = Intent(action)
                    .setPackage(app.packageName)
                    .putExtra(HiSharePump.EXTRA_PKG_NAME, expectedPkg.orEmpty())
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                val pending = PendingIntent.getBroadcast(
                    app, sessionId, intent, flags
                )
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "提交安装会话失败", e)
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            return Result.Failed("提交安装失败：${e.message ?: e.javaClass.simpleName}")
        }

        // commit 是异步的，回执由 HiSharePump 的广播接收器处理；
        // 这里只报告「已提交」，最终结果写进最近一次记录。
        Log.i(TAG, "已提交安装会话 $sessionId，包=${expectedPkg ?: "未知"}，文件=${apk.name}")
        return Result.Ok(expectedPkg.orEmpty())
    }

    /** 安装回执的 action 前缀，供接收器匹配。 */
    fun isInstallResultAction(action: String?): Boolean =
        action != null && action.startsWith(Utils.ACTION_INSTALL_COMMIT)
}
