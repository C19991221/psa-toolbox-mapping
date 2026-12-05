package com.bandwa.openadb.hishare

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.util.Log
import java.io.File

/**
 * 收到文件后按开关分流：
 * - 收 APK 开着且是 .apk → 校验、静默安装，装完删包
 * - 收图片开着且是图片 → 解码后设成壁纸，设完删图（壁纸本身留在固定路径）
 * - 都不匹配 → 直接删，不留垃圾
 *
 * 用户 m10937：只要能装 APK 和换壁纸，不要记录、不要导出日志。
 */
object HiShareIntake {
    private const val TAG = "HiShareIntake"

    fun handle(app: Context, path: String) {
        val f = File(path)
        if (!f.isFile) {
            HiShareLog.write(app, "file", "落盘文件不存在：$path")
            return
        }
        val sizeText = HiSharePump.formatSize(f.length())
        val name = f.name

        // 2026-12-05 用户 m11094：华为分享传来的文件名不一定带对后缀（可能没有、
        // 也可能是 .apk.1 / .jpg 存了 png），所以判类型以**文件内容**为准，
        // 后缀只作辅助。判不出是 APK 或图片就直接拒收并删掉。
        val kind = HiShareFileType.detect(f)
        HiShareLog.write(
            app,
            "type",
            "$name ($sizeText) -> $kind, 头 ${HiShareFileType.headHex(f)}"
        )

        when (kind) {
            HiShareFileType.Kind.APK -> {
                if (HiShareSwitch.apkOn(app)) {
                    installApk(app, f, sizeText)
                } else {
                    reject(app, f, name, sizeText, "「接收 APK」开关没打开，安装包已丢弃")
                }
            }

            HiShareFileType.Kind.IMAGE -> {
                if (HiShareSwitch.imageOn(app)) {
                    setWallpaper(app, f, sizeText)
                } else {
                    reject(app, f, name, sizeText, "「接收图片」开关没打开，图片已丢弃")
                }
            }

            HiShareFileType.Kind.OTHER -> {
                // 「检测到类型与要的不符合就直接拒绝」——这里就是那个拒绝点。
                reject(app, f, name, sizeText, "只接收安装包和图片，其它文件已拒绝")
            }
        }
    }

    private fun reject(app: Context, f: File, name: String, sizeText: String, why: String) {
        HiShareLog.write(app, "reject", "$why：$name ($sizeText)")
        runCatching { f.delete() }
        HiSharePump.pushSkipped(name, sizeText, why)
        HiSharePump.notifyUser(app, "已拒绝接收", why)
    }

    /**
     * 补收：处理接收目录里遗留的文件。
     *
     * 事件队列在 Rust 进程内存里，进程一被杀就没了，但**文件已经落盘**。
     * 用户实测过「手机显示发送成功、车机这边一点动静都没有」，
     * 就是碰上服务重启把 `file` 事件丢了。这里在泵启动时扫一遍目录兜底。
     *
     * 只扫普通文件，跳过两份日志。
     */
    fun catchUp(app: Context) {
        val dir = HiShareCore.receiveDir(app)
        if (!dir.isDirectory) return
        val leftovers = runCatching {
            dir.listFiles()?.filter { it.isFile && it.name != "app.log" && it.name != "hishare.log" }
                .orEmpty()
        }.getOrDefault(emptyList())
        if (leftovers.isEmpty()) return
        HiShareLog.write(app, "catchup", "补收 ${leftovers.size} 个遗留文件")
        for (f in leftovers) {
            runCatching { handle(app, f.absolutePath) }
                .onFailure { Log.w(TAG, "补收失败：${f.name}", it) }
        }
    }

    private fun installApk(app: Context, f: File, sizeText: String) {
        HiShareLog.write(app, "apk", "收到 ${f.name} ($sizeText)")
        val problem = HiShareApkCheck.verify(f)
        if (problem != null) {
            HiShareLog.write(app, "verify", "校验不通过：$problem")
            HiSharePump.pushFailed(f.name, sizeText, problem)
            HiSharePump.notifyUser(app, "安装包不完整", problem)
            runCatching { f.delete() }
            return
        }

        val desc = HiShareApkCheck.describe(app, f)
        val pkg = runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageArchiveInfo(f.absolutePath, 0)?.packageName
        }.getOrNull()

