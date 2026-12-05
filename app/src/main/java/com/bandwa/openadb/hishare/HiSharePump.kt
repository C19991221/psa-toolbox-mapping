package com.bandwa.openadb.hishare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.bandwa.openadb.util.Utils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 后台泵：常驻线程每 500 ms 拉一次 native 事件，交给 [HiShareIntake] 处理。
 *
 * 不依赖界面：用户发完文件通常直接熄火走人，不能指望应用还开着。
 *
 * 用户 m10937 要求「不要记录、不要导出日志」，所以这里不再维护对外列表，
 * 只在内部留最近几条给通知与排错用。
 */
object HiSharePump {
    private const val TAG = "HiSharePump"
    private const val INTERVAL_MS = 500L

    enum class Status { RECEIVED, INSTALLING, INSTALLED, FAILED, SKIPPED }

    data class Record(
        val timeMs: Long,
        val name: String,
        val sizeText: String,
        val status: Status,
        val detail: String = "",
    )

    /** 内部只留最近几条，给通知去重用；界面上不展示。 */
    private val recent = ArrayDeque<Record>()
    private const val MAX_RECENT = 20

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var appContext: Context? = null

    /** 安装回执：PackageInstaller 提交后靠这个广播回来。 */
    private val resultReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            // 整个回执处理必须自己兜住异常：这里一抛，广播接收器就静默死掉，
            // 后面的 pm 兜底和通知全不会跑（实测碰到过，日志只剩一行 status=-1）。
            try {
                handleInstallResult(ctx, intent)
            } catch (t: Throwable) {
                Log.w(TAG, "处理安装回执异常", t)
                (ctx ?: appContext)?.let {
                    HiShareLog.write(it, "install", "回执处理异常：${t.javaClass.simpleName}:${t.message}")
                }
            }
        }
    }

    private fun handleInstallResult(ctx: Context?, intent: Intent?) {
        if (intent == null || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "install result status=$status msg=$msg")
        appContext?.let { HiShareLog.write(it, "install", "回执 status=$status msg=$msg") }
        val app = ctx ?: appContext ?: return
        // sessionId 比 extras 可靠：extras 在部分固件上回执时会丢。
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val staged = intent.getStringExtra(HiShareInstall.EXTRA_STAGED)
            ?: HiShareInstall.stagedOf(sessionId)
        val pkgName = intent.getStringExtra(EXTRA_PKG_NAME).orEmpty()
            .ifEmpty { HiShareInstall.pkgOf(sessionId).orEmpty() }
        // ⚠ 别把 -1 当「过渡回执」：PackageInstaller.STATUS_PENDING_USER_ACTION 的值**就是 -1**，
        // 它表示系统要用户点一下才继续。以前这里提前 return 等「真正的结果」，
        // 结果那个结果永远不会来，手机会一直卡在安装界面（实测踩到）。
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                HiShareLog.write(app, "install", "安装成功 $pkgName")
                // 暂存包只在回执里这条路删得掉（见 HiShareIntake 的说明）。
                runCatching { staged?.let { File(it).delete() } }
                HiShareInstall.forget(sessionId)
                notifyUser(app, "安装完成", "已安装，安装包已删除")
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                HiShareLog.write(
                    app, "install",
                    "系统要求用户确认，已拉起确认界面（包=$pkgName，界面=${confirm != null}）",
                )
                if (confirm != null) {
                    runCatching {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        app.startActivity(confirm)
                    }
                }
                // 用户点了才装完，暂存包这时已经进了系统会话，可以先删。
                runCatching { staged?.let { File(it).delete() } }
                HiShareInstall.forget(sessionId)
            }
            else -> {
                val reason = Utils.mapInstallErrorMessage(msg) + "（状态 $status）"
                HiShareLog.write(app, "install", "安装失败 $reason")
                // PackageInstaller 被固件那层「是否允许安装」拦掉时，改用 pm 直装再试一次。
                if (HiShareInstall.fallbackInstall(app, staged)) {
                    HiShareLog.write(app, "install", "已由 pm 兜底完成")
                } else {
                    notifyUser(app, "安装失败", reason)
                }
                HiShareInstall.forget(sessionId)
            }
        }
    }

    const val EXTRA_PKG_NAME = "psa_pkg_name"

    /** 幂等启动。 */
    @Synchronized
    fun start(context: Context) {
        if (thread != null) return
        val app = context.applicationContext
        appContext = app
        runCatching {
            app.registerReceiver(resultReceiver, IntentFilter(HiShareInstall.RESULT_ACTION))
        }.onFailure { Log.w(TAG, "注册安装回执接收器失败", it) }
        val t = Thread({
            // 启动先补收一次遗留文件：事件队列在 Rust 内存里，进程被杀就丢了，
            // 但文件已经落盘（用户实测碰到过发送成功而车机毫无反应）。
            runCatching { HiShareIntake.catchUp(app) }
            while (true) {
                try {
                    tick(app)
                } catch (t2: Throwable) {
                    Log.w(TAG, "泵循环异常", t2)
                }
                try {
                    Thread.sleep(INTERVAL_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }, "psa-hishare-pump")
        t.isDaemon = true
        t.start()
        thread = t
        Log.i(TAG, "泵已启动")
    }

    private fun tick(app: Context) {
        if (!HiShareCore.isReady) return
        val raw = runCatching { HiShareNative.nativePoll() }.getOrNull() ?: return
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val events = obj.optJSONArray("events") ?: JSONArray()
        for (i in 0 until events.length()) {
            val item = events.opt(i)
            val e = when (item) {
                is JSONObject -> item
                null -> null
                else -> runCatching { JSONObject(item.toString()) }.getOrNull()
            } ?: continue
            handle(app, e.optString("kind"), e.optString("text"))
        }
    }

    private fun handle(app: Context, kind: String, text: String) {
        when (kind) {
            "file" -> runCatching { HiShareIntake.handle(app, text) }
                .onFailure { Log.w(TAG, "处理落盘文件失败：$text", it) }
            "error" -> {
                Log.w(TAG, "协议错误：$text")
                HiShareLog.write(app, "error", text)
            }
            else -> Log.d(TAG, "$kind: $text")
        }
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun pushInstalling(name: String, sizeText: String, detail: String) =
        push(Record(System.currentTimeMillis(), name, sizeText, Status.INSTALLING, detail))

    fun pushInstalled(name: String, sizeText: String, detail: String) =
        push(Record(System.currentTimeMillis(), name, sizeText, Status.INSTALLED, detail))

    fun pushFailed(name: String, sizeText: String, detail: String) =
        push(Record(System.currentTimeMillis(), name, sizeText, Status.FAILED, detail))

    fun pushSkipped(name: String, sizeText: String, detail: String) =
        push(Record(System.currentTimeMillis(), name, sizeText, Status.SKIPPED, detail))

    private fun push(record: Record) {
        synchronized(recent) {
            recent.addLast(record)
            while (recent.size > MAX_RECENT) recent.removeFirst()
        }
    }

    fun notifyUser(context: Context, title: String, text: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "华为分享", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, CHANNEL)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            nm.notify(
                (System.currentTimeMillis() and 0xFFFFFF).toInt(),
                builder.setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setAutoCancel(true)
                    .build()
            )
        }.onFailure { Log.w(TAG, "发通知失败", it) }
    }

    private const val CHANNEL = "psa_hishare"
}
