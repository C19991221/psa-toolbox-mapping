package com.bandwa.openadb.util.lb

import android.content.Context
import com.bandwa.openadb.util.apk.RemoteHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * 总里程排行榜。
 *
 * 参与条件由用户自己决定：诊断页「实际总里程」后面的开关，默认关。
 * 打开后上传三样东西：**本机随机 ID、用户自己填的昵称、总里程**。
 * 车架号、位置、账号一概不上传 —— 随机 ID 是装机时生成的 UUID，
 * 卸载重装会变，跟车本身没有任何可反查的关系。
 */
data class LbEntry(val nick: String, val km: Int)

data class LbBoard(
    val top: List<LbEntry> = emptyList(),
    val total: Int = 0,
    /** 自己的名次，0 表示还没有自己的记录。 */
    val myRank: Int = 0,
)

/** 协议编解码。抽成纯函数是为了能在 JVM 单元测试里直接验，不用起 Android。 */
object LbJson {
    const val MAX_NICK_LENGTH = 12

    /**
     * 昵称清洗：去掉换行/控制字符，压掉连续空白，截断到 [MAX_NICK_LENGTH]。
     * 昵称会显示在别人的车机上，所以不能留换行（会把列表撑乱）和控制字符。
     */
    fun normalizeNick(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length <= MAX_NICK_LENGTH) cleaned else cleaned.substring(0, MAX_NICK_LENGTH).trim()
    }

    /** 没有昵称时用这个占位，保证榜单里不出现空名字。 */
    fun displayNick(raw: String): String = normalizeNick(raw).ifEmpty { "匿名车主" }

    fun encodeSubmit(deviceId: String, nick: String, km: Int, ts: Long): String =
        JSONObject()
            .put("d", deviceId)
            .put("n", displayNick(nick))
            .put("k", km)
            .put("t", ts)
            .toString()

    /** `/top` 的返回。字段缺失一律当 0/空，宁可少显示也不抛。 */
    fun decodeTop(text: String): LbBoard {
        val root = JSONObject(text)
        val array = root.optJSONArray("top") ?: JSONArray()
        val entries = ArrayList<LbEntry>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val km = item.optInt("k", -1)
            if (km < 0) continue
            entries += LbEntry(displayNick(item.optString("n", "")), km)
        }
        return LbBoard(
            top = entries,
            total = root.optInt("total", entries.size),
            myRank = root.optInt("myRank", 0),
        )
    }

    /** `/submit` 的返回：成功给名次与总人数，失败给 reason。 */
    fun decodeSubmit(text: String): LbBoard {
        val root = JSONObject(text)
        if (!root.optBoolean("ok", false)) {
            throw IOException(root.optString("reason", "服务器拒绝了这次上传"))
        }
        return LbBoard(total = root.optInt("total", 0), myRank = root.optInt("rank", 0))
    }
}

/** 本机参与排行所需的本地状态。全部落在独立 prefs，清数据时跟着一起没。 */
object LbPrefs {
    private const val PREFS = "com.bandwa.openadb.leaderboard"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_NICK = "nick"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_LAST_UPLOAD = "last_upload_at"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, false)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun nick(ctx: Context): String = prefs(ctx).getString(KEY_NICK, "").orEmpty()

    fun setNick(ctx: Context, nick: String) {
        prefs(ctx).edit().putString(KEY_NICK, LbJson.normalizeNick(nick)).apply()
    }

    /**
     * 装机随机 ID。不是 ANDROID_ID、不是车架号 —— 那两个都能反查到车，
     * 这里就是要一个「跟车无关、重装就换」的号码。
     */
    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        val existing = p.getString(KEY_DEVICE, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString().replace("-", "")
        p.edit().putString(KEY_DEVICE, created).apply()
        return created
    }

    fun lastUploadAt(ctx: Context): Long = prefs(ctx).getLong(KEY_LAST_UPLOAD, 0L)

    fun markUploaded(ctx: Context, ts: Long) {
        prefs(ctx).edit().putLong(KEY_LAST_UPLOAD, ts).apply()
    }
}

/**
 * HTTP 客户端。
 *
 * 服务端是可选部署的（见 ota/leaderboard/），地址由构建期 `psa.lbBase` 注入。
 * 没配地址时 [isConfigured] 为 false，界面直接不显示排行入口 —— 不假装能用。
 */
object LbClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun isConfigured(base: String): Boolean = base.isNotBlank()

    suspend fun submit(base: String, deviceId: String, nick: String, km: Int): LbBoard =
        withContext(Dispatchers.IO) {
            val url = base.trimEnd('/') + "/submit"
            val body = LbJson.encodeSubmit(deviceId, nick, km, System.currentTimeMillis() / 1000)
            val request = Request.Builder()
                .url(url)
                .post(body.toRequestBody(jsonType))
                .build()
            RemoteHttp.client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                // 429/400 时服务端回的也是 `{"ok":false,"reason":"中文原因"}`。
                // 直接把 `HTTP 429: {...}` 抛给用户，看见的是一串 JSON，等于没说。
                val reason = runCatching {
                    val root = JSONObject(text)
                    if (root.optBoolean("ok", false)) null else root.optString("reason", "")
                }.getOrNull()
                if (!reason.isNullOrBlank()) throw IOException(reason)
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${text.take(120)}")
                }
                LbJson.decodeSubmit(text)
            }
        }

    suspend fun top(base: String, deviceId: String, limit: Int = 20): LbBoard =
        withContext(Dispatchers.IO) {
            val url = base.trimEnd('/') + "/top?n=$limit&d=$deviceId"
            val request = Request.Builder().url(url).get().build()
            RemoteHttp.client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${text.take(120)}")
                }
                LbJson.decodeTop(text)
            }
        }
}
