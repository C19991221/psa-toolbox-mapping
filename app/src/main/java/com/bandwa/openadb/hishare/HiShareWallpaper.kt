package com.bandwa.openadb.hishare

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File

/**
 * 收到图片就当壁纸。
 *
 * 两条路都走，谁生效都不会影响另一条：
 * 1. 写到 `/storage/emulated/0/launcherPic/wallpaper.png` —— 我们注入过的桌面固定读这个文件
 *    （见 `Hook.applyWallpaper`），车机上这是主路径；
 * 2. 再调一次系统 `WallpaperManager.setBitmap` —— 原厂桌面 / 手机 / 别的桌面认这条。
 *
 * 解码一次有两个作用：① 挡掉「后缀是 .jpg 其实不是图片」的文件；
 * ② 顺手把超大图缩到屏幕大小，几 MB 的原图不会一直压在 /sdcard 上。
 */
object HiShareWallpaper {
    private const val TAG = "HiShareWallpaper"

    /** 与 `com.bandwa.openadb.presentation.main.person.LauncherSettingsDialog`
     *  和 `Hook.DEFAULT_WALLPAPER_PATH` 保持一致。 */
    const val WALLPAPER_PATH = "/storage/emulated/0/launcherPic/wallpaper.png"

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

    fun isImage(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXT

    /**
     * 把 [source] 设成壁纸。
     *
     * @return null 表示成功；否则是给用户看的原因。
     */
    fun apply(
        context: Context,
        source: File,
        screenWidth: Int,
        screenHeight: Int,
        cacheDir: File? = null,
    ): String? {
        if (!source.isFile || source.length() < 1024L) return "图片读不出来（文件太小）"

        // 先只读尺寸，算出采样率，避免把一张 6000×4000 的原图整个读进内存。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return "这个文件不是有效的图片"

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= screenWidth &&
            bounds.outHeight / (sample * 2) >= screenHeight
        ) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = runCatching { BitmapFactory.decodeFile(source.absolutePath, opts) }
            .getOrNull() ?: return "图片解码失败，可能格式不受支持"

        // ---- 路径 1：写注入桌面认的那个文件 ----
        val fileError = writeLauncherFile(decoded, cacheDir, context.packageName)

        // ---- 路径 2：系统壁纸接口（需要 SET_WALLPAPER 权限）----
        val systemError = runCatching {
            WallpaperManager.getInstance(context).setBitmap(decoded)
            null
        }.getOrElse { t ->
            Log.w(TAG, "系统壁纸接口失败", t)
            "系统接口失败（${t.javaClass.simpleName}${t.message?.let { "：$it" } ?: ""}）"
        }

        decoded.recycle()
        Log.i(
            TAG,
            "设壁纸结果：文件=${fileError ?: "成功"} 系统=${systemError ?: "成功"}（采样 1/$sample）"
        )

        if (fileError == null || systemError == null) {
            // 桌面读图要这个权限（车机是 targetSdk 25，直接 pm grant 就行）。
            runCatching {
                com.bandwa.openadb.util.ShellUtils.exec(
                    "pm grant com.android.launcher android.permission.READ_EXTERNAL_STORAGE"
                )
                com.bandwa.openadb.util.ShellUtils.exec("am force-stop com.android.launcher")
            }.onFailure { Log.w(TAG, "刷新桌面失败", it) }
            return null
        }
        return "设壁纸失败：$fileError；$systemError"
    }

    /**
     * 写 `/storage/emulated/0/launcherPic/wallpaper.png`。
     *
     * 三条保底，谁成谁算：
     * ① 应用进程直接写（车机上 `WRITE_EXTERNAL_STORAGE` 已授予，这条就成）；
     * ② 目录不存在时先用 shell `mkdir -p` 建出来（我们是 uid system，
     *    手机上 mkdirs() 会静默失败，实测报 ENOENT）；
     * ③ 还写不进去就 shell `cp` 一份 —— 走 system uid 的文件系统路径。
     */
    private fun writeLauncherFile(decoded: android.graphics.Bitmap, cacheDir: File?, packageName: String): String? {
        val target = File(WALLPAPER_PATH)

        // ① 先把存储权限补上：车机是 uid system，pm grant 一定成功；
        //    手机上这条会失败（普通应用没这个权限），但不影响后面走系统壁纸接口。
        runCatching {
            com.bandwa.openadb.util.ShellUtils.exec(
                "pm grant $packageName android.permission.WRITE_EXTERNAL_STORAGE"
            )
        }

        fun directWrite(): String? = runCatching {
            target.parentFile?.mkdirs()
            target.outputStream().use { out ->
                decoded.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            null
        }.getOrElse { t ->
            Log.w(TAG, "直接写壁纸失败：${target.absolutePath}", t)
            "${t.javaClass.simpleName}${t.message?.let { "：$it" } ?: ""}"
        }

        val first = directWrite()
        if (first == null) return null

        // ② 目录可能压根没建起来（createNewFile 之前就 ENOENT）。用 shell 建一次再试。
        runCatching {
            com.bandwa.openadb.util.ShellUtils.exec("mkdir -p ${target.parent}")
        }
        val second = directWrite()
        if (second == null) return null

        // ③ 最后退到 shell cp：先写进应用自己的 cache（一定有写权限），再让 uid system 拷过去。
        val viaShell = runCatching {
            val tmp = File(cacheDir ?: return@runCatching "没有 cacheDir", "hishare_wall.png")
            tmp.outputStream().use { out ->
                decoded.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            val r = com.bandwa.openadb.util.ShellUtils.exec(
                "cp -f ${tmp.absolutePath} ${target.absolutePath} && chmod 644 ${target.absolutePath}"
            )
            runCatching { tmp.delete() }
            if (r.isSuccess) null else "shell cp 失败：${r.output.trim()}"
        }.getOrElse { t ->
            "shell cp 异常：${t.javaClass.simpleName}"
        }
        Log.i(TAG, "写壁纸文件结果：直接写=$first 重试=$second shell=$viaShell")
        return viaShell
    }
}
