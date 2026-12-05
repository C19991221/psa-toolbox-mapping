package com.bandwa.openadb.hishare

import android.content.Context
import android.content.Intent
import android.util.Log
import com.bandwa.openadb.util.Utils

/**
 * 开关的读写与服务的启停。
 *
 * 开关状态存 SharedPreferences（应用管理页要显示它）；服务只在打开时跑。
 * 之所以不用 `setprop`：这条路完全在 app 进程里，注入层不参与。
 */
object HiShareSwitch {
    private const val TAG = "HiShareSwitch"
    private const val KEY_ON = "hishare_receive_on"

    private fun prefs(context: Context) =
        context.getSharedPreferences(Utils.PREFS_NAME, Context.MODE_PRIVATE)

    /** 默认关：这个功能要用户自己开。 */
    fun isOn(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(KEY_ON, false) }.getOrDefault(false)

    /**
     * 写开关并按需启停服务。
     *
     * @return 写入成功（服务启动失败不算失败，会记日志）
     */
    fun setOn(context: Context, on: Boolean): Boolean {
        val app = context.applicationContext
        val ok = runCatching { prefs(app).edit().putBoolean(KEY_ON, on).commit() }.getOrDefault(false)
        if (!ok) return false
        if (on) startService(app) else stopService(app)
        return true
    }

    /** 开机或进程重建时按存下的状态拉起（幂等）。 */
    fun restoreIfOn(context: Context) {
        if (isOn(context)) startService(context.applicationContext)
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
