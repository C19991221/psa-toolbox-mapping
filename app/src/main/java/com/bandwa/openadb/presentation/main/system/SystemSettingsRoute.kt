package com.bandwa.openadb.presentation.main.system

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bandwa.openadb.component.SectionTitle
import com.bandwa.openadb.component.LiquidDropdownMenu
import com.bandwa.openadb.component.LiquidDropdownMenuItem
import com.bandwa.openadb.util.ProcessUtils.killSystemUi
import com.bandwa.openadb.component.PageTitle
import com.bandwa.openadb.component.SelectionText
import com.bandwa.openadb.component.SwitchGroup
import com.bandwa.openadb.component.TextButton
import com.bandwa.openadb.presentation.ui.AppTheme
import com.bandwa.openadb.presentation.ui.LiquidContainer
import com.bandwa.openadb.presentation.ui.LiquidDialog
import com.bandwa.openadb.presentation.ui.PSAHelperThemePreview
import com.bandwa.openadb.presentation.ui.shapes
import com.bandwa.openadb.preview.CombinedThemePreviews
import com.bandwa.openadb.util.OpenSysSetting.openSystemSettings
import com.bandwa.openadb.util.PsaExt
import com.bandwa.openadb.util.Utils
import com.bandwa.openadb.util.Utils.getSystemProp
import com.bandwa.openadb.util.Utils.setSystemProp
import com.bandwa.openadb.util.Utils.createQRCodeBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SystemSettingsRoute(
    viewModel: SystemSettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    SystemSettingsScreen(
        uiState = uiState,
        changeAdbState = viewModel::refreshAdbState,
        changeProxyAirConditionState = viewModel::changeProxyAirConditionState,
        changeHvacPowerMode = viewModel::changeHvacPowerMode,
        changeFullscreenGestureState = viewModel::changeFullscreenGestureState,
        changeAutoBrightAvmState = viewModel::changeAutoBrightAvmState,
        changeFotaEnable = viewModel::changeFotaEnable,
    )
}

