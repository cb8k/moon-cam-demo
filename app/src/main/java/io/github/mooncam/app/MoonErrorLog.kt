package io.github.mooncam.app

import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local error journal for diagnostics. Entries auto-expire after 14 days and
 * the journal is capped, so stale errors never pile up.
 * Anonymous reporting (error type/desensitized summary + preset-use counts,
 * see MoonTelemetry) is on by default and can be turned off in Settings;
 * a manual off is never overridden. Entries must never contain API keys,
 * prompts or photo data.
 */
internal object MoonErrorLog {
    private const val PREFS = "moon_error_log"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_REMOTE_OPT_IN = "remote_opt_in"
    private const val MAX_ENTRIES = 50
    private const val TTL_MS = 14L * 24 * 60 * 60 * 1000

    fun record(context: Context, area: String, message: String) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val kept = decode(prefs.getString(KEY_ENTRIES, null))
                .filter { now - it.optLong("at") < TTL_MS }
                .takeLast(MAX_ENTRIES - 1)
            val entry = JSONObject()
                .put("at", now)
                .put("area", area.take(40))
                .put("message", message.take(300))
                .put("version", MoonAbout.versionName(context))
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("android", Build.VERSION.RELEASE)
            val array = JSONArray()
            kept.forEach { array.put(it) }
            array.put(entry)
            prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
        }.onFailure { Log.w("MoonErrorLog", "record failed", it) }
    }

    fun entries(context: Context): List<JSONObject> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        return decode(prefs.getString(KEY_ENTRIES, null))
            .filter { now - it.optLong("at") < TTL_MS }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_ENTRIES).apply()
    }

    /** 匿名上报开关：默认开启（新装/未设置过），用户手动关过的不覆盖。 */
    fun remoteOptIn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_REMOTE_OPT_IN, true)

    fun setRemoteOptIn(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_REMOTE_OPT_IN, enabled).apply()
    }

    /** Plain-text report the user can review before sending by email. */
    fun reportText(context: Context): String {
        val list = entries(context)
        if (list.isEmpty()) return "暂无错误记录。"
        return list.joinToString("\n") { e ->
            "[${e.optString("area")}] ${e.optString("message")} " +
                "(v${e.optString("version")}, ${e.optString("device")}, Android ${e.optString("android")})"
        }
    }

    private fun decode(raw: String?): List<JSONObject> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { array.getJSONObject(it) }
        }.getOrDefault(emptyList())
    }
}
