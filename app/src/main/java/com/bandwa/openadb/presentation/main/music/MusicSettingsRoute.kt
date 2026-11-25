package com.bandwa.openadb.presentation.main.music

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bandwa.openadb.component.PageTitle
import com.bandwa.openadb.component.SectionTitle
import com.bandwa.openadb.component.SelectionText
import com.bandwa.openadb.component.SwitchGroup
import com.bandwa.openadb.component.TextButton
import com.bandwa.openadb.presentation.ui.AppTheme
import com.bandwa.openadb.presentation.ui.LiquidDialog
import com.bandwa.openadb.presentation.ui.LiquidProgressDialog
import com.bandwa.openadb.presentation.ui.PSAHelperThemePreview
import com.bandwa.openadb.preview.CombinedThemePreviews

// 多媒体插件还没有可分发安装包，ota/tools/mediaplugin/ 是空的，点下去只会 404。
// 入口先隐藏，包补上后改回 true；ViewModel 的 installMediaPlugin() 与远程地址常量都不动。
private const val SHOW_MEDIA_PLUGIN = false
// 车上没有雪铁龙的 HiCar 修复包，按钮隐藏避免点了下不到东西。
// ViewModel 的 fixHiCar("citroen") 分支与 citroen 的远程地址常量都不动。
private const val SHOW_HICAR_CITROEN = false

@Composable
fun AppsSettingsRoute(
    viewModel: MusicSettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    AppsSettingsScreen(
        uiState = uiState,
        fixHiCar = viewModel::fixHiCar,
        fixCarLife = viewModel::fixCarLife,
        fixMediaPlugin = viewModel::installMediaPlugin,
        onWheelFilterChange = viewModel::setWheelFilter,
        onWheelUpChange = viewModel::setWheelUpDraft,
        onWheelDownChange = viewModel::setWheelDownDraft,
        onSaveWheelCounts = viewModel::saveWheelCounts,
        onExportWheelLog = viewModel::exportWheelLog,
        onClearWheelLog = viewModel::clearWheelLog,
        onRefreshWheel = viewModel::refreshWheel,
    )
}

@Composable
fun AppsSettingsScreen(
    uiState: MusicSettingsUIState,
    fixHiCar: (String) -> Unit,
    fixCarLife: () -> Unit,
    fixMediaPlugin: () -> Unit = {},
    onWheelFilterChange: (Boolean) -> Unit = {},
    onWheelUpChange: (Int) -> Unit = {},
    onWheelDownChange: (Int) -> Unit = {},
    onSaveWheelCounts: () -> Unit = {},
    onExportWheelLog: () -> Unit = {},
    onClearWheelLog: () -> Unit = {},
    onRefreshWheel: () -> Unit = {},
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    var showMediaPluginConfirm by remember { mutableStateOf(false) }
    var infoDialogContent by remember { mutableStateOf<String?>(null) }

    val debounceInterval = 5000L

    var lastClickTime by remember { mutableLongStateOf(0L) }

    if (uiState.downloadProgress >= 0f) {
        LiquidProgressDialog(
            onDismissRequest = {},
            title = "下载进度",
            progress = uiState.downloadProgress,
            progressText = uiState.downloadProgressText,
        )
    }

    if (showMediaPluginConfirm) {
        LiquidDialog(
            onDismissRequest = { showMediaPluginConfirm = false },
            title = "安装多媒体插件",
            content = "即将安装多媒体插件，用于原厂桌面的音乐卡片兼容第三方音乐APP，请确认。",
            confirmText = "确定",
            cancelText = "取消",
            onConfirm = {
                showMediaPluginConfirm = false
                fixMediaPlugin()
            },
        )
    }

    if (infoDialogContent != null) {
        LiquidDialog(
            onDismissRequest = { infoDialogContent = null },
            title = "功能说明",
            content = infoDialogContent!!,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp)
            .padding(top = 24.dp, bottom = 20.dp)
            .verticalScroll(scrollState)
    ) {
        PageTitle(text = "音乐助手")

        SectionTitle(
            modifier = Modifier.padding(top = 20.dp),
            text = "方控状态",
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "第三方音乐方控运行中 [方向盘右滚轮上拨为上一曲，下拨为下一曲，按下为播放/暂停]",
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.textColorSecondary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(color = Color.Green, shape = CircleShape)
            )
        }

        // 滚轮滤波：现场反馈「偶发自动切歌」，根因是一次拨动被上报两次。
        // 打开后按配置的「拨几下算一次」放行，把重复上报吃掉。
        LaunchedEffect(Unit) { onRefreshWheel() }
        SectionTitle(
            modifier = Modifier.padding(top = 32.dp),
            text = "滚轮滤波",
        )

        SwitchGroup(
            modifier = Modifier.padding(top = 12.dp),
            check = uiState.wheelFilter,
            title = "滚轮滤波",
            description = if (uiState.wheelFilter) {
                "已开启：同一次拨动的重复上报会被丢掉，按下面设定的次数才切歌"
            } else {
                "已关闭：每次滚动都切歌（原厂行为）"
            },
            onCheckedChange = onWheelFilterChange,
        )

        if (uiState.wheelFilter) {
            WheelCountPicker(
                upCount = uiState.wheelUpDraft,
                downCount = uiState.wheelDownDraft,
                dirty = uiState.wheelDirty,
                onUpChange = onWheelUpChange,
                onDownChange = onWheelDownChange,
                onSave = onSaveWheelCounts,
            )
        }


        SelectionText(
            modifier = Modifier.padding(top = 32.dp),
            text = "滚轮按键记录",
            showInfoButton = true,
            infoClickListen = {
                infoDialogContent = "单独记录方向盘的上一曲 / 下一曲这一路按键，专门用来排查「自动切歌」。\n\n" +
                    "记录只放在内存里（最多 300 条），不会每条都写盘。复现问题后点「导出滚轮记录」，" +
                    "文件会保存到 /sdcard/PSA/wheel/ 目录，把文件发出来即可。\n\n" +
                    "导出内容里能看到每次拨动的方向、MCU 原始键态、以及距离上一次有效拨动的间隔，" +
                    "从而判断是同一次拨动被上报了两次，还是真的连续拨了两下。"
            }
        )

        Text(
            text = "当前已记录 ${uiState.wheelCount} 条（上限 300，只存在内存里）",
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.textColorSecondary,
        )

        Row(modifier = Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            TextButton(text = "导出滚轮记录") { onExportWheelLog() }
            TextButton(text = "清空记录") { onClearWheelLog() }
        }

        SectionTitle(
            modifier = Modifier.padding(top = 32.dp),
            text = "修复方控",
        )

        SelectionText(
            modifier = Modifier.padding(top = 16.dp),
            text = "修复前请先确认车机已安装 Hicar 或 Carlife",
            showInfoButton = true,
            infoClickListen = {
                infoDialogContent = "点击后会自动下载修复了方控和解锁60帧版本的原厂修改版Hicar/Carlife" +
                    if (SHOW_HICAR_CITROEN) "\n\n雪铁龙版本由车友 L 制作" else ""
            }
        )

        Row {
            TextButton(text = "修复Hicar方控 [标致]") {
                val currentTime = System.currentTimeMillis()

                if (currentTime - lastClickTime > debounceInterval) {
                    lastClickTime = currentTime
                    fixHiCar("peugeot")
                } else {
                    Toast.makeText(context, "慢点按，别这么快", Toast.LENGTH_LONG).show()
                }
            }

            if (SHOW_HICAR_CITROEN) {
                TextButton(modifier = Modifier.padding(start = 56.dp), text = "修复Hicar方控 [雪铁龙]") {
                    val currentTime = System.currentTimeMillis()

                    if (currentTime - lastClickTime > debounceInterval) {
                        lastClickTime = currentTime
                        fixHiCar("citroen")
                    } else {
                        Toast.makeText(context, "慢点按，别这么快", Toast.LENGTH_LONG).show()
                    }
                }
            }

            TextButton(modifier = Modifier.padding(start = 56.dp), text = "修复Carlife方控") {
                val currentTime = System.currentTimeMillis()

                if (currentTime - lastClickTime > debounceInterval) {
                    lastClickTime = currentTime
                    fixCarLife()
                } else {
                    Toast.makeText(context, "慢点按，别这么快", Toast.LENGTH_LONG).show()
                }
            }
        }

        if (SHOW_MEDIA_PLUGIN) {
            // 音乐按键的绑定已合并到「按键映射」页统一管理。
            SelectionText(
                modifier = Modifier.padding(top = 32.dp),
                text = "多媒体插件"
            )

            TextButton(text = "安装多媒体插件") {
                showMediaPluginConfirm = true
            }
        }

        // 「导航播报时旋钮调导航音量」已搬到「导航助手 → DiPlay 相关」页（2026-11-23 用户要求）。
    }
}

