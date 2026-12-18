package io.github.mooncam.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 匿名错误 + 方案用量上报。默认开启，用户可在设置 · 反馈里关闭
 * （开关即 MoonErrorLog 的 remote_opt_in，未设置过默认开，手动关过不覆盖）。
 *
 * POST https://moon.oblivia.cc/v1/telemetry
 * body {events:[{type:"error"|"preset_use", name, count?, app_version, ts}]}
 *
 * 只报错误类型/脱敏摘要与方案 id 使用计数。不含照片、提示词内容、
 * 账号标识、设备 id、密钥。自定义方案只记 "custom"，不报其本地 id。
 * 本地累积，启动时与累积到阈值时批量发；失败静默，下次再试。
 * 关闭开关时清掉未发送的累积，之后不再记录、不再发送。
 */
internal object MoonTelemetry {
    private const val URL = "https://moon.oblivia.cc/v1/telemetry"
    private const val PREFS = "moon_telemetry"
    private const val KEY_COUNTS = "preset_counts"
    private const val KEY_ERROR_WATERMARK = "error_watermark"
    private const val KEY_DISCARD_PENDING_ERRORS = "discard_pending_errors"
    private const val MAX_DISTINCT_PRESETS = 300
    private const val MAX_EVENTS_PER_BATCH = 100
    private const val FLUSH_THRESHOLD = 20

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val flushing = AtomicBoolean(false)
    private val lock = Any()

    fun enabled(context: Context): Boolean = MoonErrorLog.remoteOptIn(context)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 方案实际用于一次冲洗时计数（自定义方案合并为 custom）。 */
    fun notePresetUse(context: Context, preset: GradePreset) {
        if (!enabled(context)) return
        val name = if (preset.custom) "custom" else preset.id
        if (!name.matches(Regex("[A-Za-z0-9_\\-]{1,64}"))) return
        val total = synchronized(lock) {
            val counts = readCounts(context)
            if (name !in counts && counts.size >= MAX_DISTINCT_PRESETS) return
            counts[name] = (counts[name] ?: 0) + 1
            writeCounts(context, counts)
            counts.values.sum()
        }
        if (total >= FLUSH_THRESHOLD) flush(context)
    }

    /**
     * 关闭开关时调用：未发送的累积一并清掉。本地错误日志在关闭期间仍会
     * 记录（供用户手动发邮件报告），但绝不能在重新开启时补报关闭期间的
     * 错误——置 discard 标记，下一次 flush 先把水位线推到当下再发。
     */
    fun clearPending(context: Context) {
        synchronized(lock) {
            prefs(context).edit()
                .remove(KEY_COUNTS)
                .putLong(KEY_ERROR_WATERMARK, System.currentTimeMillis())
                .putBoolean(KEY_DISCARD_PENDING_ERRORS, true)
                .apply()
        }
    }

    /** 后台批量上报新错误 + 方案计数。失败静默保留待发。 */
    fun flush(context: Context) {
        val app = context.applicationContext
        if (!enabled(app)) return
        if (!flushing.compareAndSet(false, true)) return
        Thread {
            try {
                runCatching { flushBlocking(app) }
            } finally {
                flushing.set(false)
            }
        }.apply { isDaemon = true; name = "moon-telemetry" }.start()
    }

