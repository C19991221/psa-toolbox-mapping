package com.bandwa.openadb.presentation.main.apps

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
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
import com.bandwa.openadb.util.AppEntry
import com.bandwa.openadb.util.AppManage
import com.google.accompanist.drawablepainter.rememberDrawablePainter

// 沙发管家的下载地址不在本仓库配置里，点了只会提示「未配置远程下载服务」，入口默认隐藏。
// 回调、确认弹窗与 installShafaApp() 链路都保留，改回 true 即可恢复。
private const val SHOW_INSTALL_MARKET = false

@Composable
fun AppsRoute(
    viewModel: AppsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pending by remember { mutableStateOf<Pair<AppEntry, Action>?>(null) }
    var showInstallMarketDialog by remember { mutableStateOf(false) }

    // 每次进这一页都重扫一次（ViewModel 是 Hilt 注入的、进程内复用，
    // init 里那次扫描只在第一次进页面时算数）。用户 m06160 报的「版本号不是实时刷新」
    // 除了靠包变动广播，还要靠这个兜底：比如在系统设置里改过什么、或从别的页切回来。
    LaunchedEffect(Unit) { viewModel.refresh() }

    // 华为分享：进页面读一次两个开关的状态。界面不再显示收发记录（用户 m10937 不要），
    // 所以不需要定时轮询。
    LaunchedEffect(Unit) { viewModel.refreshHiShare() }

    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    val progress by animateFloatAsState(
        targetValue = if (uiState.busyPkg != null) 0.9f else 0f,
        animationSpec = tween(durationMillis = 8000),
    )

    if (uiState.busyPkg != null) {
        LiquidProgressDialog(
            onDismissRequest = {},
            title = "请稍候",
            progress = progress,
            progressText = uiState.busyText,
        )
    }

    // 扫码无线安装：手机上传 APK 后，服务侧发事件，这里显示进度并等安装回执。
    if (uiState.remoteInstallRunning) {
        LiquidProgressDialog(
            onDismissRequest = viewModel::dismissRemoteInstall,
            title = "正在安装",
            progress = uiState.remoteInstallProgress,
            progressText = uiState.remoteInstallProgressText,
        )
    }


    if (uiState.shafaInstallProgress >= 0f) {
        LiquidProgressDialog(
            onDismissRequest = {},
            title = "正在安装应用市场",
            progress = uiState.shafaInstallProgress,
            progressText = uiState.shafaInstallProgressText,
        )
    }

    if (showInstallMarketDialog) {
        LiquidDialog(
            onDismissRequest = { showInstallMarketDialog = false },
            title = "安装应用市场",
            content = "您是否想要安装沙发管家作为应用市场？此APP版权归沙发网所有。车机性能有限，请勿安装过多APP。",
            cancelText = "取消",
            confirmText = "安装",
            onConfirm = {
                showInstallMarketDialog = false
                viewModel.installShafaApp()
            },
        )
    }

    pending?.let { (row, action) ->
        LiquidDialog(
            onDismissRequest = { pending = null },
            title = action.title,
            content = when (action) {
                Action.CLEAR_CACHE -> "将清除「${row.label}」的缓存，不影响登录状态和设置。"
                Action.CLEAR_DATA -> "将清除「${row.label}」的全部数据，等于恢复成刚装好的样子，登录状态会丢。"
            },
            cancelText = "取消",
            confirmText = "确认",
            danger = action == Action.CLEAR_DATA,
            onConfirm = {
                when (action) {
                    Action.CLEAR_CACHE -> viewModel.clear(row, cacheOnly = true)
                    Action.CLEAR_DATA -> viewModel.clear(row, cacheOnly = false)
                }
                pending = null
            },
        )
    }

    AppsScreen(
        uiState = uiState,
        onRefresh = viewModel::refresh,
        onAction = { row, action -> pending = row to action },
        onToggleApkQrCode = {
            if (uiState.apkQrCodeBitmap != null) viewModel.hideApkQrCode()
            else viewModel.requestApkQrCode()
        },
        onInstallMarket = { showInstallMarketDialog = true },
        onHiShareApkChange = viewModel::setHiShareApk,
        onHiShareImageChange = viewModel::setHiShareImage,
    )
}

