package com.bandwa.openadb.hishare

import android.content.Context
import android.content.Intent
import android.util.Log
import com.bandwa.openadb.util.Utils

/**
 * 两个开关：收 APK、收图片当壁纸。
 *
 * 分开是因为两件事的后果差得远 —— 收 APK 会装东西，收图片只会换壁纸。
 * 只有两个都关掉才停服务、不再广播；只要有一个开着，手机就能看到车机。
 */
object HiShareSwitch {
    private const val TAG = "HiShareSwitch"
    private const val KEY_APK = "hishare_receive_apk"
    private const val KEY_IMAGE = "hishare_receive_image"

    /**
     * 旧版只有一个总开关，升级时只继承给「收 APK」。
     *
     * **不继承给图片**：用户 m10937 抱怨的就是「图片也会被收进去」，
     * 升级后如果图片开关也跟着自动打开，等于什么都没改。
     *
     * 注意：只用来做**默认值**，不再随 `setOne` 改写。
     * 第一版图省事把 legacy 键跟着一起写，结果是「只开图片」时 legacy 也成 true，
     * 回退老版本会变成两个都开 —— 那个行为正是用户不要的。
     */
    private const val KEY_LEGACY = "hishare_receive_on"

    private fun prefs(context: Context) =
        context.getSharedPreferences(Utils.PREFS_NAME, Context.MODE_PRIVATE)

    fun apkOn(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_APK, legacyOn(context)) }.getOrDefault(false)

    fun imageOn(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_IMAGE, false) }.getOrDefault(false)

    private fun legacyOn(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_LEGACY, false) }.getOrDefault(false)

    /** 任一开关打开就要跑服务。 */
    fun anyOn(context: Context): Boolean = apkOn(context) || imageOn(context)

    /** @return 写入成功（服务启动失败不算失败，会记日志） */
    fun setApkOn(context: Context, on: Boolean): Boolean = setOne(context, KEY_APK, on)

    fun setImageOn(context: Context, on: Boolean): Boolean = setOne(context, KEY_IMAGE, on)

    private fun setOne(context: Context, key: String, on: Boolean): Boolean {
        val app = context.applicationContext
        val ok = runCatching { prefs(app).edit().putBoolean(key, on).commit() }.getOrDefault(false)
        if (!ok) return false
        // 旧键只在**两个都关掉**时跟着关：它是「有没有开过接收端」的兜底默认值，
        // 写成任一个开关的值会让「只开图片」在回退老版本时变成两个都开（用户明确不要）。
        if (!anyOn(app)) {
            runCatching { prefs(app).edit().putBoolean(KEY_LEGACY, false).commit() }
        }
        syncService(app)
        return true
    }

    /** 按「任一开关开着」启停服务；已经在跑就再发一次 start 让状态刷新。 */
    private fun syncService(context: Context) {
        if (anyOn(context)) startService(context) else stopService(context)
    }

    /** 开机或进程重建时按存下的状态拉起（幂等）。 */
    fun restoreIfOn(context: Context) {
        val app = context.applicationContext
        if (anyOn(app)) startService(app)
        else Log.i(TAG, "两个开关都关着，不启动接收端")
    }

    fun startService(context: Context) {
        runCatching {
            val intent = Intent(context, HiShareService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { Log.w(TAG, "启动接收服务失败", it) }
    }

    fun stopService(context: Context) {
        runCatching { context.stopService(Intent(context, HiShareService::class.java)) }
            .onFailure { Log.w(TAG, "停止接收服务失败", it) }
    }
}
