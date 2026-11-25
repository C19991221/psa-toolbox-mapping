package com.bandwa.openadb.presentation.main.music

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bandwa.openadb.config.RemoteEndpoints
import com.bandwa.openadb.util.Utils
import com.bandwa.openadb.util.Utils.isNetSystemUsable
import com.bandwa.openadb.util.WheelFilter
import com.bandwa.openadb.util.WheelMonitor
import com.bandwa.openadb.util.VersionUtils.isRemoteVersionDiff
import com.bandwa.openadb.service.install.ApkInstaller
import com.bandwa.openadb.service.install.RemoteApkSpec
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MusicSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _uiState = MutableStateFlow(MusicSettingsUIState())
    val uiState = _uiState.asStateFlow()

    init {
        refreshWheel()
    }

    /** 读一次滤波开关、次数与已有记录条数（进页面时、保存后、导出前都调）。 */
    fun refreshWheel() {
        val up = WheelMonitor.upCount(context)
        val down = WheelMonitor.downCount(context)
        _uiState.update {
            it.copy(
                wheelFilter = WheelMonitor.filterEnabled(context),
                wheelUpDraft = up,
                wheelDownDraft = down,
                wheelUpSaved = up,
                wheelDownSaved = down,
                wheelCount = WheelMonitor.count(),
            )
        }
    }

    /** 上拨次数：只改界面上的草稿，点「保存」才真正生效。 */
    fun setWheelUpDraft(count: Int) {
        _uiState.update {
            it.copy(wheelUpDraft = count.coerceIn(WheelFilter.MIN_REQUIRED, WheelFilter.MAX_REQUIRED))
        }
    }

    /** 下拨次数：只改界面上的草稿，点「保存」才真正生效。 */
    fun setWheelDownDraft(count: Int) {
        _uiState.update {
            it.copy(wheelDownDraft = count.coerceIn(WheelFilter.MIN_REQUIRED, WheelFilter.MAX_REQUIRED))
        }
    }

    /**
     * 保存上拨/下拨次数。
     *
     * 写进 MyPrefs —— 服务与界面同进程、同 uid，SharedPreferences 立即生效，
     * 且服务侧每次事件都会重读（`wheelAllowed`），所以按下保存后下一次拨动就按新次数算。
     */
    fun saveWheelCounts() {
        val up = _uiState.value.wheelUpDraft.coerceIn(WheelFilter.MIN_REQUIRED, WheelFilter.MAX_REQUIRED)
        val down = _uiState.value.wheelDownDraft.coerceIn(WheelFilter.MIN_REQUIRED, WheelFilter.MAX_REQUIRED)
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(WheelMonitor.PREF_UP_COUNT, up)
                .putInt(WheelMonitor.PREF_DOWN_COUNT, down)
                .apply()
        }.onFailure {
            Toast.makeText(context, "保存失败：${it.message}", Toast.LENGTH_SHORT).show()
            return
        }
        refreshWheel()
        Toast.makeText(context, "已保存：上拨 $up 下、下拨 $down 下切一次", Toast.LENGTH_SHORT).show()
    }

    /**
     * 切换滚轮滤波。写进 MyPrefs 而不是系统属性：服务与界面同进程、同 uid，
     * SharedPreferences 立即生效，不需要重启服务。
     */
    fun setWheelFilter(on: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(WheelMonitor.PREF_FILTER, on).apply()
        }.onFailure {
            Toast.makeText(context, "保存失败：${it.message}", Toast.LENGTH_SHORT).show()
            return
        }
        refreshWheel()
        Toast.makeText(
            context,
            if (on) "已开启滚轮滤波" else "已关闭：每次滚动都切歌",
            Toast.LENGTH_SHORT,
        ).show()
    }

    /** 导出滚轮记录到 /sdcard/PSA/wheel/ 并提示路径。 */
    fun exportWheelLog() {
        val msg = WheelMonitor.export(context)
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        refreshWheel()
    }

    fun clearWheelLog() {
        WheelMonitor.clear()
        refreshWheel()
        Toast.makeText(context, "已清空记录", Toast.LENGTH_SHORT).show()
    }

    // 「导航播报时旋钮调导航音量」已搬到「导航助手 → DiPlay 相关」页（2026-11-23 用户要求），
    // 那一侧的读写由 NaviSettingsViewModel 负责，这里不再重复。

    fun fixHiCar(brand: String) {
        viewModelScope.launch {
            if (!isNetSystemUsable(context)) return@launch
            if (!RemoteEndpoints.isOtaConfigured) {
                Toast.makeText(context, "未配置远程下载服务", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(context, "正在检查修复情况", Toast.LENGTH_SHORT).show()

            val spec = if (brand == "citroen") {
                RemoteApkSpec(HICAR_CITROEN_APK_URL, HICAR_CITROEN_MD5_URL, HICAR_PACKAGE, "hicar_fix.apk")
            } else {
                RemoteApkSpec(HICAR_APK_URL, HICAR_MD5_URL, HICAR_PACKAGE, "hicar_fix.apk")
            }
            val remoteVersionDiff = isRemoteVersionDiff(context, HICAR_VERSION_URL, HICAR_PACKAGE)
            val isSupportedSysVer = isPackageInstalled(HICAR_PACKAGE)

            try {
                when {
                    !remoteVersionDiff ->
                        Toast.makeText(context, "Hicar方控已修复", Toast.LENGTH_SHORT).show()

                    !isSupportedSysVer ->
                        Toast.makeText(context, "不支持的系统版本，修复失败", Toast.LENGTH_SHORT).show()

                    else -> {
                        val result = runApkInstall(spec, "正在下载最新版本...")
                        if (result is ApkInstaller.InstallResult.Success) {
                            Toast.makeText(
                                context,
                                "修复包安装完成，请等待一分钟后尝试重启Hicar",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            showInstallResult(result)
                        }
                    }
                }
            } finally {
                if (remoteVersionDiff && isSupportedSysVer) {
                    _uiState.update { it.copy(downloadProgress = -1f) }
                }
            }
        }
    }

    fun installMediaPlugin() {
        viewModelScope.launch {
            if (!isNetSystemUsable(context)) return@launch
            if (!RemoteEndpoints.isOtaConfigured) {
                Toast.makeText(context, "未配置远程下载服务", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(context, "正在检查插件更新", Toast.LENGTH_SHORT).show()

            val remoteVersionDiff = isRemoteVersionDiff(context, MEDIA_PLUGIN_VERSION_URL, MEDIA_PACKAGE)
            try {
                if (!remoteVersionDiff) {
                    Toast.makeText(context, "多媒体插件已是最新", Toast.LENGTH_SHORT).show()
                } else {
                    val result = runApkInstall(
                        RemoteApkSpec(
                            MEDIA_PLUGIN_APK_URL,
                            MEDIA_PLUGIN_MD5_URL,
                            MEDIA_PACKAGE,
                            "mediaplugin.apk",
                        ),
                        "正在下载多媒体插件...",
                    )
                    if (result is ApkInstaller.InstallResult.Success) {
                        Toast.makeText(context, "多媒体插件安装完成", Toast.LENGTH_SHORT).show()
                    } else {
                        showInstallResult(result)
                    }
                }
            } finally {
                if (remoteVersionDiff) {
                    _uiState.update { it.copy(downloadProgress = -1f) }
                }
            }
        }
    }

    fun fixCarLife() {
        viewModelScope.launch {
            if (!isNetSystemUsable(context)) return@launch
            if (!RemoteEndpoints.isOtaConfigured) {
                Toast.makeText(context, "未配置远程下载服务", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(context, "正在检查修复情况", Toast.LENGTH_SHORT).show()

            val spec = RemoteApkSpec(CARLIFE_APK_URL, CARLIFE_MD5_URL, CARLIFE_PACKAGE, "carlife_fix.apk")
            val remoteVersionDiff = isRemoteVersionDiff(context, CARLIFE_VERSION_URL, CARLIFE_PACKAGE)
            val isSupportedSysVer = isPackageInstalled(CARLIFE_PACKAGE)

            try {
                when {
                    !remoteVersionDiff ->
                        Toast.makeText(context, "Carlife方控已修复", Toast.LENGTH_SHORT).show()

                    !isSupportedSysVer ->
                        Toast.makeText(context, "不支持的系统版本，修复失败", Toast.LENGTH_SHORT).show()

                    else -> {
                        val result = runApkInstall(spec, "正在下载最新版本...")
                        if (result is ApkInstaller.InstallResult.Success) {
                            Toast.makeText(
                                context,
                                "修复包安装完成，请等待一分钟后尝试重启Carlife",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            showInstallResult(result)
                        }
                    }
                }
            } finally {
                if (remoteVersionDiff && isSupportedSysVer) {
                    _uiState.update { it.copy(downloadProgress = -1f) }
                }
            }
        }
    }

    private suspend fun runApkInstall(
        spec: RemoteApkSpec,
        progressText: String,
    ): ApkInstaller.InstallResult {
        _uiState.update { it.copy(downloadProgress = 0f, downloadProgressText = progressText) }
        return ApkInstaller.downloadAndInstall(context, spec) { progress, bytesRead, contentLength ->
            updateDownloadProgress(progress, bytesRead, contentLength)
        }
    }

    private fun showInstallResult(result: ApkInstaller.InstallResult) {
        val message = when (result) {
            is ApkInstaller.InstallResult.Success -> "安装完成"
            is ApkInstaller.InstallResult.Failure -> result.message
            ApkInstaller.InstallResult.Timeout -> "安装超时，请稍后重试"
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun isPackageInstalled(packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun updateDownloadProgress(progress: Int, totalBytesRead: Long, contentLength: Long) {
        val (fraction, text) =
            Utils.downloadProgressState(progress, totalBytesRead, contentLength)
        _uiState.update { it.copy(downloadProgress = fraction, downloadProgressText = text) }
    }

    private companion object {
        /** 服务侧读的也是这个 SharedPreferences（`PSAToolBoxService.getMyPrefs()`）。 */
        const val PREFS = "MyPrefs"

        const val HICAR_PACKAGE = "com.huawei.hicar.demoapp"
        val HICAR_APK_URL = RemoteEndpoints.ota("/tools/hicar/hicar_fix.apk")
        val HICAR_MD5_URL = RemoteEndpoints.ota("/tools/hicar/hicar_md5")
        val HICAR_CITROEN_APK_URL = RemoteEndpoints.ota("/tools/hicar/citroen/hicar_fix.apk")
        val HICAR_CITROEN_MD5_URL = RemoteEndpoints.ota("/tools/hicar/citroen/hicar_md5")
        val HICAR_VERSION_URL = RemoteEndpoints.ota("/tools/hicar/hicar_version")

        const val MEDIA_PACKAGE = "com.cusc.media"
        val MEDIA_PLUGIN_APK_URL = RemoteEndpoints.ota("/tools/mediaplugin/mediaplugin.apk")
        val MEDIA_PLUGIN_MD5_URL = RemoteEndpoints.ota("/tools/mediaplugin/mediaplugin_md5")
        val MEDIA_PLUGIN_VERSION_URL = RemoteEndpoints.ota("/tools/mediaplugin/mediaplugin_version")

        const val CARLIFE_PACKAGE = "com.baidu.carlifevehicle"
        val CARLIFE_APK_URL = RemoteEndpoints.ota("/tools/carlife/carlife_fix.apk")
        val CARLIFE_MD5_URL = RemoteEndpoints.ota("/tools/carlife/carlife_md5")
        val CARLIFE_VERSION_URL = RemoteEndpoints.ota("/tools/carlife/carlife_version")
    }
}
