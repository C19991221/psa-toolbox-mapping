package com.bandwa.openadb.util

/**
 * 方向盘右滚轮滤波器：可配置「拨几下算一次切歌」。
 *
 * 现场问题：滚轮偶发自动切歌。原因是同一个物理拨动可能被上报多次
 * （MCU 的 keyState=2 是重复上报，服务里归一成 0 后与首发看起来一模一样），
 * 一次手势就变成两次切歌。
 *
 * 两道闸（与次数配置无关，永远生效）：
 *  1. **去抖**：同一方向、间隔小于 [debounceMs] 的重复上报直接丢弃，不计数。
 *     这一步专门吃掉「一次拨动两次上报」，否则它正好被当成「拨了一下」。
 *  2. **计数**：同方向连续 [required] 下（间隔在 [debounceMs, pairWindowMs] 内）
 *     才放行一次切歌，放行后计数清零。
 *
 * 次数由调用方每次传进来（[required]），上拨、下拨可以不一样：
 * 常见配置是上拨 2 下、下拨 1 下。`required = 1` 表示「每次有效拨动都切」，
 * 但重复上报仍会被去抖吃掉 —— 这正是关掉计数只要去抖时的行为。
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

        /** 记为一次有效拨动，但还没凑够 [required] 下，先不动。 */
        PENDING,

        /** 凑够了，放行一次切歌。 */
        TRIGGER,
    }

    data class Result(
        val decision: Decision,
        /** 距上一次**有效**拨动的间隔（毫秒）；首次为 -1。 */
        val gapMs: Long,
        /** 放行后是否已经清零（便于日志里看出配对完成）。 */
        val reset: Boolean,
        /** 这一下之后累计了几下（放行后为 0）。 */
        val counted: Int = 0,
        /** 这一次要求拨几下（日志里要能看到，否则看不出为什么没切）。 */
        val required: Int = 0,
    )

    private var lastDir = 0
    private var lastAt = 0L
    private var pending = 0

    /** 上一次用的次数要求。用户在界面上改了次数就清零重算，避免沿用旧配置的半截计数。 */
    private var lastNeed = 0

    /** 已经放行的次数，仅用于自检/日志。 */
    var triggered: Int = 0
        private set

    /** 被去抖吃掉的次数，仅用于自检/日志。 */
    var suppressed: Int = 0
        private set

    /**
     * @param direction +1 = 上拨（上一曲），-1 = 下拨（下一曲）
     * @param now 事件时间（`SystemClock.elapsedRealtime()` 或任何单调时钟）
     * @param required 这个方向要连续拨几下才放行（1~[MAX_REQUIRED]，超出范围会被夹住）
     */
    fun onEvent(direction: Int, now: Long, required: Int = DEFAULT_REQUIRED): Result {
        val need = required.coerceIn(MIN_REQUIRED, MAX_REQUIRED)

        // 用户在界面上改了次数：已累计的半截作废，从这一下重新数
        // （否则改成 1 下之后，之前累计的 1 下会让下一次拨动直接凑够）。
        if (lastNeed != 0 && lastNeed != need) {
            pending = 0
            lastDir = 0
        }
        lastNeed = need

        // 首次事件，或方向变了 ⇒ 重新开始计数
        if (lastDir != direction) {
            lastDir = direction
            lastAt = now
            pending = 1
            return if (pending >= need) fire(-1L, need) else Result(Decision.PENDING, -1L, false, pending, need)
        }

        val gap = now - lastAt
        if (gap < debounceMs) {
            // 同一次物理拨动的重复上报：不推进 lastAt，也不计数
            suppressed++
            return Result(Decision.DUPLICATE, gap, false, pending, need)
        }

        if (gap > pairWindowMs) {
            // 隔太久，算新的一轮的第一下
            lastAt = now
            pending = 1
            return if (pending >= need) fire(gap, need) else Result(Decision.PENDING, gap, false, pending, need)
        }

        lastAt = now
        pending++
        if (pending >= need) return fire(gap, need)
        return Result(Decision.PENDING, gap, false, pending, need)
    }

    private fun fire(gap: Long, need: Int): Result {
        pending = 0
        // 注意：这里**不能**把 lastDir 清零。放行之后，同一次拨动的重复上报还会再来一条，
        // 清了方向它就会被当成「新的一轮第一下」，等于把毛刺又计了一次
        // （回放 5 次拨动会切 4 次而不是 2 次，正是现场那个症状）。
        triggered++
        return Result(Decision.TRIGGER, gap, true, 0, need)
    }

    fun reset() {
        lastDir = 0
        lastAt = 0L
        pending = 0
        lastNeed = 0
    }

    companion object {
        /** 「每次有效拨动都切」—— 只要去抖，不要计数。 */
        const val MIN_REQUIRED = 1

        /** 最多要求拨 5 下。 */
        const val MAX_REQUIRED = 5

        const val DEFAULT_REQUIRED = 2
    }
}
