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
    fun apply(context: Context, source: File, screenWidth: Int, screenHeight: Int): String? {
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
        val fileError = writeLauncherFile(decoded)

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

    /** 写 `/storage/emulated/0/launcherPic/wallpaper.png`；失败时退到应用私有目录。 */
    private fun writeLauncherFile(decoded: android.graphics.Bitmap): String? {
        fun saveTo(target: File): String? {
            return runCatching {
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    decoded.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                null
            }.getOrElse { t ->
                Log.w(TAG, "写壁纸文件失败：${target.absolutePath}", t)
                "${t.javaClass.simpleName}${t.message?.let { "：$it" } ?: ""}"
            }
        }
        val public = saveTo(File(WALLPAPER_PATH))
        if (public == null) return null
        // 公开目录写不进去（手机上是 scoped storage / 没授存储权限），退到私有目录：
        // 车机上不存在这种情况，手机上至少能靠系统壁纸接口生效。
        return public
    }
}