private enum class Action(val title: String) {
    CLEAR_CACHE("清缓存确认"),
    CLEAR_DATA("清数据确认"),
}

/**
 * 应用管理主界面。
 *
 * 2026-12-05 用户要求（m10937 / m10990）：
 * 1. 「华为分享」收成和「扫码上传」一样的按钮，按下才展开开关，再按收起；
 * 2. 去掉排序按钮，固定按名称排序；
 * 3. 去掉查看记录 / 导出诊断日志 —— 这两个入口用户明确不需要；
 * 4. **整页要能滚到底**：原来是「上半截固定 Column + 下半截 LazyColumn」，
 *    上半截一长就把列表挤出屏幕且滚不动，改成整页一个 LazyColumn。
 */
@Composable
private fun AppsScreen(
    uiState: AppsUIState,
    onRefresh: () -> Unit,
    onAction: (AppEntry, Action) -> Unit,
    onToggleApkQrCode: () -> Unit,
    onInstallMarket: () -> Unit,
    onHiShareApkChange: (Boolean) -> Unit = {},
    onHiShareImageChange: (Boolean) -> Unit = {},
) {
    // 点某一行 → 展开该行的操作按钮（再点一次或点另一个应用就收起/换行）。
    // 2026-11-16 用户要求：按钮常驻在行尾太占地方，改成下拉展开。
    var expandedPkg by remember { mutableStateOf<String?>(null) }
    // 「华为分享」面板：和扫码二维码一样，按了才显示，再按收起。
    var showHiShare by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 24.dp, bottom = 32.dp),
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp)
            ) {
                PageTitle(text = "应用管理")

                SectionTitle(modifier = Modifier.padding(top = 16.dp), text = "上传与安装")

                // 扫码上传 / 华为分享 / 装应用市场，右侧贴「刷新」。
                // 排序按钮已去掉：固定按名称排序（用户 m10990）。
                Row(
                    modifier = Modifier.padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        text = if (uiState.apkQrCodeBitmap != null) "收起二维码" else "扫码上传 APK",
                        selected = uiState.apkQrCodeBitmap != null,
                    ) { onToggleApkQrCode() }
                    TextButton(
                        text = "华为分享接收",
                        selected = showHiShare,
                    ) { showHiShare = !showHiShare }
                    if (SHOW_INSTALL_MARKET) {
                        TextButton(text = "安装应用市场") { onInstallMarket() }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(text = "刷新") { onRefresh() }
                }

                if (uiState.apkQrCodeBitmap != null) {
                    Row(
                        modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            modifier = Modifier.padding(end = 16.dp),
                            bitmap = uiState.apkQrCodeBitmap!!.asImageBitmap(),
                            contentDescription = "APK QR Code",
                        )
                        Text(
                            text = "请用手机扫描二维码上传并安装 APK",
                            style = AppTheme.typography.bodyMedium,
                            color = AppTheme.colors.textColorSecondary,
                        )
                    }
                }

                if (showHiShare) {
                    HiSharePanel(
                        uiState = uiState,
                        onApkChange = onHiShareApkChange,
                        onImageChange = onHiShareImageChange,
                    )
                }

                SectionTitle(
                    modifier = Modifier.padding(top = 24.dp),
                    text = "已安装的应用",
                )

                Text(
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    text = if (uiState.scanning) {
                        "正在读取已安装的应用…"
                    } else {
                        "列出车机自带的关键应用和已装的第三方应用，共 ${uiState.rows.size} 个。"
                    },
                    style = AppTheme.typography.bodyMedium,
                    color = AppTheme.colors.textColorSecondary,
                )
            }
        }

        items(uiState.rows, key = { it.pkg }) { row ->
            Box(modifier = Modifier.padding(horizontal = 32.dp)) {
                AppRowItem(
                    row = row,
                    expanded = expandedPkg == row.pkg,
                    onToggle = { expandedPkg = if (expandedPkg == row.pkg) null else row.pkg },
                    onAction = onAction,
                )
            }
        }
    }
}

