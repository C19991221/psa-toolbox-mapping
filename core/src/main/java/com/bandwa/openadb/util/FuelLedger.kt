package com.bandwa.openadb.util

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

object FuelLedger {
    private const val TAG = "FuelLedger"
    private const val FILE_NAME = "fuel_ledger.jsonl"

    /**
     * 一条加油记录。
     *
     * **金额单位是「分」**（[amountCents]），因为用户在 v5.3.16 之后要求精确到分。
     * 旧版本存的是「元」的整数，读旧文件时按 `amount * 100` 换算（见 [readAll]）。
     *
     * [pricePerLiterCents] 油价（分/升）、[litersCenti] 升数（0.01 L）都是可空的可选信息：
     * 用户可能只记金额，也可能只填油价+升数让金额自动算出来。
     */
    data class Entry(
        val id: String = "",
        val timestamp: Long,
        val amountCents: Int,
        val percentBefore: Int,
        val percentAfter: Int,
        val totalMileageKm: Float?,
        val manual: Boolean = false,
        val skipped: Boolean = false,
        val pricePerLiterCents: Int? = null,
        val litersCenti: Int? = null,
    ) {
        val amountYuan: Float get() = amountCents / 100f
    }

    /** 把「分」格式化成两位小数的元，例如 12050 -> "120.50"。 */
    fun formatYuan(cents: Int): String {
        val sign = if (cents < 0) "-" else ""
        val abs = kotlin.math.abs(cents)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }

    /** 把「0.01 升」格式化成两位小数的升，例如 2548 -> "25.48"。 */
    fun formatLiters(centiLiters: Int): String =
        "${centiLiters / 100}.${(centiLiters % 100).toString().padStart(2, '0')}"

    /** 油箱容量（0.01 L）显示成两位小数，例如 5300 -> "53.00"。 */
    fun formatTank(centiLiters: Int): String = formatLiters(centiLiters)

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun append(context: Context, entry: Entry): Boolean {
        return try {
            val record = if (entry.id.isEmpty()) entry.copy(id = UUID.randomUUID().toString()) else entry
            val bytes = (entryToJson(record).toString() + "\n").toByteArray()
            java.io.FileOutputStream(file(context), true).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "append failed: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }

    private fun rewrite(context: Context, entries: List<Entry>): Boolean {
        val target = file(context)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        val text = entries.joinToString("") { entryToJson(it).toString() + "\n" }
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return false
            }
        }
        return true
    }