        // 复制到私有目录再装：外部目录在安装期间可能被拿走。
        // 顺手清掉之前残留的暂存包：安装失败/超时那条路不会再回来删它，
        // 一份 15 MB，攒几次就把 cache 撑满了（用户 m10937 明确要「节省空间」）。
        slowCleanStaged(app)
        val staged = File(app.cacheDir, "hishare_${System.currentTimeMillis()}.apk")
        val copyOk = runCatching {
            f.inputStream().use { input -> staged.outputStream().use { input.copyTo(it) } }
            true
        }.getOrDefault(false)
        if (!copyOk) {
            HiSharePump.pushFailed(f.name, sizeText, "复制到私有目录失败")
            runCatching { f.delete() }
            return
        }
        // 原文件马上删：装的是私有目录那份，外面这份留着只是占空间。
        runCatching { f.delete() }

        HiSharePump.pushInstalling(f.name, sizeText, desc)
        when (val result = HiShareInstall.install(app, staged, pkg)) {
            is HiShareInstall.Result.Ok -> {
                HiShareLog.write(app, "install", "已提交安装 ${result.packageName}")
                HiSharePump.notifyUser(app, "正在安装", desc.ifEmpty { f.name })
            }
            is HiShareInstall.Result.Failed -> {
                HiShareLog.write(app, "install", "提交失败 ${result.reason}")
                HiSharePump.pushFailed(f.name, sizeText, result.reason)
                HiSharePump.notifyUser(app, "安装失败", result.reason)
            }
        }
        // 暂存文件**不在这里删**：回执可能失败，需要拿它走 pm 兜底。
        // 由 HiSharePump 的回执分支统一删（成功/兜底/彻底失败三条路都会删）。
    }

    private fun setWallpaper(app: Context, f: File, sizeText: String) {
        HiShareLog.write(app, "wallpaper", "收到 ${f.name} ($sizeText)")
        HiSharePump.pushInstalling(f.name, sizeText, "正在设为壁纸")
        val (w, h) = screenSize(app)
        val problem = HiShareWallpaper.apply(app, f, w, h, app.cacheDir)
        // 不管成功失败，原图都删掉 —— 成功的话壁纸已经另存到固定路径了。
        runCatching { f.delete() }
        if (problem == null) {
            HiShareLog.write(app, "wallpaper", "已设为壁纸")
            HiSharePump.pushInstalled(f.name, sizeText, "已设为车机壁纸")
            HiSharePump.notifyUser(app, "壁纸已更新", "桌面正在重新加载")
        } else {
            HiShareLog.write(app, "wallpaper", "设置失败：$problem")
            HiSharePump.pushFailed(f.name, sizeText, problem)
            HiSharePump.notifyUser(app, "壁纸设置失败", problem)
        }
    }

    /**
     * 清掉上次没删成的暂存包。
     *
     * 正常路径由回执删，但安装会话被系统丢弃 / 用户一直不点确认时不会走到回执，
     * 文件就永远留在 cache 里。这里按「不是当前这一秒的」判断太脆，
     * 直接删 10 分钟前的更稳（安装本身只花几秒）。
     */
    private fun slowCleanStaged(app: Context) {
        runCatching {
            val now = System.currentTimeMillis()
            app.cacheDir?.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("hishare_") && f.name.endsWith(".apk")) {
                    if (now - f.lastModified() > 10 * 60 * 1000L) {
                        val freed = f.length()
                        if (f.delete()) {
                            val freedText = HiSharePump.formatSize(freed)
                            HiShareLog.write(app, "clean", "清掉遗留暂存包 ${f.name}（$freedText）")
                        }
                    }
                }
            }
        }
    }

    private fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            p.x to p.y
        }
    }
}
