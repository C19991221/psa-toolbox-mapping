package com.bandwa.openadb.presentation.main.music

import com.bandwa.openadb.util.WheelMonitor

data class MusicSettingsUIState(
    val downloadProgress: Float = -1f,
    val downloadProgressText: String = "",
    /** 滚轮滤波是否开启。关掉后每次拨动都切歌（原厂行为）。 */
    val wheelFilter: Boolean = true,
    /** 上拨要连续拨几下才切一次（1~5），界面上正在编辑的值。 */
    val wheelUpDraft: Int = WheelMonitor.DEFAULT_UP_COUNT,
    /** 下拨要连续拨几下才切一次（1~5），界面上正在编辑的值。 */
    val wheelDownDraft: Int = WheelMonitor.DEFAULT_DOWN_COUNT,
    /** 上拨已保存生效的值（用来判断「有未保存的改动」）。 */
    val wheelUpSaved: Int = WheelMonitor.DEFAULT_UP_COUNT,
    /** 下拨已保存生效的值。 */
    val wheelDownSaved: Int = WheelMonitor.DEFAULT_DOWN_COUNT,
    /** 当前内存里已经记了多少条滚轮事件。 */
    val wheelCount: Int = 0,
) {
    /** 上下拨的次数与已保存的不一致 ⇒ 显示保存按钮并提示未保存。 */
    val wheelDirty: Boolean
        get() = wheelUpDraft != wheelUpSaved || wheelDownDraft != wheelDownSaved
}
