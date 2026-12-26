package com.bandwa.openadb.presentation.main.system

data class SystemSettingsUIState(
    val isAdbSwitchChecked: Boolean = false,
    val isProxyAirConditionChecked: Boolean = false,
    /** false = 电源键切 AC 状态；true = 开关整个空调整机 */
    val isHvacPowerMode: Boolean = false,
    val isFullscreenGestureChecked: Boolean = false,
    val isAutoBrightAvmChecked: Boolean = false,
    val isAdbEnable: Boolean = false,
    val isFotaEnabled: Boolean = true,
    val isFotaInstalled: Boolean = true,

    val webContent: String = "加载中...",
)
