package com.bandwa.openadb.presentation.main.tools

import com.bandwa.openadb.util.lb.LbBoard

data class ToolsSettingsUIState(
    val currentGearMode: String = "读取中",
    val remainOilPresent: String = "读取中",
    val remainDriveDistance: String = "读取中",
    val vinCode: String = "读取中",
    val totalMileage: String = "读取中",
    val isVinCodeMatchSystem: String = "读取中",
    val steeringAngle: String = "读取中",
    val currentSpeed: String = "读取中",
    // 机油温度与冷却液温度走 TBOX D-Bus（车机属性里没有这两项），读不到时显示 "--"。
    val engineOilTemperature: String = "--",
    val coolantTemperature: String = "--",
    val tripOilConsumption: String = "读取中",
    val isOnlyUnlockTrunk: Boolean = false,
    val isOnlyUnlockTrunkUsable: Boolean = false,
    // ── 总里程排行榜 ────────────────────────────────────────────────────
    /** 服务端部署过才显示这条入口。 */
    val leaderboardAvailable: Boolean = false,
    /** 「同意上传」开关，默认关。 */
    val leaderboardEnabled: Boolean = false,
    /** 自己的昵称，空串表示还没填。 */
    val leaderboardNick: String = "",
    /** 总里程的整数值（KM），读不到时为 -1，用来判断能不能上传。 */
    val totalMileageKm: Int = -1,
    /** 正在取榜单。 */
    val leaderboardLoading: Boolean = false,
    /** 榜单加载失败的原因，空串表示没问题。 */
    val leaderboardError: String = "",
    /** 已取到的榜单。 */
    val leaderboard: LbBoard = LbBoard(),
    /** 上一次上传成功后服务器给的名次，0 表示还没传过。 */
    val leaderboardJustUploadedRank: Int = 0
)
