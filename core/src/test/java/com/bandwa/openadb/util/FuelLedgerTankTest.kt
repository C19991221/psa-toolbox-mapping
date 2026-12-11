package com.bandwa.openadb.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 油箱容量改成「0.01 L」之后的三件事：格式化、按百分比估算升数、按加油记录反推容量。
 *
 * 反推那条是新加的（用户 m24892「可根据每次百分比加油量推算出来的总容量推荐用户设置」），
 * 这里锁住它的边界：没填油价不能推、涨幅非正不能推、脏数据要被 20~200 L 的区间挡掉。
 */
class FuelLedgerTankTest {

    private fun entry(
        amountCents: Int,
        before: Int,
        after: Int,
        priceCents: Int? = null,
        litersCenti: Int? = null,
        manual: Boolean = false,
    ) = FuelLedger.Entry(
        id = "t$amountCents",
        timestamp = 0L,
        amountCents = amountCents,
        percentBefore = before,
        percentAfter = after,
        totalMileageKm = null,
        manual = manual,
        pricePerLiterCents = priceCents,
        litersCenti = litersCenti,
    )

    @Test
    fun tankFormatsTwoDecimals() {
        assertEquals("53.00", FuelLedger.formatTank(5300))
        assertEquals("53.50", FuelLedger.formatTank(5350))
        assertEquals("8.05", FuelLedger.formatTank(805))
    }

    @Test
    fun refueledLitersUsesCentiLiters() {
        // 53.00 L 涨 50% ⇒ 26.5 L
        assertEquals(26.5f, FuelLedger.refueledLiters(entry(100, 20, 70), 5300)!!, 0.01f)
        // 53.50 L 涨 40% ⇒ 21.4 L
        assertEquals(21.4f, FuelLedger.refueledLiters(entry(100, 30, 70), 5350)!!, 0.01f)
    }

    @Test
    fun estimateTankFromAmountAndPrice() {
        // 300 元 ÷ 8.00 元/L = 37.5 L，油量涨 70% ⇒ 容量 ≈ 53.57 L
        val estimate = FuelLedger.estimateTankCentiLiters(
            listOf(entry(30000, 10, 80, priceCents = 800))
        )
        assertEquals(5357, estimate)
    }

    @Test
    fun estimateTankPrefersRecordedLiters() {
        // 记录里已经存了真实升数（36.25 L，涨 70%）⇒ 不应再用金额反算
        val estimate = FuelLedger.estimateTankCentiLiters(
            listOf(entry(29000, 10, 80, priceCents = 800, litersCenti = 3625))
        )
        assertEquals(5178, estimate)
    }

    @Test
    fun estimateTankSkipsEntriesWithoutPrice() {
        assertNull(FuelLedger.estimateTankCentiLiters(listOf(entry(30000, 10, 80))))
        assertNull(FuelLedger.estimateTankCentiLiters(listOf(entry(30000, 10, 80, priceCents = 0))))
    }

    @Test
    fun estimateTankSkipsManualAndNonPositiveDelta() {
        assertNull(FuelLedger.estimateTankCentiLiters(listOf(entry(30000, 10, 80, priceCents = 800, manual = true))))
        assertNull(FuelLedger.estimateTankCentiLiters(listOf(entry(30000, 80, 10, priceCents = 800))))
        assertNull(FuelLedger.estimateTankCentiLiters(listOf(entry(30000, 10, 10, priceCents = 800))))
    }

    @Test
    fun estimateTankMedianResistsOutlier() {
        // 三次正常读数（≈53 L）+ 一次脏数据（涨 1% 会推出 3750 L）⇒ 中位数仍落在 53 L 附近
        val estimate = FuelLedger.estimateTankCentiLiters(
            listOf(
                entry(30000, 10, 80, priceCents = 800),
                entry(30000, 20, 90, priceCents = 800),
                entry(30000, 0, 70, priceCents = 800),
                entry(30000, 50, 51, priceCents = 800),
            )
        )
        assert(estimate != null && estimate in 5000..5600) { "estimate=$estimate" }
    }

    @Test
    fun consumptionUsesCentiLiterTank() {
        val a = entry(20000, 10, 80, priceCents = 800).copy(id = "a", timestamp = 1L, totalMileageKm = 1000f)
        val b = entry(20000, 20, 90, priceCents = 800).copy(id = "b", timestamp = 2L, totalMileageKm = 1500f)
        // 53.00 L 掉了 60% ⇒ 31.8 L，跑 500 km ⇒ 6.36 L/100km
        val segment = FuelLedger.consumptionByEntry(listOf(a, b), 5300)["b"]!!
        assertEquals(31.8f, segment.liters, 0.01f)
        assertEquals(6.36f, segment.per100Km, 0.01f)
    }
}
