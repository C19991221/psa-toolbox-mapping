package com.bandwa.openadb.util

/**
 * 方向盘右滚轮的「两次才切一次」滤波器。
 *
 * 现场问题：滚轮偶发自动切歌。原因是同一个物理拨动可能被上报多次
 * （MCU 的 keyState=2 是重复上报，服务里归一成 0 后与首发看起来一模一样），
 * 一次手势就变成两次切歌。
 *
 * 两道闸：
 *  1. **去抖**：同一方向、间隔小于 [DEBOUNCE_MS] 的重复上报直接丢弃，不计数。
 *     这一步专门吃掉「一次拨动两次上报」，否则它正好被当成「拨了两下」。
 *  2. **配对**：同方向要连续两次（间隔在 [DEBOUNCE_MS, PAIR_WINDOW_MS] 内）才放行一次，
 *     放行后计数清零 —— 这就是用户要的「连续滚动两次才触发一次」。
 *
 * 反向拨动会把上一次的方向作废（上是上、下是下，不混算）。
 *
 * 纯逻辑、无 Android 依赖，方便离线单测与回放日志。
 */
class WheelFilter(
    private val debounceMs: Long = WheelMonitor.DEBOUNCE_MS,
    private val pairWindowMs: Long = WheelMonitor.PAIR_WINDOW_MS,
) {

    enum class Decision {
        /** 同一次拨动的重复上报，丢弃。 */
        DUPLICATE,

        /** 记为一次有效拨动，但还没凑够两次，先不动。 */
        PENDING,

        /** 凑够两次，放行一次切歌。 */
        TRIGGER,
    }

    data class Result(
        val decision: Decision,
        /** 距上一次**有效**拨动的间隔（毫秒）；首次为 -1。 */
        val gapMs: Long,
        /** 放行后是否已经清零（便于日志里看出配对完成）。 */
        val reset: Boolean,
    )

    private var lastDir = 0
    private var lastAt = 0L
    private var pending = 0

    /** 已经放行的次数，仅用于自检/日志。 */
    var triggered: Int = 0
        private set

    /** 被去抖吃掉的次数，仅用于自检/日志。 */
    var suppressed: Int = 0
        private set

    /**
     * @param direction +1 = 上拨（上一曲），-1 = 下拨（下一曲）
     * @param now 事件时间（`SystemClock.elapsedRealtime()` 或任何单调时钟）
     */
    fun onEvent(direction: Int, now: Long): Result {
        // 首次事件，或方向变了 ⇒ 重新开始配对
        if (lastDir != direction) {
            lastDir = direction
            lastAt = now
            pending = 1
            return Result(Decision.PENDING, -1L, false)
        }

        val gap = now - lastAt
        if (gap < debounceMs) {
            // 同一次物理拨动的重复上报：不推进 lastAt，也不计数
            suppressed++
            return Result(Decision.DUPLICATE, gap, false)
        }

        if (gap > pairWindowMs) {
            // 隔太久，算新的一轮的第一下
            lastAt = now
            pending = 1
            return Result(Decision.PENDING, gap, false)
        }

        lastAt = now
        pending++
        if (pending >= 2) {
            pending = 0
            // 注意：这里**不能**把 lastDir 清零。放行之后，同一次拨动的重复上报还会再来一条，
            // 清了方向它就会被当成「新的一轮第一下」，等于把毛刺又计了一次
            // （回放 5 次拨动会切 4 次而不是 2 次，正是现场那个症状）。
            triggered++
            return Result(Decision.TRIGGER, gap, true)
        }
        return Result(Decision.PENDING, gap, false)
    }

    fun reset() {
        lastDir = 0
        lastAt = 0L
        pending = 0
    }
}