@Composable
fun SystemSettingsScreen(
    uiState: SystemSettingsUIState,
    changeAdbState: (Boolean) -> Unit,
    changeProxyAirConditionState: (Boolean) -> Unit,
    changeHvacPowerMode: (Boolean) -> Unit,
    changeFullscreenGestureState: (Boolean) -> Unit,
    changeAutoBrightAvmState: (Boolean) -> Unit,
    changeFotaEnable: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    var isStatusBarSecondEnable by remember {
        mutableStateOf(
            getSystemProp("persist.systemui.time.seconds") == "true"
        )
    }

    var showInfoDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    // 开机自动开 WiFi：写的是系统属性 persist.psa.boot.wifi，由 com.cusc.misc 的 psaBoot 执行，
    // 所以它不是本应用的 SharedPreferences，改完直接读回属性自证。
    var bootWifi by remember { mutableStateOf(PsaExt.bootWifiOn()) }

    val localIpAddress = remember(uiState.isAdbEnable) {
        if (uiState.isAdbEnable) Utils.getLocalIpAddress() else ""
    }

    var qqQrCodeBitmap by remember { mutableStateOf<Bitmap?>(null) }

    if (showInfoDialog != null) {
        LiquidDialog(
            onDismissRequest = { showInfoDialog = null },
            title = showInfoDialog!!.first,
            content = showInfoDialog!!.second,
        )
    }

    LaunchedEffect(Unit) {
        qqQrCodeBitmap = withContext(Dispatchers.Default) {
            Utils.createQRCodeBitmap("https://qm.qq.com/q/bmx3VQefx", 180, 180)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 公告栏宽度按屏幕比例自适应：窄屏（手机竖屏/小屏车机）别挤没，宽屏别拉太长。
        // 用 BoxWithConstraints 显式算，是因为 widthIn 与 fillMaxWidth(fraction) 叠在一起时
        // 后者会按前者收窄后的上限再取百分比，结果比下限还窄（2026-11-16 实测 274px）。
        val noticeWidth = (maxWidth * 0.28f).coerceIn(300.dp, 460.dp)

        Row(
            modifier = Modifier
                .fillMaxSize()
        ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 32.dp)
                .padding(top = 24.dp, bottom = 20.dp)
                .verticalScroll(scrollState)
        ) {
            PageTitle(text = "系统设置")
            SectionTitle(modifier = Modifier.padding(top = 32.dp), text = "车机功能")

            SelectionText(
                modifier = Modifier.padding(top = 20.dp),
                text = "无线ADB调试",
                showInfoButton = true,
                infoClickListen = {
                    showInfoDialog = "功能说明" to "1. 打开无线ADB后可使用甲壳虫/ATVTools等工具从手机上向车机安装APP\n\n" +
                            "2. 安装APP时手机尽量不要切换至后台\n\n" +
                            "3. 手机热点尽量使用5Ghz频段，不要使用2.4Ghz\n\n" +
                            "4. 请保证安装APP时车机始终连接至手机热点"
                }
            )
            SwitchGroup(
                check = uiState.isAdbSwitchChecked,
                title = when {
                    !uiState.isAdbEnable -> "无线ADB已关闭，请点击左侧开关开启"
                    localIpAddress.isNullOrEmpty() -> "已开启无线ADB，未获取到车机IP"
                    else -> "车机IP地址:  $localIpAddress"
                },
                onCheckedChange = changeAdbState
            )

            // 2026-12-05 用户要求：开机自动开 WiFi 从「维护诊断」搬到系统设置，放在无线ADB下面。
            // 逻辑与原来一致（写 persist.psa.boot.wifi，由公共服务的 psaBoot 执行），只是位置变了。
            SelectionText(
                modifier = Modifier
                    .padding(top = 32.dp)
                    .wrapContentSize(),
                text = "开机自动打开 WiFi",
                showInfoButton = true,
                infoClickListen = {
                    showInfoDialog = "功能说明" to "1. 车机每次开机时自动打开 WiFi 开关\n\n" +
                            "2. 关掉后开机不再动 WiFi，保持车机自己记住的状态"
                }
            )
            SwitchGroup(
                check = bootWifi,
                title = "开机时自动打开 WiFi",
                onCheckedChange = { on ->
                    if (PsaExt.setBootWifi(on)) {
                        bootWifi = on
                        Toast.makeText(context, if (on) "已开启" else "已关闭", Toast.LENGTH_SHORT).show()
                    } else {
                        bootWifi = PsaExt.bootWifiOn()
                        Toast.makeText(context, "这台车机不允许写这个属性", Toast.LENGTH_SHORT).show()
                    }
                }
            )

            SelectionText(
                modifier = Modifier.padding(top = 32.dp),
                text = "实体空调键",
                showInfoButton = true,
                infoClickListen = {
                    showInfoDialog = "功能说明" to "1. 在空调APP页面可以调节温度/风量/AC模式，在其他页面则是原厂功能\n\n2. 按下旋钮[电源键]默认切换AC状态（可在下面改成开关整个空调），旋转旋钮调整温度，方向盘上的音量加减键控制风量\n\n3. 若空调页面音量仍跟随变化或锁屏，请更新车机系统"
                }
            )
            SwitchGroup(
                check = uiState.isProxyAirConditionChecked,
                title = "在空调页旋钮控制空调温度/AC模式，音量键控制风量",
                onCheckedChange = changeProxyAirConditionState
            )
            var hvacModeExpanded by remember { mutableStateOf(false) }
            SelectionText(
                modifier = Modifier.padding(top = 16.dp),
                text = "空调电源键作用"
            )
            Box {
                TextButton(
                    text = if (uiState.isHvacPowerMode) "开关整个空调" else "切换 AC 状态"
                ) {
                    hvacModeExpanded = !hvacModeExpanded
                }
                LiquidDropdownMenu(
                    expanded = hvacModeExpanded,
                    onDismissRequest = { hvacModeExpanded = false }
                ) {
                    LiquidDropdownMenuItem(
                        text = "切换 AC 状态",
                        selected = !uiState.isHvacPowerMode,
                        onClick = {
                            changeHvacPowerMode(false)
                            hvacModeExpanded = false
                        }
                    )
                    LiquidDropdownMenuItem(
                        text = "开关整个空调",
                        selected = uiState.isHvacPowerMode,
                        onClick = {
                            changeHvacPowerMode(true)
                            hvacModeExpanded = false
                        }
                    )
                }
            }

            SelectionText(
                modifier = Modifier
                    .padding(top = 32.dp)
                    .wrapContentSize(),
                text = "倒挡/全景自动最亮",
                showInfoButton = true,
                infoClickListen = {
                    showInfoDialog = "功能说明" to "1. 挂入 R 挡（显示倒车影像）或打开 360 全景时，屏幕自动调到最亮\n\n" +
                            "2. 退出影像、回到其它档位后，恢复原来的亮度与亮度模式\n\n" +
                            "3. 只改屏幕亮度，不动车机其它设置"
                }
            )
            SwitchGroup(
                check = uiState.isAutoBrightAvmChecked,
                title = "倒挡或打开 360 全景时自动调到最亮，退出后恢复",
                onCheckedChange = changeAutoBrightAvmState
            )

            SelectionText(
                modifier = Modifier
                    .padding(top = 32.dp)
                    .wrapContentSize(),
                text = "全面屏手势",
                showInfoButton = true,
                infoClickListen = {
                    showInfoDialog = "功能说明" to "增加手势操作：\n\n" +
                            "1. 底部边缘上滑 → 回到主页\n" +
                            "2. 底部上滑停顿 → 打开最近任务\n" +
                            "3. 右侧边缘内滑 → 返回上一页"
                }
            )
            SwitchGroup(
                check = uiState.isFullscreenGestureChecked,
                title = "上滑回主页，上滑并停顿看最近任务，右边缘内滑返回",
                onCheckedChange = changeFullscreenGestureState
            )

            SelectionText(
                modifier = Modifier
                    .padding(top = 32.dp)
                    .wrapContentSize(),
                text = "状态栏时间显秒",
            )
            SwitchGroup(
                check = isStatusBarSecondEnable,
                title = "开启/关闭状态栏时间显示秒",
                onCheckedChange = {
                    isStatusBarSecondEnable = it
                    setSystemProp("persist.systemui.time.seconds", it.toString())
                    Toast.makeText(context, "修改成功", Toast.LENGTH_SHORT).show()
                    killSystemUi(context)
                }
            )

            SelectionText(
                modifier = Modifier.padding(top = 32.dp),
                text = "系统更新开关"
            )
            SwitchGroup(
                check = uiState.isFotaEnabled,
                title = "关闭后不会收到车机系统更新，若要恢复打开即可",
                onCheckedChange = changeFotaEnable,
                isEnable = uiState.isFotaInstalled
            )

            SectionTitle(modifier = Modifier.padding(top = 40.dp), text = "其它")

            SelectionText(
                modifier = Modifier.padding(top = 20.dp),
                text = "跳转到安卓系统的原生设置，小白慎用")
            TextButton(
                text = "系统设置"
            ) {
                openSystemSettings(context)
            }
        }

        // 公告栏：宽度按屏幕比例自适应并限制上下限，高度撑满整列。
        // 原来写死 width(400.dp) 且没给高度，容器只包住内容，下面露出父容器的玻璃底色 ——
        // 浅色主题下就是"底部有一块白色跟别处不一样"（2026-11-16 用户反馈）。
        LiquidContainer(
            modifier = Modifier
                .fillMaxHeight()
                .width(noticeWidth)
                .padding(top = 24.dp, bottom = 20.dp, end = 20.dp),
            shape = shapes.large
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "公告栏",
                    style = AppTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = AppTheme.colors.textColorPrimary
                )
                Text(
                    text = uiState.webContent,
                    style = AppTheme.typography.bodyMedium,
                    color = AppTheme.colors.textColorPrimary,
                    modifier = Modifier.padding(top = 16.dp)
                )

                Spacer(modifier = Modifier.weight(1f))

                Text(
                    text = "车机交流QQ群",
                    style = AppTheme.typography.titleMedium,
                    color = AppTheme.colors.textColorPrimary,
                    modifier = Modifier.padding(top = 16.dp)
                )

                qqQrCodeBitmap?.let {
                    Image(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .clip(shapes.medium),
                        bitmap = it.asImageBitmap(),
                        contentDescription = "QR Code"
                    )
                }
            }
        }
        }
    }
}

@Composable
@CombinedThemePreviews
fun SystemSettingsScreenPreview() {
    PSAHelperThemePreview {
        SystemSettingsScreen(
            uiState = SystemSettingsUIState(),
            changeAdbState = { _ -> },
            changeProxyAirConditionState = { _ -> },
            changeHvacPowerMode = { _ -> },
            changeFullscreenGestureState = { _ -> },
            changeAutoBrightAvmState = {},
            changeFotaEnable = {}
        )
    }
}