    private fun flushBlocking(app: Context) {
        if (!enabled(app)) return
        val version = MoonAbout.versionName(app)
        val now = System.currentTimeMillis()
        val events = JSONArray()

        // 新错误：水位线之后、未上报过的。name = area + 脱敏摘要。
        // 首次启用水位线设为当前：只报此后的新错误，不追溯上报旧日志。
        if (!prefs(app).contains(KEY_ERROR_WATERMARK)) {
            prefs(app).edit().putLong(KEY_ERROR_WATERMARK, now).apply()
        }
        if (prefs(app).getBoolean(KEY_DISCARD_PENDING_ERRORS, false)) {
            // 刚从关闭恢复：关闭期间记下的错误一律不报，水位线推到现在。
            prefs(app).edit()
                .remove(KEY_DISCARD_PENDING_ERRORS)
                .putLong(KEY_ERROR_WATERMARK, now)
                .apply()
        }
        val watermark = prefs(app).getLong(KEY_ERROR_WATERMARK, now)
        val newErrors = MoonErrorLog.entries(app)
            .filter { it.optLong("at") > watermark }
            .take(MAX_EVENTS_PER_BATCH)
        var maxErrorAt = watermark
        for (entry in newErrors) {
            val at = entry.optLong("at")
            if (at > maxErrorAt) maxErrorAt = at
            events.put(JSONObject()
                .put("type", "error")
                .put("name", errorName(entry.optString("area"), entry.optString("message")))
                .put("app_version", entry.optString("version").ifBlank { version })
                .put("ts", at))
        }

        // 方案用量计数。
        val counts = synchronized(lock) { readCounts(app) }
        val sentCounts = counts.entries.take(MAX_EVENTS_PER_BATCH - events.length())
        for ((name, count) in sentCounts) {
            if (count <= 0) continue
            events.put(JSONObject()
                .put("type", "preset_use")
                .put("name", name)
                .put("count", count)
                .put("app_version", version)
                .put("ts", now))
        }
        if (events.length() == 0) return

        val body = JSONObject().put("events", events).toString()
            .toRequestBody("application/json".toMediaType())
        // 发送前最后一刻再查开关：用户刚关掉就别再发这一批。
        if (!enabled(app)) return
        val request = Request.Builder().url(URL).post(body).build()
        client.newCall(request).execute().use { response ->
            // 400 = 这批事件格式不被接受，重发永远还是 400：直接丢弃推进
            // 水位线，免得一条毒事件堵住之后所有上报。其他失败保留重试。
            if (!response.isSuccessful && response.code != 400) return
        }

        // 成功才推进水位线并扣掉已发计数（期间新增的计数保留）。
        synchronized(lock) {
            val remaining = readCounts(app)
            for ((name, count) in sentCounts) {
                val left = (remaining[name] ?: 0) - count
                if (left > 0) remaining[name] = left else remaining.remove(name)
            }
            writeCounts(app, remaining)
            prefs(app).edit().putLong(KEY_ERROR_WATERMARK, maxErrorAt).apply()
        }
    }

    /**
     * 错误摘要脱敏：去掉 URL、邮箱、文件路径、长 token 与数字串，
     * 只留类型与大意。提示词/照片内容本就不进错误日志，这里再兜一层。
     */
    internal fun errorName(area: String, message: String): String {
        val summary = message
            .replace(Regex("https?://\\S+"), "<url>")
            .replace(Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+"), "<mail>")
            .replace(Regex("(/[^\\s:]+)+"), "<path>")
            .replace(Regex("[A-Za-z0-9_\\-]{20,}"), "<token>")
            .replace(Regex("\\d{4,}"), "#")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
        val cleanArea = area.replace(Regex("[^A-Za-z0-9_\\-:]"), "").take(40)
            .ifBlank { "error" }
        val raw = if (summary.isBlank()) cleanArea else "$cleanArea: $summary"
        // 服务端 name 只许字母数字 _-. 与汉字、最长 80：冒号/空格/尖括号等
        // 一律折成下划线并截断，否则整批事件被拒。
        return raw.replace(Regex("[^A-Za-z0-9_\\-.\u4e00-\u9fff]+"), "_")
            .trim('_').take(80).trim('_').ifBlank { "error" }
    }

    private fun readCounts(context: Context): MutableMap<String, Int> {
        val raw = prefs(context).getString(KEY_COUNTS, null) ?: return mutableMapOf()
        return runCatching {
            val json = JSONObject(raw)
            val map = mutableMapOf<String, Int>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optInt(key, 0)
                if (value > 0) map[key] = value
            }
            map
        }.getOrDefault(mutableMapOf())
    }

    private fun writeCounts(context: Context, counts: Map<String, Int>) {
        val json = JSONObject()
        counts.forEach { (name, count) -> json.put(name, count) }
        prefs(context).edit().putString(KEY_COUNTS, json.toString()).apply()
    }
}