    @Synchronized
    fun updateAmount(
        context: Context,
        entry: Entry,
        amountCents: Int,
        pricePerLiterCents: Int? = entry.pricePerLiterCents,
        litersCenti: Int? = entry.litersCenti,
    ): Boolean {
        return try {
            val entries = readAll(context).map {
                if (it.id == entry.id) {
                    it.copy(
                        amountCents = amountCents,
                        skipped = false,
                        pricePerLiterCents = pricePerLiterCents,
                        litersCenti = litersCenti,
                    )
                } else {
                    it
                }
            }
            rewrite(context, entries)
        } catch (e: Exception) {
            Log.w(TAG, "updateAmount failed: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }

    @Synchronized
    fun delete(context: Context, entry: Entry): Boolean {
        return try {
            rewrite(context, readAll(context).filterNot { it.id == entry.id })
        } catch (e: Exception) {
            Log.w(TAG, "delete failed: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }

    private fun entryToJson(entry: Entry): JSONObject = JSONObject().apply {
        if (entry.id.isNotEmpty()) put("id", entry.id)
        put("ts", entry.timestamp)
        // 新版写精确到分的 amountCents；同时写一份整数元的 amount，
        // 万一退回旧版本读，至少还有个大致的金额，不会变成 null/0。
        put("amountCents", entry.amountCents)
        put("amount", entry.amountCents / 100)
        put("percentBefore", entry.percentBefore)
        put("percentAfter", entry.percentAfter)
        entry.pricePerLiterCents?.takeIf { it > 0 }?.let { put("priceCents", it) }
        entry.litersCenti?.takeIf { it > 0 }?.let { put("litersCenti", it) }
        entry.totalMileageKm?.takeIf { it.isFinite() }?.let { put("mileageKm", it.toDouble()) }
        if (entry.manual) put("manual", true)
        if (entry.skipped) put("skipped", true)
    }

    data class Segment(
        val km: Float,
        val liters: Float,
        val per100Km: Float,

        val costPerKm: Float?,
    )

    /**
     * 相邻两条记录之间的油耗。
     *
     * [tankCentiLiters] 油箱容量，单位 0.01 L（小数容量是用户 m24885 要求：
     * 「油箱容量两位数就行，小数点后两位」—— 53.5 L 这种容量按整数存会差半升）。
     */
    fun consumptionByEntry(entries: List<Entry>, tankCentiLiters: Int): Map<String, Segment> {
        if (entries.size < 2 || tankCentiLiters <= 0) return emptyMap()

        val usable = entries
            .sortedBy { it.timestamp }
            .filter {
                !it.manual &&
                    it.percentBefore in 0..100 &&
                    it.percentAfter in 0..100 &&
                    it.totalMileageKm != null
            }
        val result = HashMap<String, Segment>()
        for (i in 1 until usable.size) {
            val prev = usable[i - 1]
            val cur = usable[i]
            val prevMileage = prev.totalMileageKm ?: continue
            val curMileage = cur.totalMileageKm ?: continue
            if (!prevMileage.isFinite() || !curMileage.isFinite()) continue
            val km = curMileage - prevMileage
            val drop = prev.percentAfter - cur.percentBefore
            if (km <= 1f || drop <= 0) continue
            val liters = tankCentiLiters * drop / 10000f
            val per100Km = liters * 100f / km
            if (!per100Km.isFinite() || per100Km <= 0f || per100Km > 100f) continue
            val costPerKm = if (prev.amountCents > 0) prev.amountYuan / km else null
            result[cur.id] = Segment(km, liters, per100Km, costPerKm)
        }
        return result
    }

    /** 本次加油升数估算：油量百分比变化 × 油箱容量。返回 null 表示数据不足以估算。 */
    fun refueledLiters(entry: Entry, tankCentiLiters: Int): Float? {
        if (entry.manual || tankCentiLiters <= 0) return null
        if (entry.percentBefore !in 0..100 || entry.percentAfter !in 0..100) return null
        val delta = entry.percentAfter - entry.percentBefore
        if (delta <= 0) return null
        return tankCentiLiters * delta / 10000f
    }

    /**
     * 本次加油实际升数。用户填过「升数」就直接用，没填才退回按油量百分比估算。
     * 明确区分两者，是因为估算值受油箱容量影响，误差可以有 3~5 升。
     */
    fun litersOf(entry: Entry, tankCentiLiters: Int): Pair<Float, Boolean>? {
        val actual = entry.litersCenti?.takeIf { it > 0 }?.let { it / 100f }
        if (actual != null) return actual to true
        val estimate = refueledLiters(entry, tankCentiLiters) ?: return null
        return estimate to false
    }

    /**
     * 按加油记录反推油箱容量（0.01 L）。不足两条可用记录时返回 null。
     *
     * 原理：用户填的「加油金额」和「油价」能算出真实加了多少升，
     * 而仪表上的油量百分比涨幅是已知的 ⇒ 容量 ≈ 升数 ÷ 涨幅 × 100。
     * 每条记录各算一遍取中位数（抗单条数据异常），再与当前设定值比对：
     * 差得多就说明当前设定不对，界面上提示用户改。
     *
     * ⚠ 只对「用户填了油价」的记录有效 —— 没油价时升数是按当前容量反算的，
     * 再拿它反推容量会自己等于自己。
     */
    fun estimateTankCentiLiters(entries: List<Entry>): Int? {
        val samples = entries.mapNotNull { entry ->
            if (entry.manual) return@mapNotNull null
            val price = entry.pricePerLiterCents?.takeIf { it > 0 } ?: return@mapNotNull null
            if (entry.percentBefore !in 0..100 || entry.percentAfter !in 0..100) return@mapNotNull null
            val delta = entry.percentAfter - entry.percentBefore
            if (delta <= 0) return@mapNotNull null
            // 金额 ÷ 油价 = 升数（0.01 L）；升数 ÷ 涨幅 = 整箱容量。
            val litersCenti = if (entry.litersCenti?.let { it > 0 } == true) {
                entry.litersCenti!!
            } else {
                litersCentiFromCents(entry.amountCents, price) ?: return@mapNotNull null
            }
            val capacity = litersCenti.toLong() * 100 / delta
            // 20~200 L 之外的一律当脏数据（换算出来的油箱不可能是这个量级）。
            if (capacity < 2000 || capacity > 20000) return@mapNotNull null
            capacity.toInt()
        }
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        return sorted[sorted.size / 2]
    }

    /** 按「升数 × 油价」校验金额：两者都填了才返回算出来的分。 */
    fun centsFromPriceAndLiters(pricePerLiterCents: Int?, litersCenti: Int?): Int? {
        if (pricePerLiterCents == null || litersCenti == null) return null
        if (pricePerLiterCents <= 0 || litersCenti <= 0) return null
        return Math.round(pricePerLiterCents * litersCenti / 100.0).toInt()
    }

    /** 金额 ÷ 油价 = 升数（0.01 L）。油价为空返回 null。 */
    fun litersCentiFromCents(cents: Int, pricePerLiterCents: Int?): Int? {
        if (pricePerLiterCents == null || pricePerLiterCents <= 0 || cents <= 0) return null
        return Math.round(cents * 100.0 / pricePerLiterCents).toInt()
    }

    /** 金额 ÷ 升数 = 油价（分/升）。升数为空返回 null。 */
    fun priceCentsFromCents(cents: Int, litersCenti: Int?): Int? {
        if (litersCenti == null || litersCenti <= 0 || cents <= 0) return null
        return Math.round(cents * 100.0 / litersCenti).toInt()
    }

    @Synchronized
    fun readAll(context: Context): List<Entry> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return try {
            f.readLines().mapIndexedNotNull { index, line ->
                if (line.isBlank()) return@mapIndexedNotNull null
                try {
                    val json = JSONObject(line)
                    val ts = json.optLong("ts")
                    val mileage = json.optDouble("mileageKm", Double.NaN).toFloat()
                    // 旧记录只有整数「元」的 amount；新记录有精确到分的 amountCents。
                    val cents = if (json.has("amountCents")) {
                        json.optInt("amountCents")
                    } else {
                        json.optInt("amount") * 100
                    }
                    Entry(
                        id = json.optString("id").ifEmpty { "legacy-$ts-$index" },
                        timestamp = ts,
                        amountCents = cents,
                        percentBefore = json.optInt("percentBefore"),
                        percentAfter = json.optInt("percentAfter"),
                        totalMileageKm = mileage.takeIf { it.isFinite() },
                        manual = json.optBoolean("manual", false),
                        skipped = json.optBoolean("skipped", false),
                        pricePerLiterCents = json.optInt("priceCents", 0).takeIf { it > 0 },
                        litersCenti = json.optInt("litersCenti", 0).takeIf { it > 0 },
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "skip bad line: ${e.message}")
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "read failed: ${e.javaClass.simpleName} ${e.message}")
            emptyList()
        }
    }

    /** 用于界面提示：把分格式化成「¥120.50」。 */
    fun formatYuanWithSymbol(cents: Int): String = "¥" + formatYuan(cents)

    /** 调试/日志用。 */
    fun describe(entry: Entry): String =
        String.format(
            Locale.US,
            "¥%s price=%s liters=%s",
            formatYuan(entry.amountCents),
            entry.pricePerLiterCents?.let { formatYuan(it) } ?: "-",
            entry.litersCenti?.let { formatLiters(it) } ?: "-",
        )
}