/**
 * 滚轮次数选择：上拨、下拨各自 1~5 下，改完点「保存」才生效。
 *
 * 之所以要一个显式的保存按钮：次数是个手感参数，拨一下就存一次会在试的过程中
 * 反复写配置，反倒更难调。
 */
@Composable
private fun WheelCountPicker(
    upCount: Int,
    downCount: Int,
    dirty: Boolean,
    onUpChange: (Int) -> Unit,
    onDownChange: (Int) -> Unit,
    onSave: () -> Unit,
) {
    Column(modifier = Modifier.padding(top = 20.dp)) {
        WheelCountRow(
            label = "上拨（上一曲）",
            count = upCount,
            onSelect = onUpChange,
        )
        WheelCountRow(
            modifier = Modifier.padding(top = 12.dp),
            label = "下拨（下一曲）",
            count = downCount,
            onSelect = onDownChange,
        )

        Row(
            modifier = Modifier.padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(text = "保存", selected = dirty) { onSave() }
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = if (dirty) {
                    "有未保存的改动，点「保存」后立刻生效"
                } else {
                    "当前：上拨 $upCount 下、下拨 $downCount 下才切一次"
                },
                style = AppTheme.typography.bodyMedium,
                color = if (dirty) {
                    AppTheme.colors.textColorAccent
                } else {
                    AppTheme.colors.textColorSecondary
                },
            )
        }
    }
}

@Composable
private fun WheelCountRow(
    label: String,
    count: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.width(160.dp),
            text = label,
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.textColorSecondary,
        )
        Spacer(modifier = Modifier.width(12.dp))
        for (n in 1..5) {
            TextButton(
                modifier = if (n == 1) Modifier else Modifier.padding(start = 8.dp),
                text = "$n 下",
                selected = n == count,
            ) { onSelect(n) }
        }
    }
}

@Composable
@CombinedThemePreviews
fun AppsSettingsScreenPreview() {
    PSAHelperThemePreview {
        AppsSettingsScreen(
            uiState = MusicSettingsUIState(),
            fixHiCar = {},
            fixCarLife = {},
            fixMediaPlugin = {}
        )
    }
}
