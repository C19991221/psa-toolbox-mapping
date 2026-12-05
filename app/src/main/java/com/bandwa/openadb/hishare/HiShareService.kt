package com.bandwa.openadb.hishare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.bandwa.openadb.util.WifiStateMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台服务：把进程钉住，用户的手机才随时能搜到车机。
 *
 * 只在用户打开「华为分享接收」开关时启动；关掉就停。
 * 车机是 targetSdk 25，前台通知不需要 POST_NOTIFICATIONS。
 */
class HiShareService : Service() {
    private companion object {
        const val TAG = "HiShareService"
        const val CHANNEL = "psa_hishare"
        const val NOTE_ID = 2001

        /** 车机在手机「华为分享」列表里显示的名字。 */
        const val DEVICE_NAME = "PSA工具箱"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // startForeground 必须在 5 秒内，不能先去做初始化的重活。
        startForeground(NOTE_ID, buildNotification())

        scope.launch {
            // nativeInit 里要生成/读取 RSA 身份密钥，会卡几百毫秒到一秒，不能放主线程。
            val ok = runCatching { HiShareCore.bootstrap(this@HiShareService, DEVICE_NAME) }
                .getOrDefault(false)
            if (ok) {
                HiSharePump.start(this@HiShareService)
                HiShareLog.write(
                    this@HiShareService,
                    "service",
                    "已就绪，网卡 ${HiShareCore.describeNics()}",
                )
                Log.i(TAG, "华为分享接收端已启动")
            } else {
                HiShareLog.write(this@HiShareService, "service", "启动失败：协议层初始化没成功")
                Log.e(TAG, "协议层启动失败，开关保持打开但收不到文件")
            }
        }

        // WiFi 换了网段必须重报给协议层，否则广播地址还是旧的，手机搜不到。
        scope.launch {
            runCatching {
                WifiStateMonitor.isWifiConnected.collect { connected ->
                    Log.i(TAG, "wifi connected=$connected，重报网卡")
                    runCatching { HiShareCore.refreshNics(this@HiShareService) }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        runCatching { scope.cancel() }
        runCatching { HiShareCore.shutdown() }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "华为分享接收", NotificationManager.IMPORTANCE_MIN)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("华为分享接收已开启")
            .setContentText("手机「华为分享」里可以看到「$DEVICE_NAME」")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build()
    }
}
