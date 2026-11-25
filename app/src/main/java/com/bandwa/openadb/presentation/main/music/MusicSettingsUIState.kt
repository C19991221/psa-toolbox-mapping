package com.bandwa.openadb.presentation.main.music

data class MusicSettingsUIState(
    val downloadProgress: Float = -1f,
    val downloadProgressText: String = "",
    /** 滚轮滤波是否开启（连续两次才切一次）。 */
    val wheelFilter: Boolean = true,
    /** 当前内存里已经记了多少条滚轮事件。 */
    val wheelCount: Int = 0,
)
