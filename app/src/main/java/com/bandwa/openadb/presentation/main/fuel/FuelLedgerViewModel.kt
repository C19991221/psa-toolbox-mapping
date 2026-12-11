package com.bandwa.openadb.presentation.main.fuel

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bandwa.openadb.util.FuelLedger
import com.bandwa.openadb.util.Utils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class FuelLedgerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _uiState = MutableStateFlow(FuelLedgerUIState())
    val uiState = _uiState.asStateFlow()

    private val prefs = context.getSharedPreferences(Utils.PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // 油箱容量 v5.3.16 之后改成「0.01 L」存，老键是整数升 ⇒ 读不到新键时按旧键 ×100 迁移。
        val legacyTank = prefs.getInt(Utils.FUEL_TANK_LEGACY_KEY, 0)
        val storedTank = if (prefs.contains(Utils.FUEL_TANK_KEY)) {
            prefs.getInt(Utils.FUEL_TANK_KEY, Utils.FUEL_TANK_DEFAULT)
        } else if (legacyTank > 0) {
            legacyTank * 100
        } else {
            Utils.FUEL_TANK_DEFAULT
        }
        _uiState.update {
            it.copy(
                promptEnabled = prefs.getBoolean(Utils.FUEL_PROMPT_KEY, false),
                tankCentiLiters = storedTank.takeIf { tank -> tank > 0 } ?: Utils.FUEL_TANK_DEFAULT,
                lastPricePerLiterCents = prefs.getInt(Utils.FUEL_LAST_PRICE_KEY, 0)
                    .takeIf { price -> price > 0 },
            )
        }
        reload()
    }

    fun reload() = viewModelScope.launch {
        val tankCentiLiters = _uiState.value.tankCentiLiters
        val entries = withContext(Dispatchers.IO) {
            FuelLedger.readAll(context).sortedByDescending { it.timestamp }
        }
        _uiState.update { it.withDerived(entries, tankCentiLiters) }
    }

    fun setPromptEnabled(enabled: Boolean) {
        // 用 commit() 而不是 apply()：apply 是异步落盘，用户切完开关立刻退出/强停进程时
        // 这次写入可能还没写进文件，下次进来开关又变回关闭（实测反馈过）。
        prefs.edit().putBoolean(Utils.FUEL_PROMPT_KEY, enabled).commit()
        _uiState.update { it.copy(promptEnabled = enabled) }
        val message = if (enabled) "已开启加油记账提醒" else "已关闭加油记账提醒"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun setTankCentiLiters(centiLiters: Int) {
        prefs.edit().putInt(Utils.FUEL_TANK_KEY, centiLiters).commit()
        _uiState.update {
            it.withDerived(it.entries, centiLiters)
        }
    }

    fun deleteEntry(entry: FuelLedger.Entry) = viewModelScope.launch {
        withContext(Dispatchers.IO) { FuelLedger.delete(context, entry) }
        reload()
    }

    fun updateEntryAmount(
        entry: FuelLedger.Entry,
        amountCents: Int,
        pricePerLiterCents: Int? = entry.pricePerLiterCents,
        litersCenti: Int? = entry.litersCenti,
    ) = viewModelScope.launch {
        rememberPrice(pricePerLiterCents)
        val updated = withContext(Dispatchers.IO) {
            FuelLedger.updateAmount(context, entry, amountCents, pricePerLiterCents, litersCenti)
        }
        val message = if (updated) {
            "已更新金额 ${FuelLedger.formatYuanWithSymbol(amountCents)}"
        } else {
            "保存失败，请重试"
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        reload()
    }

    fun addManualEntry(
        amountCents: Int,
        pricePerLiterCents: Int? = null,
        litersCenti: Int? = null,
    ) = viewModelScope.launch {
        rememberPrice(pricePerLiterCents)
        val appended = withContext(Dispatchers.IO) {
            FuelLedger.append(
                context,
                FuelLedger.Entry(
                    timestamp = System.currentTimeMillis(),
                    amountCents = amountCents,
                    percentBefore = -1,
                    percentAfter = -1,
                    totalMileageKm = null,
                    manual = true,
                    pricePerLiterCents = pricePerLiterCents,
                    litersCenti = litersCenti,
                ),
            )
        }
        if (appended) {
            Toast.makeText(
                context,
                "已补录加油 ${FuelLedger.formatYuanWithSymbol(amountCents)}",
                Toast.LENGTH_SHORT,
            ).show()
        }
        reload()
    }

    /** 记住这次填的油价，下次弹窗直接带出来，用户不用每次重填。 */
    private fun rememberPrice(pricePerLiterCents: Int?) {
        if (pricePerLiterCents == null || pricePerLiterCents <= 0) return
        prefs.edit().putInt(Utils.FUEL_LAST_PRICE_KEY, pricePerLiterCents).apply()
        _uiState.update { it.copy(lastPricePerLiterCents = pricePerLiterCents) }
    }

    private fun FuelLedgerUIState.withDerived(
        entries: List<FuelLedger.Entry>,
        tankCentiLiters: Int,
    ): FuelLedgerUIState {
        val totalCents = entries.sumOf { it.amountCents }
        val averageCents = if (entries.isEmpty()) 0 else totalCents / entries.size
        val segments = FuelLedger.consumptionByEntry(entries, tankCentiLiters)
        val averagePer100Km = if (segments.isEmpty()) {
            null
        } else {
            val km = segments.values.sumOf { it.km.toDouble() }
            val liters = segments.values.sumOf { it.liters.toDouble() }
            if (km > 0) (liters * 100.0 / km).toFloat() else null
        }
        val knownCostSegments = segments.values.filter { it.costPerKm != null }
        val averageCostPerKm = if (knownCostSegments.isEmpty()) {
            null
        } else {
            val km = knownCostSegments.sumOf { it.km.toDouble() }
            val cost = knownCostSegments.sumOf { (it.costPerKm!! * it.km).toDouble() }
            if (km > 0) (cost / km).toFloat() else null
        }
        // 反推容量：与当前设定差 1 L 以上才提示，免得每次加 0.3 L 的误差也弹一条。
        val suggested = FuelLedger.estimateTankCentiLiters(entries)
            ?.takeIf { kotlin.math.abs(it - tankCentiLiters) >= 100 }
        return copy(
            entries = entries,
            segments = segments,
            totalCents = totalCents,
            averageCents = averageCents,
            averagePer100Km = averagePer100Km,
            averageCostPerKm = averageCostPerKm,
            tankCentiLiters = tankCentiLiters,
            tankSuggestionCentiLiters = suggested,
        )
    }
}
