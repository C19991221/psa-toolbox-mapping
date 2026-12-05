package com.bandwa.openadb.hishare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bandwa.openadb.util.Utils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 后台泵：常驻线程每 500 ms 拉一次 native 事件。
 *
 * 收文件的核心链路全在这里，不依赖任何界面：
 * 落盘 → 校验是不是 APK → 是就静默安装 → 发通知。
 * 用户收完文件通常直接熄火走人，不能指望界面还开着。
 */
object HiSharePump {
    private const val TAG = "HiSharePump"
    private const val INTERVAL_MS = 500L
    private const val MAX_JUNK = 40

    /** 队列里最多记这么多条，界面只显示最近的。 */
    private val recent = ArrayDeque<Record>()

    data class Record(
        val timeMs: Long,
        val name: String,
        val sizeText: String,
        val status: Status,
        val detail: String = "",
    )

    enum class Status { RECEIVED, INSTALLING, INSTALLED, FAILED, SKIPPED }

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var appContext: Context? = null

    private val main = Handler(Looper.getMainLooper())

    /** 安装回执：PackageInstaller 提交后靠这个广播回来。 */
    private val resultReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            Log.i(TAG, "install result status=$status msg=$msg")
            appContext?.let { HiShareLog.write(it, "install", "回执 status=$status msg=$msg") }
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> updateLastStatus(Status.INSTALLED, "安装成功")
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // 车机一般不会走到这里；走到了就把系统确认界面拉起来。
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) {
                        runCatching {
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx?.startActivity(confirm)
                        }
                    }
                }
                else -> updateLastStatus(
                    Status.FAILED,
                    Utils.mapInstallErrorMessage(msg) + "（状态 $status）"
                )
            }
        }
    }

    /** 需要界面时（页面打开着）由 ViewModel 注册，泵每轮把最新状态推过去。 */
    @Volatile
    var listener: (() -> Unit)? = null

    /**
     * 记录有没有变过。
     *
     * 界面每秒问一次，比注册回调简单：泵可能在服务进程（同进程），也可能没起，
     * 回调丢一次就再也不刷了。
     */
    @Volatile
    private var dirtyAt = 0L

    fun hasPendingRefresh(): Boolean {
        val last = dirtyAt
        if (last == 0L) return false
        if (last == consumedAt) return false
        consumedAt = last
        return true
    }

    @Volatile
    private var consumedAt = 0L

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

    fun snapshot(): List<Record> = synchronized(recent) { recent.toList() }

    fun clear() = synchronized(recent) { recent.clear() }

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
        if (events.length() > 0) listener?.invoke()
    }

    private fun handle(app: Context, kind: String, text: String) {
        when (kind) {
            "file" -> onFile(app, text)
            "received" -> Log.i(TAG, "汇总：$text")
            "error" -> {
                Log.w(TAG, "协议错误：$text")
                push(Record(System.currentTimeMillis(), "传输失败", "", Status.FAILED, text))
                notify(app, "接收失败", text)
            }
            else -> Log.d(TAG, "$kind: $text")
        }
    }

    private fun onFile(app: Context, path: String) {
        val f = File(path)
        HiShareLog.write(app, "file", "落盘 $path")
        if (!f.isFile) {
            HiShareLog.write(app, "file", "落盘文件不存在：$path")
            return
        }
        val size = f.length()
        val sizeText = formatSize(size)
        val isApk = f.name.endsWith(".apk", ignoreCase = true)
        if (!isApk) {
            // 车机端只处理 APK；其它文件直接删掉，别把存储塞满。
            HiShareLog.write(app, "file", "非 APK，丢弃：${f.name} ($sizeText)")
            runCatching { f.delete() }
            push(Record(System.currentTimeMillis(), f.name, sizeText, Status.SKIPPED, "不是 APK，已忽略"))
            return
        }

        val problem = HiShareApkCheck.verify(f)
        if (problem != null) {
            HiShareLog.write(app, "verify", "校验不通过：$problem")
            push(Record(System.currentTimeMillis(), f.name, sizeText, Status.FAILED, problem))
            notify(app, "安装包不完整", problem)
            runCatching { f.delete() }
            return
        }
        HiShareLog.write(app, "verify", "校验通过 ${f.name} ($sizeText)")

        val desc = HiShareApkCheck.describe(app, f)
        val pkg = runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageArchiveInfo(f.absolutePath, 0)?.packageName
        }.getOrNull()
        Log.i(TAG, "收到 APK ${f.name} ($sizeText) $desc")
        HiShareLog.write(app, "apk", "收到 ${f.name} ($sizeText) $desc")

        // 复制到私有目录再装：外部目录在安装期间可能被拿走，而且装完要删。
        val staged = File(app.cacheDir, "hishare_${System.currentTimeMillis()}.apk")
        val copyOk = runCatching {
            f.inputStream().use { input -> staged.outputStream().use { input.copyTo(it) } }
            true
        }.getOrDefault(false)
        if (!copyOk) {
            push(Record(System.currentTimeMillis(), f.name, sizeText, Status.FAILED, "复制到私有目录失败"))
            return
        }
        runCatching { f.delete() }

        push(Record(System.currentTimeMillis(), f.name, sizeText, Status.INSTALLING, desc))
        val result = HiShareInstall.install(app, staged, pkg)
        when (result) {
            is HiShareInstall.Result.Ok -> {
                HiShareLog.write(app, "install", "已提交安装 ${result.packageName}")
                notify(app, "正在安装", desc.ifEmpty { f.name })
            }
            is HiShareInstall.Result.Failed -> {
                HiShareLog.write(app, "install", "提交失败 ${result.reason}")
                push(Record(System.currentTimeMillis(), f.name, sizeText, Status.FAILED, result.reason))
                notify(app, "安装失败", result.reason)
            }
        }
        runCatching { staged.delete() }
    }

    private fun updateLastStatus(status: Status, detail: String) {
        val ctx = appContext
        synchronized(recent) {
            val last = recent.lastOrNull() ?: return
            recent.removeLast()
            recent.addLast(last.copy(status = status, detail = detail))
        }
        if (ctx != null) {
            notify(
                ctx,
                if (status == Status.INSTALLED) "安装完成" else "安装失败",
                detail
            )
        }
        dirtyAt = System.currentTimeMillis()
        listener?.invoke()
    }

    private fun push(record: Record) {
        synchronized(recent) {
            recent.addLast(record)
            while (recent.size > MAX_JUNK) recent.removeFirst()
        }
        dirtyAt = System.currentTimeMillis()
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun notify(context: Context, title: String, text: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "华为分享", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pi = open?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                PendingIntent.getActivity(
                    context, 0, it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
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
                    .apply { if (pi != null) setContentIntent(pi) }
                    .build()
            )
        }.onFailure { Log.w(TAG, "发通知失败", it) }
    }

    private const val CHANNEL = "psa_hishare"
}
