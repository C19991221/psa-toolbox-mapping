package com.bandwa.openadb.presentation.main.fuel

import com.bandwa.openadb.util.FuelLedger
import com.bandwa.openadb.util.Utils

data class FuelLedgerUIState(
    val entries: List<FuelLedger.Entry> = emptyList(),

    val segments: Map<String, FuelLedger.Segment> = emptyMap(),

    /** 累计加油（分）。 */
    val totalCents: Int = 0,

    /** 平均每次（分）。 */
    val averageCents: Int = 0,

    val averagePer100Km: Float? = null,
    val averageCostPerKm: Float? = null,

    val promptEnabled: Boolean = false,

    /** 油箱容量，单位 0.01 L（53.00 L = 5300）。 */
    val tankCentiLiters: Int = Utils.FUEL_TANK_DEFAULT,

    /** 按加油记录反推出的建议容量（0.01 L）；与当前设定差得多才提示。 */
    val tankSuggestionCentiLiters: Int? = null,

    /** 上次用过的油价（分/升），弹窗里当默认值用。 */
    val lastPricePerLiterCents: Int? = null,
)
