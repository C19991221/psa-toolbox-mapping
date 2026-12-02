package com.bandwa.openadb.util.tbox

/** 帧内 1B 温度原始值到摄氏度的换算。 */
object OilTemperatureScale {

    // 机油与冷却液温度共用的原始值偏移：℃ = raw − 40。
    const val OFFSET_C: Int = -40

    fun isBoundaryRaw(raw: Int): Boolean = raw == 0x00 || raw == 0xFF

    fun celsius(raw: Int): Int = raw + OFFSET_C

    // 无数据或边界值（0x00/0xFF）显示 "--"，避免把无效值当温度。
    fun temperatureText(raw: Int?): String {
        if (raw == null || isBoundaryRaw(raw)) return "--"
        return "${celsius(raw)} ℃"
    }
}