/**
 * 华为分享接收面板：两个独立开关。
 *
 * 用户 m10937 明确要分开：收 APK 会在车机上装东西，收图片只换壁纸，后果差得远；
 * 两个都关掉就连局域网广播都不发（手机里根本搜不到这台车机）。
 */
@Composable
private fun HiSharePanel(
    uiState: AppsUIState,
    onApkChange: (Boolean) -> Unit,
    onImageChange: (Boolean) -> Unit,
) {
    val anyOn = uiState.hiShareApkOn || uiState.hiShareImageOn
    val readyHint = when {
        !anyOn -> "已关闭：手机「华为分享」里看不到这台车机"
        uiState.hiShareReady -> "已开启：手机「华为分享」里能看到「PSA工具箱」，选它发送即可"
        else -> "已开启：正在启动接收端，稍等几秒再在手机上找"
    }

    Column(
        modifier = Modifier
            .padding(top = 12.dp)
            .fillMaxWidth(),
    ) {
        SelectionText(
            text = "手机发过来就直接用，不留文件。两个开关都关掉时，手机里搜不到这台车机。",
            showInfoButton = false,
        )

        SwitchGroup(
            modifier = Modifier.padding(top = 12.dp),
            check = uiState.hiShareApkOn,
            title = "接收 APK 并直接安装",
            description = if (uiState.hiShareApkOn) {
                "$readyHint\n收到后校验安装包，装完自动删掉安装包"
            } else {
                "已关闭：手机发来的安装包会被丢弃"
            },
            onCheckedChange = onApkChange,
        )

        SwitchGroup(
            modifier = Modifier.padding(top = 8.dp),
            check = uiState.hiShareImageOn,
            title = "接收图片并直接设为壁纸",
            description = if (uiState.hiShareImageOn) {
                "$readyHint\n收到后转成桌面壁纸，原图自动删掉"
            } else {
                "已关闭：手机发来的图片会被丢弃"
            },
            onCheckedChange = onImageChange,
        )
    }
}

/**
 * 一个应用占一行：图标 + 名字/版本 在左，操作按钮平时收起来。
 *
 * 2026-11-16 用户要求：原来三个按钮（清缓存 / 清数据 / 卸载）常驻行尾太占地方，
 * 改成**点这一行才展开**按钮，再点一次或点别的应用就收起。展开区放在名字下面，
 * 保留一点左缩进，看起来像是这一行的下拉。
 */
@Composable
private fun AppRowItem(
    row: AppEntry,
    expanded: Boolean,
    onToggle: () -> Unit,
    onAction: (AppEntry, Action) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            row.icon?.let {
                Image(
                    modifier = Modifier.size(40.dp),
                    painter = rememberDrawablePainter(drawable = it),
                    contentDescription = row.label,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp, end = 16.dp),
            ) {
                Text(
                    text = row.label,
                    style = AppTheme.typography.titleMedium,
                    color = AppTheme.colors.textColorPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${row.pkg} · ${row.versionName} (${row.versionCode})",
                    style = AppTheme.typography.bodyMedium,
                    color = AppTheme.colors.textColorSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 展开指示：▸ 收起时 / ▾ 展开时。没有图标资源，直接用文字箭头。
            Text(
                text = if (expanded) "▾" else "▸",
                style = AppTheme.typography.titleMedium,
                color = AppTheme.colors.textColorSecondary,
            )
        }

        if (expanded) {
            Row(
                modifier = Modifier.padding(top = 8.dp, start = 56.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(text = "清缓存") { onAction(row, Action.CLEAR_CACHE) }
                // 桌面被清数据就没有桌面可用，只留「清缓存」
                //
                // 2026-11-23 用户要求：应用管理里**去掉「卸载」/「卸载更新」**，只保留
                // 清缓存与清数据。卸载改到系统自带的「设置 → 应用」里做 —— 那边的判断
                // 更准（我们这边曾把 /data 里的高德误判成可卸载的第三方包）。
                if (!AppManage.isProtected(row.pkg)) {
                    TextButton(text = "清数据") { onAction(row, Action.CLEAR_DATA) }
                }
            }
        }
    }
}
