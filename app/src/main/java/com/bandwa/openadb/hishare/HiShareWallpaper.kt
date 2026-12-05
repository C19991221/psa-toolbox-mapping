package com.bandwa.openadb.hishare

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File

/**
 * 收到图片就当壁纸。
 *
 * 壁纸的落点由桌面注入层决定：`Hook.applyWallpaper` 固定读
 * `/storage/emulated/0/launcherPic/wallpaper.png`，所以这里只需要把图片
 * 解码、缩放到屏幕尺寸再存成这张 png，然后重启桌面让它重新贴一次。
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

        val target = File(WALLPAPER_PATH)
        target.parentFile?.mkdirs()
        val saved = runCatching {
            target.outputStream().use { out ->
                decoded.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
        }.getOrDefault(false)

        // 老写法只写文件：那是给我们注入过的桌面用的（它固定读这个 png）。
        // 但车机换成原厂桌面 / 别的桌面时没人读这个文件，所以再走一次系统壁纸接口。
        // 两条路都试，谁生效都不会影响另一条。
        val systemOk = runCatching {
            val wm = android.app.WallpaperManager.getInstance(context)
            wm.setBitmap(decoded)
            true
        }.getOrDefault(false)
        decoded.recycle()
        if (!saved && !systemOk) return "写入壁纸失败，车机存储可能满了"

        // 桌面读图要这个权限（车机是 targetSdk 25，直接 pm grant 就行）。
        runCatching {
            com.bandwa.openadb.util.ShellUtils.exec(
                "pm grant com.android.launcher android.permission.READ_EXTERNAL_STORAGE"
            )
            com.bandwa.openadb.util.ShellUtils.exec("am force-stop com.android.launcher")
        }.onFailure { Log.w(TAG, "刷新桌面失败", it) }

        Log.i(TAG, "壁纸已更新：${target.absolutePath}（${target.length()} B，采样 1/$sample）")
        return null
    }
}
