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

    /** 回执里带上暂存 APK 的绝对路径，供 pm 兜底用。 */
    const val EXTRA_STAGED = "psa_staged_apk"

    /**
     * sessionId → 暂存包路径 / 包名。
     *
     * 不靠 PendingIntent 的 extras 传：实测回执回来时 extras 会丢（框架重建了 Intent），
     * 而 `PackageInstaller.EXTRA_SESSION_ID` 一定在，用它反查最稳。
     */
    private val stagedBySession = java.util.concurrent.ConcurrentHashMap<Int, Pair<String, String>>()

    /** 取某个会话对应的暂存包路径。 */
    fun stagedOf(sessionId: Int): String? = stagedBySession[sessionId]?.first

    /** 取某个会话对应的包名。 */
    fun pkgOf(sessionId: Int): String? = stagedBySession[sessionId]?.second

    /** 会话处理完（成功 / 兜底 / 彻底失败）后清表，别一直占内存。 */
    fun forget(sessionId: Int) {
        stagedBySession.remove(sessionId)
    }

    sealed interface Result {
        data class Ok(val packageName: String) : Result
        data class Failed(val reason: String) : Result
    }

    /**
     * 兜底：直接走 `pm install -r`。
     *
     * `PackageInstaller` 在部分定制固件上会先做一次「是否允许安装」的检查，
     * 拿不到就回 `INSTALL_FAILED_ABORTED: User rejected permissions`（手机上实测）。
     * 这时改用 shell 的 pm：我们是 `android.uid.system`，pm 以 system uid 跑，
     * 走的是 PackageManagerService 的 installd 直通路径，不受那层检查约束。
     *
     * @return null 成功；否则失败原因
     */
    private fun pmInstall(apk: File): String? {
        val r = runCatching {
            com.bandwa.openadb.util.ShellUtils.execArgs(listOf("pm", "install", "-r", apk.absolutePath))
        }.getOrNull() ?: return "pm 调用失败"
        val out = r.output.trim()
        Log.i(TAG, "pm install exit=${r.exitCode} out=$out")
        // pm 的失败也是 exit 0，只能看输出里有没有 Success
        return if (r.isSuccess && out.contains("Success")) null
        else out.lineSequence().lastOrNull { it.isNotBlank() } ?: "pm install 没有输出"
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
                    // 把暂存路径带进回执：万一 PackageInstaller 被拦，接收器要拿它走 pm 兜底。
                    .putExtra(EXTRA_STAGED, apk.absolutePath)
                // 同时记进静态表：extras 在部分固件上会丢，sessionId 一定在。
                stagedBySession[sessionId] = apk.absolutePath to expectedPkg.orEmpty()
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

    /**
     * 回执兜底：`PackageInstaller` 这条路走不通时，用 `pm install -r` 再试一次。
     *
     * 只在**确认失败**（STATUS_FAILURE / 各种 ABORTED）时调用；
     * 成功、待用户确认都不该走这里。
     *
     * @return 成功返回 true
     */
    fun fallbackInstall(context: Context, stagedPath: String?): Boolean {
        if (stagedPath.isNullOrBlank()) return false
        val apk = File(stagedPath)
        if (!apk.isFile || apk.length() < 1024L) return false
        val app = context.applicationContext
        val err = pmInstall(apk)
        runCatching { apk.delete() }
        if (err == null) {
            HiShareLog.write(app, "install", "pm 兜底安装成功 ${apk.name}")
            HiSharePump.notifyUser(app, "安装完成", "已安装，安装包已删除")
            return true
        }
        HiShareLog.write(app, "install", "pm 兜底也失败：$err")
        HiSharePump.notifyUser(app, "安装失败", err)
        return false
    }
}
