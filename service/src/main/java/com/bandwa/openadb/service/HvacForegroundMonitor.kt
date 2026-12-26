package com.bandwa.openadb.service

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 轻量轮询空调前台；按键路径会实时判定并同步同一份状态，不依赖无障碍服务。 */
class HvacForegroundMonitor(
    private val context: Context,
    private val onChanged: (Boolean) -> Unit,
) {
    private var scope: CoroutineScope? = null

    @Volatile
    private var running = false
    private var pollJob: Job? = null
    private var lastReported: Boolean? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        lastReported = null
        val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = monitorScope

        pollJob = monitorScope.launch {
            while (isActive) {
                refreshNow()
                delay(POLL_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        running = false
        pollJob?.cancel()
        pollJob = null
        scope?.cancel()
        scope = null
    }

    fun refresh() {
        if (!running) return
        scope?.launch { refreshNow() }
    }

    @Synchronized
    private fun refreshNow() {
        if (!running) return
        val foreground = HvacForeground.isTop(context)
        if (lastReported != foreground) {
            lastReported = foreground
            onChanged(foreground)
        }
    }

    private companion object {
        const val POLL_MS = 500L
    }
}
