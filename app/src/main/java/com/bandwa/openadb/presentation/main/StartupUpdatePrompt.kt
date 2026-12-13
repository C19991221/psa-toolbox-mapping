package com.bandwa.openadb.presentation.main

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.bandwa.openadb.config.RemoteEndpoints
import com.bandwa.openadb.presentation.ui.LiquidDialog
import com.bandwa.openadb.presentation.ui.LiquidProgressDialog
import com.bandwa.openadb.service.install.ApkInstaller
import com.bandwa.openadb.service.install.RemoteApkSpec
import com.bandwa.openadb.util.NetworkUtils
import com.bandwa.openadb.util.Utils
import com.bandwa.openadb.util.apk.RemoteHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 冷启动自动检查更新（用户 2026-12-13 要求）：
 * **有更新就弹窗提示，没更新什么都不做**（不弹「已是最新版本」，也不 Toast）。
 *
 * 与「关于软件 → 检查更新」的区别只在于入口和文案：
 * 那个是手动点、查到必弹日志框；这个只在进程冷启动时跑一次，且只在
 * 远端版本串与本机 versionName 不相等时才出现在界面上。
 *
 * 判断口径与 `AboutSettingsViewModel.checkUpdate` 一致 —— `VersionUtils` 是
 * **字符串相等**比较，所以 `lasted_version` 必须与 `version.properties` 逐字符一致。
 */
