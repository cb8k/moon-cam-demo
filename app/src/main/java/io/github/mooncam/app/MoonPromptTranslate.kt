package io.github.mooncam.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Prompt-body translation toggle (Otto 2026-12-29): detail shows the
 * original prompt by default; "译文/原文" switch fetches a translation
 * from the gateway (library ids only, server-cached). Generation always
 * uses the original direction text.
 */
internal object MoonPromptTranslate {
    private const val PREFS = "moon_prompt_translations"

    fun cached(c: Context, id: String, lang: String): String? =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("$id|$lang", null)

    fun fetch(c: Context, id: String, lang: String, done: (String?) -> Unit) {
        cached(c, id, lang)?.let { done(it); return }
        thread {
            val text = runCatching {
                val conn = URL(MoonCloud.BASE_URL + "/v1/prompts/translate")
                    .openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 15000
                conn.readTimeout = 130000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use {
                    it.write(JSONObject().put("id", id).put("lang", lang).toString().toByteArray())
                }
                if (conn.responseCode != 200) null
                else JSONObject(conn.inputStream.bufferedReader().readText())
                    .optString("text").takeIf(String::isNotBlank)
            }.getOrNull()
            if (text != null) {
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("$id|$lang", text).apply()
            }
            (c as? Activity)?.runOnUiThread { done(text) } ?: done(text)
        }
    }

    /**
     * Builds the detail block: localized one-line description (if any),
     * original/translation toggle (library recipes only), prompt body.
     * [extra] is appended after the body (picker notes).
     */
    fun detailView(
        c: Context, preset: GradePreset, extra: String = "",
        bodyColor: Int = 0xffe8e8ec.toInt(), mutedColor: Int = 0xffb8b8c0.toInt()
    ): View {
        val d = c.resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        val column = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        MoonRecipePresentation.summary(c, preset)?.let { desc ->
            column.addView(TextView(c).apply {
                text = desc; textSize = 13f; setTextColor(mutedColor)
                setPadding(0, dp(10), 0, 0)
            })
        }
        val body = TextView(c).apply {
            text = preset.recipe.direction + if (extra.isNotBlank()) "\n\n" + extra else ""
            textSize = 13f; setTextColor(bodyColor); setPadding(0, dp(10), 0, 0)
        }
        if (!preset.custom && !preset.imported) {
            val lang = MoonI18n.lang(c)
            var showingTranslation = false
            val toggle = TextView(c).apply {
                text = MoonI18n.tr(c, "查看译文")
                textSize = 12f; setTextColor(Color.WHITE)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat(); setColor(0xff2a2a2e.toInt())
                }
            }
            toggle.setOnClickListener {
                if (showingTranslation) {
                    showingTranslation = false
                    body.text = preset.recipe.direction + if (extra.isNotBlank()) "\n\n" + extra else ""
                    toggle.text = MoonI18n.tr(c, "查看译文")
                } else {
                    toggle.text = MoonI18n.tr(c, "翻译中…")
                    fetch(c, preset.id, lang) { translated ->
                        if (translated == null) {
                            toggle.text = MoonI18n.tr(c, "译文暂不可用，点此重试")
                        } else {
                            showingTranslation = true
                            body.text = translated + if (extra.isNotBlank()) "\n\n" + extra else ""
                            toggle.text = MoonI18n.tr(c, "查看原文")
                        }
                    }
                }
            }
            column.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        }
        column.addView(body)
        return column
    }
}
