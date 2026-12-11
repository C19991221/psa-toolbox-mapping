package com.bandwa.openadb.presentation.main.tools

import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager.CarPropertyEventListener
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bandwa.openadb.config.RemoteEndpoints
import com.bandwa.openadb.util.CarGateway
import com.bandwa.openadb.util.HotFixUdisk.fixUdisk
import com.bandwa.openadb.util.Utils.getSystemProp
import com.bandwa.openadb.util.lb.LbClient
import com.bandwa.openadb.util.lb.LbJson
import com.bandwa.openadb.util.lb.LbPrefs
import com.bandwa.openadb.util.tbox.OilTemperatureScale
import com.bandwa.openadb.util.tbox.TboxRootProxyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ToolsSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ToolsSettingsUIState())
    val uiState = _uiState.asStateFlow()

    /** 本次进页面是否已经因为「读到里程」而自动补传过，防重复上传。 */
    private var mileageAutoSubmitted = false

    private val propertyEventListener = object : CarPropertyEventListener {
        override fun onChangeEvent(value: CarPropertyValue<*>?) {
            val raw = value?.value ?: return
            _uiState.update { state -> applyValue(state, value.propertyId, raw) }
        }

        override fun onErrorEvent(propId: Int, areaId: Int) {
            Log.d(TAG, "onErrorEvent ${propToString(propId)} area=$areaId")
        }
    }

    init {
        observeGateway()
        observeRootProxy()
        restoreLeaderboardState()
    }

    // ── 总里程排行榜 ──────────────────────────────────────────────────────
    //
    // 用户 m25755：「比总里程就行…同意的开关放在诊断里面那个里程显示后面。默认关。
    // 昵称让用户自己填写」。所以这里只做三件事：记住开关和昵称、上传、取榜。

    /** 从 prefs 恢复开关/昵称，并决定入口显不显示。 */
    private fun restoreLeaderboardState() {
        _uiState.update {
            it.copy(
                leaderboardAvailable = RemoteEndpoints.isLeaderboardConfigured,
                leaderboardEnabled = LbPrefs.isEnabled(context),
                leaderboardNick = LbPrefs.nick(context),
            )
        }
    }

    fun setLeaderboardEnabled(enabled: Boolean) {
        LbPrefs.setEnabled(context, enabled)
        _uiState.update { it.copy(leaderboardEnabled = enabled) }
        if (enabled) {
            // 刚打开就传一次，用户马上能在榜上看到自己，不用再点一下。
            submitLeaderboard()
        }
    }

    fun setLeaderboardNick(nick: String) {
        val cleaned = LbJson.normalizeNick(nick)
        LbPrefs.setNick(context, cleaned)
        _uiState.update { it.copy(leaderboardNick = cleaned) }
        // 昵称改了也重传一次，否则榜上一直是旧名字。
        if (_uiState.value.leaderboardEnabled) submitLeaderboard()
    }

    /**
     * 上传自己的总里程。
     *
     * 三个前置条件缺一不可：服务端部署过、开关打开、里程读到了。
     * 里程读不到就静默不动 —— 传个 -1 上去比不传更糟。
     *
     * [kmOverride] 给「刚读到里程」那条路径用：那时 [_uiState] 里还是旧值。
     */
    fun submitLeaderboard(kmOverride: Int? = null) {
        val state = _uiState.value
        if (!state.leaderboardAvailable || !state.leaderboardEnabled) return
        val km = kmOverride ?: state.totalMileageKm
        if (km < 0) return

        val base = RemoteEndpoints.leaderboardBase()
        val deviceId = LbPrefs.deviceId(context)
        val nick = state.leaderboardNick

        viewModelScope.launch {
            runCatching { LbClient.submit(base, deviceId, nick, km) }
                .onSuccess { board ->
                    LbPrefs.markUploaded(context, System.currentTimeMillis())
                    mileageAutoSubmitted = true
                    _uiState.update {
                        it.copy(
                            leaderboardError = "",
                            leaderboardJustUploadedRank = board.myRank,
                        )
                    }
                    refreshLeaderboard()
                }
                .onFailure { e ->
                    Log.w(TAG, "leaderboard submit failed: ${e.javaClass.simpleName} ${e.message}")
                    _uiState.update {
                        it.copy(leaderboardError = "上传失败：${e.message ?: "网络不通"}")
                    }
                }
        }
    }

    /**
     * 读到里程后的自动补传：本次进页面只补一次，且距上次上传不足 10 分钟就不补。
     *
     * 车机数据是异步来的，用户打开开关那一刻里程可能还是 -1；没有这条补传，
     * 开关开着但榜上永远没有自己。反过来不加节流，每次数据刷新都会传一遍，
     * 很快就会撞上服务端「上传太频繁」。
     */
    private fun submitLeaderboardOncePerSession(km: Int) {
        if (mileageAutoSubmitted) return
        val state = _uiState.value
        if (!state.leaderboardAvailable || !state.leaderboardEnabled) return
        if (km < 0) return
        if (System.currentTimeMillis() - LbPrefs.lastUploadAt(context) < 10 * 60 * 1000L) {
            mileageAutoSubmitted = true
            return
        }
        mileageAutoSubmitted = true
        submitLeaderboard(kmOverride = km)
    }

    /** 取榜单。开关关着就不取 —— 不想参与的人也不该白跑流量。 */
    fun refreshLeaderboard() {
        val state = _uiState.value
        if (!state.leaderboardAvailable || !state.leaderboardEnabled) return

        val base = RemoteEndpoints.leaderboardBase()
        val deviceId = LbPrefs.deviceId(context)

        _uiState.update { it.copy(leaderboardLoading = true, leaderboardError = "") }
        viewModelScope.launch {
            runCatching { LbClient.top(base, deviceId) }
                .onSuccess { board ->
                    _uiState.update {
                        it.copy(leaderboard = board, leaderboardLoading = false, leaderboardError = "")
                    }
                }
                .onFailure { e ->
                    Log.w(TAG, "leaderboard fetch failed: ${e.javaClass.simpleName} ${e.message}")
                    _uiState.update {
                        it.copy(
                            leaderboardLoading = false,
                            leaderboardError = "榜单加载失败：${e.message ?: "网络不通"}",
                        )
                    }
                }
        }
    }

    /** 维护诊断页进入时启动 root 代理；页面退出由 [onPageHidden] 收尾。 */
    fun onPageVisible() {
        // 每次进页面允许补传一次（节流仍由 10 分钟的 lastUploadAt 把关）。
        mileageAutoSubmitted = false
        TboxRootProxyManager.ensureStarted(context)
    }

    /** 维护诊断页退出：结束 root 代理并恢复 ADB 原状。 */
    fun onPageHidden() {
        TboxRootProxyManager.stopAndRestore(context)
    }

    // 收集 root 代理状态；油温与冷却液温度只在这两路成功解析时更新，其余情况显示 "--"。
    private fun observeRootProxy() {
        viewModelScope.launch {
            TboxRootProxyManager.state.collect { tboxState ->
                when (tboxState) {
                    is TboxRootProxyManager.State.Idle -> Unit

                    is TboxRootProxyManager.State.Starting -> {
                        _uiState.update {
                            it.copy(
                                engineOilTemperature = "--",
                                coolantTemperature = "--",
                            )
                        }
                    }

                    is TboxRootProxyManager.State.Connected -> {
                        val frame = tboxState.frame
                        _uiState.update {
                            it.copy(
                                engineOilTemperature = OilTemperatureScale.temperatureText(frame?.oilTempRaw),
                                coolantTemperature = OilTemperatureScale.temperatureText(frame?.coolantTempRaw),
                            )
                        }
                    }

                    is TboxRootProxyManager.State.Error -> {
                        Log.d(TAG, "tbox proxy error: ${tboxState.message}")
                        _uiState.update {
                            it.copy(
                                engineOilTemperature = "--",
                                coolantTemperature = "--",
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onCleared() {
        CarGateway.unregister(propertyEventListener)
        super.onCleared()
    }

    private fun observeGateway() {
        CarGateway.ensureStarted(context)

        viewModelScope.launch(Dispatchers.IO) {
            CarGateway.manager.collect { manager ->
                if (manager == null) {
                    _uiState.value = ToolsSettingsUIState()
                    return@collect
                }

                _uiState.update { it.copy(isOnlyUnlockTrunkUsable = true) }

                WATCHED_PROPERTIES.forEach { prop ->
                    val value = try {
                        manager.getProperty<Any>(prop, 0)?.value
                    } catch (e: Exception) {
                        Log.d(TAG, "Snapshot read ${propToString(prop)} failed: ${e.javaClass.simpleName} ${e.message}")
                        null
                    }
                    if (value != null) {
                        _uiState.update { state -> applyValue(state, prop, value) }
                    }
                }

                WATCHED_PROPERTIES.forEach { prop ->
                    CarGateway.register(propertyEventListener, prop, rateOf(prop))
                }
            }
        }
    }

    private fun applyValue(state: ToolsSettingsUIState, propId: Int, raw: Any): ToolsSettingsUIState {
        return when (propId) {
            INFO_VIN -> state.copy(vinCode = raw as? String ?: state.vinCode)

            INFO_VIN_MATCH_STATE -> {
                val match = raw as? Int ?: return state
                state.copy(isVinCodeMatchSystem = vinCodeMatchConvert(match))
            }

            VEHICLE_TOTAL_MILEAGE -> {
                val km = raw as? Float ?: return state
                val whole = km.toInt()
                // 里程同时留一份整数给排行榜用 —— 界面显示那串带单位的是给人看的，
                // 上传要的是干净的数值，不能反过来从 "12345KM" 里解析。
                //
                // 读到里程后如果开关是开的、而这次开页面还没传过，就顺手传一次：
                // 用户打开开关的那一刻可能还没读到里程（车机数据是异步来的），
                // 不在这里补一次就会一直「开启了但榜上没有我」。
                if (whole != state.totalMileageKm) {
                    submitLeaderboardOncePerSession(whole)
                }
                state.copy(totalMileage = "${whole}KM", totalMileageKm = whole)
            }

            VEHICLE_REMAINING_OIL -> {
                val percent = raw as? Int ?: return state
                state.copy(remainOilPresent = "$percent%")
            }

            VEHICLE_AUTONOMIE_CYCLE -> {
                val km = raw as? Int ?: return state
                state.copy(remainDriveDistance = "${km}KM")
            }

            VEHICLE_FUEL_CONSUMPTION -> {
                val raw60 = raw as? Int ?: return state
                state.copy(
                    tripOilConsumption = String.format(Locale.ROOT, "%.3fL", raw60.toDouble() / 1_000_000)
                )
            }

            BODY_STEERING_WHEEL_STEERING_ANGLE -> {
                val angle = raw as? Int ?: return state
                state.copy(steeringAngle = "$angle°")
            }

            PERF_VEHICLE_SPEED -> {
                val speed = raw as? Float ?: return state
                state.copy(currentSpeed = String.format(Locale.ROOT, "%.0f km/h", speed))
            }

            GEAR -> {
                val gear = raw as? Int ?: return state
                state.copy(currentGearMode = gearConvert(gear))
            }

            BODY_DOOR_REAR_UNLOCKDOOR_MODE -> {
                val mode = raw as? Int ?: return state
                state.copy(
                    isOnlyUnlockTrunkUsable = true,
                    isOnlyUnlockTrunk = mode == 2
                )
            }

            else -> state
        }
    }

    fun changeOnlyUnlockTrunk(checked: Boolean) {
        if (getSystemProp("persist.sys.mcu_version") != "T93RR") {
            Toast.makeText(context, "抱歉，仅适配标致408", Toast.LENGTH_SHORT).show()
            return
        }
        val manager = CarGateway.manager.value
        if (manager == null) {
            Toast.makeText(context, "CarService 未连接，请稍后重试", Toast.LENGTH_SHORT).show()
            return
        }
        val mode = if (checked) MODE_UNLOCK_TRUNK_ONLY else MODE_UNLOCK_ALL_DOORS
        val ok = try {
            manager.setIntProperty(BODY_DOOR_REAR_UNLOCKDOOR_MODE_SET, 0, mode)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Set trunk-only unlock failed: ${e.javaClass.simpleName} ${e.message}")
            false
        }
        if (!ok) {
            Toast.makeText(context, "设置失败，请重试", Toast.LENGTH_SHORT).show()
            return
        }

        _uiState.update { it.copy(isOnlyUnlockTrunk = checked) }
        if (checked) {
            Toast.makeText(context, "已启用仅解锁后备箱", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "已禁用仅解锁后备箱", Toast.LENGTH_SHORT).show()
        }
    }

    fun fixUDisk() {
        val manager = CarGateway.manager.value
        if (manager == null) {
            Toast.makeText(context, "CarService 未连接，请稍后重试", Toast.LENGTH_SHORT).show()
            return
        }
        fixUdisk(context, manager)
    }

    private fun gearConvert(gearOriNum: Int): String {
        return when (gearOriNum) {
            1 -> "N"
            2 -> "R"
            4 -> "P"
            8 -> "D"
            16 -> "M"
            else -> "检测失败"
        }
    }

    private fun vinCodeMatchConvert(matchState: Int): String {
        return when (matchState) {
            1 -> "正常"
            0 -> "异常"
            else -> "检测失败"
        }
    }

    private fun rateOf(propId: Int): Float {
        return when (propId) {
            BODY_STEERING_WHEEL_STEERING_ANGLE -> 2.0f

            PERF_VEHICLE_SPEED -> 2.0f
            else -> 1.0f
        }
    }

    private fun propToString(propId: Int): String {
        return when (propId) {
            INFO_VIN -> "INFO_VIN"
            INFO_VIN_MATCH_STATE -> "INFO_VIN_MATCH_STATE"
            VEHICLE_TOTAL_MILEAGE -> "VEHICLE_TOTAL_MILEAGE"
            VEHICLE_REMAINING_OIL -> "VEHICLE_REMAINING_OIL"
            VEHICLE_AUTONOMIE_CYCLE -> "VEHICLE_AUTONOMIE_CYCLE"
            VEHICLE_FUEL_CONSUMPTION -> "VEHICLE_FUEL_CONSUMPTION"
            BODY_STEERING_WHEEL_STEERING_ANGLE -> "BODY_STEERING_WHEEL_STEERING_ANGLE"
            PERF_VEHICLE_SPEED -> "PERF_VEHICLE_SPEED"
            GEAR -> "GEAR_SELECTION_NEW"
            BODY_DOOR_REAR_UNLOCKDOOR_MODE -> "BODY_DOOR_REAR_UNLOCKDOOR_MODE"
            else -> "0x%08X".format(Locale.ROOT, propId)
        }
    }

    companion object {
        private const val TAG = "ToolsSettingsVM"

        private const val INFO_VIN = 0x11100100

        private const val INFO_VIN_MATCH_STATE = 0x2140f3f3

        private const val VEHICLE_TOTAL_MILEAGE = 0x2160f338

        private const val VEHICLE_REMAINING_OIL = 0x2140f334

        private const val VEHICLE_AUTONOMIE_CYCLE = 0x2140f525

        private const val VEHICLE_FUEL_CONSUMPTION = 0x2140f335

        private const val BODY_STEERING_WHEEL_STEERING_ANGLE = 0x21400ae5

        private const val PERF_VEHICLE_SPEED = 0x11600207

        private const val GEAR = 0x2140210F

        private const val BODY_DOOR_REAR_UNLOCKDOOR_MODE = 0x21400978

        private const val BODY_DOOR_REAR_UNLOCKDOOR_MODE_SET = 0x21400977

        private const val MODE_UNLOCK_ALL_DOORS = 1
        private const val MODE_UNLOCK_TRUNK_ONLY = 2

        private val WATCHED_PROPERTIES = intArrayOf(
            INFO_VIN,
            INFO_VIN_MATCH_STATE,
            VEHICLE_TOTAL_MILEAGE,
            VEHICLE_REMAINING_OIL,
            VEHICLE_AUTONOMIE_CYCLE,
            VEHICLE_FUEL_CONSUMPTION,
            BODY_STEERING_WHEEL_STEERING_ANGLE,
            GEAR,
            PERF_VEHICLE_SPEED,
            BODY_DOOR_REAR_UNLOCKDOOR_MODE,
        )
    }
}
