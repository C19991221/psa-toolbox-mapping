package com.bandwa.openadb.util

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 方向盘右滚轮的独立审查记录器。
 *
 * 为什么单独留一套：滚轮「偶发自动切歌」是时序问题，混在全局 logcat 里会被别的日志冲掉，
 * 而且用户不一定能赶在缓冲区滚动之前抓日志。这里在内存里留一份自己的环形缓冲（进程内常开），
 * 复现之后到「音乐助手」页一键导出成文本，现场直接拿走。
 *
 * 记录**只在内存里**，不主动写盘 —— 避免每条事件都碰 IO。导出时才落文件。
 */
object WheelMonitor {

    /** 滤波开关的 SharedPreferences 键（存在 MyPrefs 里，服务与界面都读得到）。 */
    const val PREF_FILTER = "wheel_filter"

    /** 上拨（上一曲）要连续拨几下才切一次，1~5。 */
    const val PREF_UP_COUNT = "wheel_up_count"

    /** 下拨（下一曲）要连续拨几下才切一次，1~5。 */
    const val PREF_DOWN_COUNT = "wheel_down_count"

    /** 默认上拨 2 下才切一次（现场报的就是「偶发一次拨动切两首」）。 */
    const val DEFAULT_UP_COUNT = 2

    /** 默认下拨 1 下就切（用户 m07200 的用法：上滑 2 次、下滑 1 次）。 */
    const val DEFAULT_DOWN_COUNT = 1

    /**
     * 去抖窗口：同一次物理拨动的重复上报间隔通常 < 100ms。
     * 小于该值的重复事件直接丢弃，不参与配对 —— 否则「一次拨动两次上报」正好会被
     * 当成「用户拨了两下」而切歌，问题原样保留。
     */
    const val DEBOUNCE_MS = 150L

    /** 配对窗口：两次有效拨动的间隔在 [DEBOUNCE_MS, PAIR_WINDOW_MS] 内才算「连续两次」。 */
    const val PAIR_WINDOW_MS = 1500L

    private const val TAG = "PSA.Wheel"
    private const val DIR = "/sdcard/PSA/wheel"
    private const val PREFS = "MyPrefs"
    private const val MAX_RECORDS = 300

    private val records = ArrayDeque<String>(MAX_RECORDS)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 追加一条记录（线程安全，超上限丢最旧的）。同时打一条 logcat 方便 adb 直接看。 */
    @Synchronized
    fun record(line: String) {
        while (records.size >= MAX_RECORDS) {
            records.removeFirst()
        }
        val stamped = timeFmt.format(Date()) + " " + line
        records.addLast(stamped)
        Log.d(TAG, line)
    }

    @Synchronized
    fun count(): Int = records.size

    @Synchronized
    fun snapshot(): List<String> = records.toList()

    @Synchronized
    fun clear() {
        records.clear()
    }

    /** 滤波开关默认打开：用户要的就是「连续拨几下才切一次」。 */
    fun filterEnabled(ctx: Context): Boolean =
        runCatching {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_FILTER, true)
        }.getOrDefault(true)

    /** 上拨要几下才切一次（1~5，越界会被夹住）。 */
    fun upCount(ctx: Context?): Int = readCount(ctx, PREF_UP_COUNT, DEFAULT_UP_COUNT)

    /** 下拨要几下才切一次（1~5，越界会被夹住）。 */
    fun downCount(ctx: Context?): Int = readCount(ctx, PREF_DOWN_COUNT, DEFAULT_DOWN_COUNT)

    private fun readCount(ctx: Context?, key: String, def: Int): Int {
        val raw = runCatching {
            ctx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getInt(key, def) ?: def
        }.getOrDefault(def)
        return raw.coerceIn(WheelFilter.MIN_REQUIRED, WheelFilter.MAX_REQUIRED)
    }

    /**
     * 把当前缓冲导出成文本文件。
     *
     * @return 给人看的提示（含落盘路径，或失败原因）
     */
    fun export(ctx: Context?): String {
        val lines = snapshot()
        val outDir = resolveOutDir(ctx)
        if (outDir == null) {
            return "导出失败：没有可写目录（/sdcard/PSA/wheel 与 App 内部目录都建不出来）"
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(outDir, "wheel_$stamp.txt")
        val sb = StringBuilder()
        sb.append("PSA工具箱 · 滚轮按键记录\n")
        sb.append("导出时间：")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            .append('\n')
        sb.append("机型：").append(Build.MODEL).append(" / ").append(Build.DISPLAY).append('\n')
        sb.append("滤波开关：")
            .append(
                if (ctx != null && filterEnabled(ctx)) "开" else
                    if (ctx == null) "未知" else "关（每次拨动都切）"
            )
            .append('\n')
        if (ctx != null && filterEnabled(ctx)) {
            sb.append("上拨要拨 ").append(upCount(ctx)).append(" 下才切一次\n")
            sb.append("下拨要拨 ").append(downCount(ctx)).append(" 下才切一次\n")
        }
        sb.append("去抖窗口：").append(DEBOUNCE_MS).append(" ms\n")
        sb.append("配对窗口：").append(PAIR_WINDOW_MS).append(" ms\n")
        sb.append("记录条数：").append(lines.size).append("（上限 ").append(MAX_RECORDS).append("）\n")
        sb.append('\n')
        sb.append("格式：时间 key=方向 raw=原始键态 gap=距上一次有效拨动的间隔 判定\n")
        sb.append("说明：raw=2 是 MCU 的重复上报（服务里归一成 0 处理），\n")
        sb.append("      看到两条 raw 不同的记录间隔极短，就是同一次拨动被上报了两次。\n")
        sb.append("      「列表焦点」那条表示滚轮交给了原厂列表，不参与切歌。\n")
        sb.append("------\n")
        if (lines.isEmpty()) {
            sb.append("（没有任何记录：滚轮事件一次都没上报到工具箱，\n")
            sb.append("  说明这个键没有被 MCU 通道送到本应用，问题不在滤波这一层。）\n")
        } else {
            lines.forEach { sb.append(it).append('\n') }
        }

        return runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            "已导出 ${lines.size} 条 → ${file.absolutePath}"
        }.getOrElse {
            "写入失败：${it.message}"
        }
    }

    private fun resolveOutDir(ctx: Context?): File? {
        val sd = File(DIR)
        if ((sd.exists() || sd.mkdirs()) && sd.canWrite()) return sd
        val inner = ctx?.let { File(it.filesDir, "wheel") } ?: return null
        if (inner.exists() || inner.mkdirs()) return inner
        return null
    }
}