@Composable
fun StartupUpdatePrompt() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    /** 非空 = 弹「发现新版本」框；值就是远端版本串。 */
    var remoteVersion by remember { mutableStateOf<String?>(null) }
    var updateInfo by remember { mutableStateOf("") }
    /** 下载进度弹窗；< 0 = 没在下载。 */
    var downloadProgress by remember { mutableStateOf(-1f) }
    var downloadText by remember { mutableStateOf("") }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        // 冷启动只查一次：HomeScreen 由 setContent 建一次，Tab 切换不会重进这里。
        if (!RemoteEndpoints.isOtaConfigured) return@LaunchedEffect
        if (!NetworkUtils.isNetSystemUsable(context)) return@LaunchedEffect

        val (remote, info) = withContext(Dispatchers.IO) {
            val remote = runCatching {
                RemoteHttp.fetchText(RemoteEndpoints.ota("/releases/psaboxlite/lasted_version"))
            }.getOrNull()?.trim().orEmpty()

            // 更新日志：优先 lasted_history（最近 10 版），读不到回落 lasted_info。
            val info = if (remote.isEmpty()) {
                ""
            } else {
                val history = runCatching {
                    RemoteHttp.fetchText(RemoteEndpoints.ota("/releases/psaboxlite/lasted_history"))
                }.getOrNull()?.trim().orEmpty()
                history.ifBlank {
                    runCatching {
                        RemoteHttp.fetchText(RemoteEndpoints.ota("/releases/psaboxlite/lasted_info"))
                    }.getOrNull()?.trim().orEmpty()
                }
            }
            remote to info
        }

        // 查不到 / 没网 / 没有更新 ⇒ 静默退出，界面上什么都不出现。
        if (remote.isEmpty()) return@LaunchedEffect
        val local = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        // ⚠ 与「关于软件」不同：那里是字符串相等就提示（手动点，最多多提示一次）。
        //   这里是自动弹窗，必须**只在新版本时才打扰**，否则本地装的是 build 7、
        //   远端还是 build 1 时会提示用户「更新」到旧版（降级安装会失败）。
        val remoteBuild = parseBuildNumber(remote)
        val localBuild = parseBuildNumber(local)
        val remoteMarketing = parseMarketing(remote)
        val localMarketing = parseMarketing(local)
        val isNewer = when {
            remoteMarketing != null && localMarketing != null && remoteMarketing != localMarketing ->
                remoteMarketing > localMarketing
            remoteBuild != null && localBuild != null -> remoteBuild > localBuild
            else -> remote.trim() != local.trim()
        }
        if (!isNewer) return@LaunchedEffect

        updateInfo = info.ifBlank { "本次更新没有填写更新日志。" }
        remoteVersion = remote
    }

    remoteVersion?.let { remote ->
        LiquidDialog(
            onDismissRequest = { remoteVersion = null },
            title = "发现新版本",
            content = buildString {
                append("新版本：")
                append(remote)
                append("\n\n")
                append(updateInfo)
                append("\n\n")
                append("现在更新还是稍后？")
            },
            confirmText = "立即更新",
            onConfirm = {
                remoteVersion = null
                downloadProgress = 0f
                downloadText = "正在下载最新版本…"
                downloadJob = scope.launch {
                    try {
                        when (val downloaded = ApkInstaller.download(
                            context,
                            RemoteApkSpec(
                                url = RemoteEndpoints.ota("/releases/psaboxlite/lasted.apk"),
                                md5Url = RemoteEndpoints.ota("/releases/psaboxlite/lasted_md5"),
                                packageName = context.packageName,
                                fileName = STARTUP_UPDATE_FILE_NAME,
                            ),
                        ) { progress, read, total ->
                            val (fraction, text) =
                                Utils.downloadProgressState(progress, read, total)
                            downloadProgress = fraction
                            downloadText = text
                        }) {
                            is ApkInstaller.DownloadResult.Ready -> {
                                Toast.makeText(context, "新版本已下载，即将开始安装", Toast.LENGTH_SHORT).show()
                                ApkInstaller.start(context, downloaded.apkFile, context.packageName)
                            }

                            is ApkInstaller.DownloadResult.Failure ->
                                Toast.makeText(context, downloaded.message, Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        // 成功/失败/取消都要归零，否则下次冷启动的弹窗状态是脏的。
                        downloadProgress = -1f
                        downloadText = ""
                        downloadJob = null
                    }
                }
            },
            cancelText = "稍后",
            onCancel = { remoteVersion = null },
        )
    }

    if (downloadProgress >= 0f) {
        LiquidProgressDialog(
            onDismissRequest = { },
            title = "下载更新",
            progress = downloadProgress,
            progressText = downloadText,
            // 冷启动弹窗在车机上没有返回键兜底，下载中卡住就彻底出不来，
            // 所以这里必须给「取消下载」——取消后照常可以下次冷启动再试。
            cancelText = "取消下载",
            onCancel = {
                downloadJob?.cancel()
                downloadJob = null
                downloadProgress = -1f
                downloadText = ""
            },
        )
    }
}

/**
 * 从 `工具箱开发版5.4.0 (build 7)` 里取 build 号；取不到给 null。
 * 只看 `(build N)` 里的 N —— versionCode 在车上不一定可信（旧包有对不上的）。
 */
internal fun parseBuildNumber(versionName: String): Int? =
    Regex("""\(build\s+(\d+)\)""").find(versionName)?.groupValues?.getOrNull(1)?.toIntOrNull()

/**
 * 从 `工具箱开发版5.4.0 (build 7)` 里取功能版本号 `5.4.0` 并压成可比较的整数。
 *
 * 压成 `主*10000 + 次*100 + 修订`：`5.4.0` → `50400`、`5.3.16` → `50316`。
 * 分两段判是因为 build 号会随功能版本归零：`5.3.16 (build 81)` 比
 * `5.4.0 (build 1)` 的 build 大，但功能上是旧的 —— 必须先比功能版本。
 */
internal fun parseMarketing(versionName: String): Int? {
    val m = Regex("""(\d+)\.(\d+)\.(\d+)""").find(versionName) ?: return null
    val (major, minor, patch) = m.destructured
    return (major.toIntOrNull() ?: return null) * 10000 +
        (minor.toIntOrNull() ?: return null) * 100 +
        (patch.toIntOrNull() ?: return null)
}

/** 与「关于软件」里的文件名分开，免得两边同时下载撞同一个文件。 */
private const val STARTUP_UPDATE_FILE_NAME = "psaboxlite_startup_update.apk"
