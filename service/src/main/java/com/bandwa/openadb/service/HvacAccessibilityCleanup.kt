package com.bandwa.openadb.service

import android.content.Context
import android.provider.Settings
import android.util.Log

/** 清理旧版本写入 Settings.Secure 的空调无障碍组件，不再启用或依赖无障碍。 */
object HvacAccessibilityCleanup {
    private const val TAG = "HvacAccessibilityCleanup"
    private const val LEGACY_CLASS = "com.bandwa.openadb.service.HvacAccessibilityService"
    private const val COMPONENT_SUFFIX = ".HvacAccessibilityService"

    fun removeLegacy(context: Context) {
        runCatching {
            val resolver = context.contentResolver
            val services = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty().split(':').filter { it.isNotEmpty() }
            val remaining = services.filterNot { isLegacy(context, it) }
            if (remaining.size == services.size) return

            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                remaining.joinToString(":"),
            )
            if (remaining.isEmpty()) {
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            }
            Log.i(TAG, "removed legacy accessibility component")
        }.onFailure { Log.w(TAG, "cleanup failed: ${it.message}") }
    }

    private fun isLegacy(context: Context, component: String): Boolean {
        val pkg = component.substringBefore('/')
        val cls = component.substringAfter('/', "")
        return pkg == context.packageName &&
            (cls == LEGACY_CLASS || cls.endsWith(COMPONENT_SUFFIX))
    }
}
