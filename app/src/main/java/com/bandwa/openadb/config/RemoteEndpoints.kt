package com.bandwa.openadb.config

import com.bandwa.openadb.BuildConfig

/**
 * 在线功能的服务地址不随仓库提供，构建时注入（见 README「部署配置」）。
 * 未配置时 [ota] / [info] / [lb] 返回空串，调用方据此禁用对应功能。
 */
object RemoteEndpoints {

    private val otaBase = BuildConfig.OTA_BASE.trimEnd('/')
    private val infoBase = BuildConfig.INFO_BASE.trimEnd('/')
    private val lbBase = BuildConfig.LB_BASE.trimEnd('/')

    val isOtaConfigured: Boolean get() = otaBase.isNotEmpty()

    /** 里程排行榜是否部署过。没部署时界面不显示排行入口。 */
    val isLeaderboardConfigured: Boolean get() = lbBase.isNotEmpty()

    fun ota(path: String): String = if (otaBase.isEmpty()) "" else otaBase + path

    fun info(path: String): String = if (infoBase.isEmpty()) "" else infoBase + path

    /** 排行榜根地址（不带结尾斜杠），未配置时为空串。 */
    fun leaderboardBase(): String = lbBase
}
