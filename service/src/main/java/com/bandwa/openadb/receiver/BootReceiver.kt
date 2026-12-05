package com.bandwa.openadb.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.bandwa.openadb.service.PSAToolBoxService
import com.bandwa.openadb.service.ToolBoxServiceWrapper
import com.bandwa.openadb.util.CleanStorage.Companion.cleanStorage
import com.bandwa.openadb.util.MemGuard
import com.bandwa.openadb.util.ShellUtils
import com.bandwa.openadb.util.StorageClean
import com.bandwa.openadb.util.TTSHelper
import com.bandwa.openadb.util.Utils.isStorageLessThan1GB
import com.bandwa.openadb.service.ServiceLauncher.startProjection
import com.bandwa.openadb.util.BootWake
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class BootReceiver : BroadcastReceiver() {
    @RequiresApi(Build.VERSION_CODES.O)
    override fun onReceive(context: Context?, intent: Intent?) {
        if ((intent?.action == Intent.ACTION_BOOT_COMPLETED || intent?.action == "android.intent.action.ACTION_BOOT_HU") && context != null) {
            val sharedPrefs = context.getSharedPreferences("MyPrefs", Context.MODE_PRIVATE)
            val shouldRemindCloseAss = sharedPrefs.getBoolean("shouldRemindCloseAss", false)
            val shouldRunUserSh = sharedPrefs.getBoolean("shouldRunUserSh", false)
            val isAutoProjectionEnabled = sharedPrefs.getBoolean("is_auto_projection", false)
            val shouldAutoClearSD = sharedPrefs.getBoolean("shouldAutoClearSD", false)

            // goAsync：不开它的话，onReceive 里起的协程属于「无主工作」，广播一返回进程随时可被回收，
            // 后台唤醒/自启应用这类要等十几秒的活就会被半路掐掉 —— 这是「开机自启不生效」的头号原因。
            // 拿到 PendingResult 后 Android 会额外给我们一段执行时间，收工时必须 finish()。
            val pending = goAsync()

            // 开机链路的现场日志：广播到没到、名单里有几个、走哪条路，全靠这三行。
            Log.i(
                "BootReceiver",
                "boot broadcast ${intent.action}: wakeNoUi=${sharedPrefs.getBoolean("bootWakeNoUi", false)} " +
                    "apps=${sharedPrefs.getStringSet("bootAutoStartApps", emptySet())?.size ?: 0}"
            )

            CoroutineScope(Dispatchers.IO).launch {
              try {
                if (shouldRunUserSh) {
                    ShellUtils.exec("sh /data/data/com.bandwa.openadb/scriptFiles/user.sh")
                }

                // 清理不依赖界面，也没必要陪着下面那 10 秒一起等：先做。
                // 2026-11-23 起两个开关默认全关：**没开就上电什么都不清**，开了才按各自阈值清。
                if (MemGuard.enabled(context)) {
                    runCatching { MemGuard.auto(context, "开机") }
                }
                if (StorageClean.enabled(context)) {
                    runCatching { StorageClean.auto(context, "开机") }
                }

                // 开机自启不等那 10 秒：越早拉起越接近「开机就有」，也避开广播超时。
                val bootAutoStartApps = sharedPrefs.getStringSet("bootAutoStartApps", emptySet()) ?: emptySet()
                val wakeNoUi = sharedPrefs.getBoolean("bootWakeNoUi", false)
                if (bootAutoStartApps.isNotEmpty() && wakeNoUi) {
                    BootWake.wakeAll(context, bootAutoStartApps)
                }

                if (shouldRemindCloseAss) {
                    val audioFilesDir = File(context.dataDir, "audioFiles")
                    val uploadedAudioFile = File(audioFilesDir, "uploaded_audio.mp3")

                    if (uploadedAudioFile.exists()) {
                        TTSHelper.playMp3(context, uploadedAudioFile.absolutePath)
                    } else {
                        TTSHelper.playMp3(context, "asset://ass.mp3")
                    }
                }

                if (isAutoProjectionEnabled) {
                    val isMirrorMode = sharedPrefs.getBoolean("is_mirror_projection_mode", true)
                    if (isMirrorMode) {
                        startProjection(context, this)
                    } else {
                        val serviceIntent = Intent(context, PSAToolBoxService::class.java).apply {
                            putExtra(PSAToolBoxService.EXTRA_ACTION_KEY, ToolBoxServiceWrapper.ACTION_START_INDEPENDENT_PROJECTION)
                        }
                        context.startService(serviceIntent)
                    }
                }

                if (shouldAutoClearSD) {
                    if (isStorageLessThan1GB()) {
                        cleanStorage(context)
                    }
                }

                // 只有「要弹界面」的那条路才需要等系统把桌面拉起来，所以 10 秒延时挪到这里。
                if (bootAutoStartApps.isNotEmpty() && !wakeNoUi) {
                    delay(10000)
                    for (pkg in bootAutoStartApps.sorted()) {
                        try {
                            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                            if (launchIntent != null) {
                                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                withContext(Dispatchers.Main) {
                                    context.startActivity(launchIntent)
                                }
                            }
                        } catch (e: Exception) {
                            Log.w("BootReceiver", "start boot app failed: ${e.message}")
                        }
                        delay(3000)
                    }

                    if (sharedPrefs.getBoolean("bootAutoStartReturnHome", false)) {
                        delay(1000)
                        withContext(Dispatchers.Main) {
                            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                addCategory(Intent.CATEGORY_HOME)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(homeIntent)
                        }
                    }
                }
              } finally {
                pending.finish()
              }
            }

            val mainPrefs = context.getSharedPreferences("com.bandwa.openadb.preferences", Context.MODE_PRIVATE)
            if (!mainPrefs.getBoolean("first_launch", true)) {
                val psaToolBoxServiceIntent = Intent(context, PSAToolBoxService::class.java)
                context.startForegroundService(psaToolBoxServiceIntent)
            }
        }
    }
}
