package com.bandwa.openadb.service

import android.app.ActivityManager
import android.content.Context
import android.util.Log

/** 空调前台判定的唯一来源：服务按键处理和前台监控都从这里取包名。 */
object HvacForeground {
    const val HVAC_PACKAGE = "com.cusc.hvac"

    private const val TAG = "HvacForeground"

    @Suppress("DEPRECATION")
    fun isTop(context: Context): Boolean {
        return try {
            val activityManager =
                context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            activityManager.getRunningTasks(1)
                .firstOrNull()
                ?.topActivity
                ?.packageName == HVAC_PACKAGE
        } catch (e: Exception) {
            Log.w(TAG, "getRunningTasks failed: ${e.message}")
            false
        }
    }
}
