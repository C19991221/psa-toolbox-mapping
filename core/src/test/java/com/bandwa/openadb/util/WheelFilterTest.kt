package com.bandwa.openadb.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滚轮滤波器的离线验证（纯 JVM，不碰 Android）。
 *
 * 所有用例都用显式时间戳喂入，不依赖真实时钟。
 * 窗口常量：去抖 150ms、配对 1500ms。
 */
class WheelFilterTest {

    private val up = 1
    private val down = -1

    @Test
    fun `单次拨动不放行`() {
        val f = WheelFilter()
        val r = f.onEvent(up, 1_000)
        assertEquals(WheelFilter.Decision.PENDING, r.decision)
        assertFalse(r.reset)
    }

    @Test
    fun `同方向连续两次放行一次`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000)
        val r = f.onEvent(up, 1_400)
        assertEquals(WheelFilter.Decision.TRIGGER, r.decision)
        assertTrue(r.reset)
        assertEquals(1, f.triggered)
    }

    /**
     * 现场问题的核心用例：一次物理拨动被 MCU 上报两次
     * （首发 keyState=0，紧接着 keyState=2 归一成 0），不能被当成"拨了两次"。
     */
    @Test
    fun `一次拨动被上报两次只算一次`() {
        val f = WheelFilter()
        val first = f.onEvent(up, 1_000)
        val dup = f.onEvent(up, 1_030)   // 同一次拨动的重复上报
        assertEquals(WheelFilter.Decision.PENDING, first.decision)
        assertEquals(WheelFilter.Decision.DUPLICATE, dup.decision)
        assertEquals(1, f.suppressed)
        assertEquals(0, f.triggered)     // 关键：不能被误判成两次而切歌
    }

    /**
     * 上报两次 + 用户真的拨了第二下 ⇒ 正好放行一次。
     * 这是滤波打开后的标准手感。
     */
    @Test
    fun `重复上报加第二次拨动只切一次`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000)                    // 第 1 次拨动（首发）
        f.onEvent(up, 1_030)                    // 同一次拨动的重复上报
        val r = f.onEvent(up, 1_600)            // 第 2 次真实拨动
        assertEquals(WheelFilter.Decision.TRIGGER, r.decision)
        assertEquals(1, f.triggered)

        // 再来一轮，仍然只切一次
        f.onEvent(up, 3_000)
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 3_400).decision)
        assertEquals(2, f.triggered)
    }

    @Test
    fun `间隔太久不算同一次`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000)
        val r = f.onEvent(up, 5_000)  // 远超 1500ms 配对窗口
        assertEquals(WheelFilter.Decision.PENDING, r.decision)
        assertEquals(0, f.triggered)
    }

    @Test
    fun `换方向重新配对`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000)
        val r = f.onEvent(down, 1_300)  // 还没凑够两次就反拨 ⇒ 重新算第 1 次
        assertEquals(WheelFilter.Decision.PENDING, r.decision)
        assertEquals(0, f.triggered)

        // 下拨的第二下才放行，且只是一次
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(down, 1_700).decision)
        assertEquals(1, f.triggered)
    }

    @Test
    fun `上拨下拨交替不会放行`() {
        val f = WheelFilter()
        repeat(10) { i ->
            val r = f.onEvent(if (i % 2 == 0) up else down, 1_000L + i * 300L)
            assertEquals(WheelFilter.Decision.PENDING, r.decision)
        }
        assertEquals(0, f.triggered)
    }

    @Test
    fun `reset 之后重新开始`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000)
        f.reset()
        assertEquals(WheelFilter.Decision.PENDING, f.onEvent(up, 1_100).decision)
        assertEquals(0, f.triggered)
    }

    @Test
    fun `自定义窗口生效`() {
        val f = WheelFilter(debounceMs = 500, pairWindowMs = 2_000)
        f.onEvent(up, 1_000)
        // 300ms 在默认窗口里算有效拨动，这里小于 500ms 应被当成重复上报
        assertEquals(WheelFilter.Decision.DUPLICATE, f.onEvent(up, 1_300).decision)
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 1_600).decision)
    }

    /**
     * 回放一段真实可能出现的毛刺序列：每次拨动被上报两次、用户拨了 5 下，
     * 期望恰好切 2 次（第 5 下还在等第二下）。
     */
    @Test
    fun `毛刺序列回放只切应有次数`() {
        val f = WheelFilter()
        var now = 10_000L
        var rolls = 0
        repeat(5) {
            f.onEvent(up, now)            // 首发
            f.onEvent(up, now + 40)       // 重复上报
            now += 600
            rolls++
        }
        // 5 次真实拨动 ⇒ 2 次触发（成对的），第 5 次挂着等
        assertEquals(2, f.triggered)
        assertEquals(5, rolls)
    }

    // ===== 可配置次数（1~5，上拨下拨各自独立）=====

    /** 上拨 2 下、下拨 1 下：用户 m07200 要的用法。 */
    @Test
    fun `上拨两下下拨一下各自独立`() {
        val f = WheelFilter()
        // 上拨：第 1 下不动，第 2 下才切
        assertEquals(WheelFilter.Decision.PENDING, f.onEvent(up, 1_000, required = 2).decision)
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 1_400, required = 2).decision)
        assertEquals(1, f.triggered)

        // 下拨：1 下就切
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(down, 2_000, required = 1).decision)
        assertEquals(2, f.triggered)
    }

    /** 次数 = 1 时，重复上报仍然被吃掉，但每下有效拨动都切。 */
    @Test
    fun `次数为一也要吃重复上报`() {
        val f = WheelFilter()
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 1_000, required = 1).decision)
        // 同一次拨动的重复上报
        assertEquals(WheelFilter.Decision.DUPLICATE, f.onEvent(up, 1_030, required = 1).decision)
        assertEquals(1, f.triggered)
        assertEquals(1, f.suppressed)
    }

    /** 要 3 下：前两下累计，第 3 下才切。 */
    @Test
    fun `设成三下要拨满三下`() {
        val f = WheelFilter()
        val r1 = f.onEvent(up, 1_000, required = 3)
        val r2 = f.onEvent(up, 1_400, required = 3)
        assertEquals(WheelFilter.Decision.PENDING, r1.decision)
        assertEquals(WheelFilter.Decision.PENDING, r2.decision)
        assertEquals(2, r2.counted)
        assertEquals(0, f.triggered)

        val r3 = f.onEvent(up, 1_800, required = 3)
        assertEquals(WheelFilter.Decision.TRIGGER, r3.decision)
        assertEquals(1, f.triggered)
    }

    /** 要 5 下（上限）：照样能凑满。 */
    @Test
    fun `设成五下能凑满`() {
        val f = WheelFilter()
        var last = WheelFilter.Decision.PENDING
        repeat(5) { i ->
            last = f.onEvent(up, 1_000L + i * 400L, required = 5).decision
        }
        assertEquals(WheelFilter.Decision.TRIGGER, last)
        assertEquals(1, f.triggered)
    }

    /** 超出 1~5 的值被夹住，不会变成「永远不切」或「算术异常」。 */
    @Test
    fun `次数越界被夹到一到五`() {
        val f = WheelFilter()
        // 0 被夹成 1 ⇒ 第一下就切
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 1_000, required = 0).decision)
        // 99 被夹成 5 ⇒ 拨 4 下都不切
        val g = WheelFilter()
        repeat(4) { i ->
            assertEquals(WheelFilter.Decision.PENDING, g.onEvent(down, 1_000L + i * 400L, required = 99).decision)
        }
        assertEquals(0, g.triggered)
    }

    /**
     * 中途改次数：已累计的半截作废，从这一下重新数。
     * 否则「从 2 下改成 1 下」时，之前挂着的那 1 下会让下一次拨动立刻切，
     * 用户会以为是新配置没生效。
     */
    @Test
    fun `改次数后不沿用旧的半截计数`() {
        val f = WheelFilter()
        f.onEvent(up, 1_000, required = 2)   // 累计 1 下，等第二下
        // 改成 1 下：这一下本身就是新配置的第一下，直接切
        assertEquals(WheelFilter.Decision.TRIGGER, f.onEvent(up, 1_400, required = 1).decision)
        assertEquals(1, f.triggered)
    }
}
