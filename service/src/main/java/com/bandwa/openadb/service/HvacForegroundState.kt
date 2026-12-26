package com.bandwa.openadb.service

/**
 * 把「空调是否在前台」和「实体空调键开关」合成一个状态发给 Hook。
 *
 * 按键路径与轮询路径都调用 [update]，这里做去重，避免同一个有效值重复发事件；
 * 不管哪条路径先发现状态变化，另一条路径随后看到的都是同一份结果。
 */
class HvacForegroundState(
    private val onChange: (Boolean) -> Unit,
) {
    @Volatile
    var foreground: Boolean = false
        private set

    private var lastEffective: Boolean = false

    @Synchronized
    fun update(shouldHook: Boolean, foreground: Boolean) {
        this.foreground = foreground
        emit(shouldHook && foreground)
    }

    @Synchronized
    fun disable() {
        foreground = false
        emit(false)
    }

    private fun emit(effective: Boolean) {
        if (lastEffective == effective) return
        lastEffective = effective
        onChange(effective)
    }
}
