package io.github.mooncam.app

import android.content.Context
import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in remote diagnostics (Settings > About > 远程诊断日志, default OFF).
 * When the user enables it, uploads the capture trace + error journal +
 * own-process logcat tail to Moon Gateway on launch / shutter finish /
 * capture watchdog, so a stuck-capture device can be diagnosed remotely
 * without USB/adb or manual export. Auto-expires 14 days after enabling.
 * No photos, prompts, account identifiers or keys are included.
 */
internal object MoonDiagUpload {
    private const val URL = "https://moon.oblivia.cc/v1/diag/report"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val lastUploadMs = AtomicLong(0)
    private const val PREFS = "moon_diag"
    private const val KEY_ENABLED_AT = "enabled_at"
    private const val OPT_IN_TTL_MS = 14L * 24 * 60 * 60 * 1000

    fun enabled(context: Context): Boolean {
        val at = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_ENABLED_AT, 0L)
        return at > 0L && System.currentTimeMillis() - at < OPT_IN_TTL_MS
    }

    fun setEnabled(context: Context, on: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ENABLED_AT, if (on) System.currentTimeMillis() else 0L)
            .apply()
    }

    fun upload(context: Context, reason: String, force: Boolean = false) {
        val app = context.applicationContext
        if (!force && !enabled(app)) return
        val now = System.currentTimeMillis()
        val last = lastUploadMs.get()
        if (now - last < 15_000L) return
        if (!lastUploadMs.compareAndSet(last, now)) return
        Thread {
            runCatching {
                val report = buildString {
                    append("reason=").append(reason).append('\n')
                    append(MoonErrorLog.reportText(app))
                    append("\n\n--- logcat (own pid, tail) ---\n")
                    append(ownLogcatTail())
                }.takeLast(60_000)
                val body = JSONObject()
                    .put("reason", reason.take(40))
                    .put("app_version", MoonAbout.versionName(app))
                    .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("android", Build.VERSION.RELEASE)
                    .put("report", report)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val request = Request.Builder().url(URL).post(body).build()
                client.newCall(request).execute().use { it.isSuccessful }
            }
        }.apply { isDaemon = true; name = "moon-diag-upload" }.start()
    }

    private fun ownLogcatTail(): String = runCatching {
        val pid = android.os.Process.myPid()
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid=$pid", "-t", "400"))
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor(5, TimeUnit.SECONDS)
        text.takeLast(24_000)
    }.getOrDefault("(logcat unavailable)")
}
