package io.github.mooncam.app

import android.content.Context
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONObject
import java.util.Locale

/**
 * English-first batch for hardcoded UI copy. Resource strings already
 * have values-en; this covers Kotlin literals on main surfaces and
 * recipe category names. Recipe body prompts stay as authored.
 */
internal object MoonI18n {
    fun english(c: Context): Boolean =
        !c.resources.configuration.locales[0].language.startsWith("zh")

    /** Current UI language bucket: zh / en / fr / ja (others fall back to en). */
    fun lang(c: Context): String {
        // Per-app language first: Worker/applicationContext may still carry
        // the system locale (notification copy stayed Chinese in 1.5.41).
        val appLang = runCatching { AppCompatDelegate.getApplicationLocales().get(0)?.language }.getOrNull()
        return when (appLang ?: c.resources.configuration.locales[0].language) {
            "zh" -> "zh"; "fr" -> "fr"; "ja" -> "ja"; else -> "en"
        }
    }

    // Central hardcoded-copy dictionary (assets/i18n-dict.json):
    // Chinese source -> [en, fr, ja]. Built 2026-12-29 i18n audit from
    // resource strings + recipeCopy map + translated hardcoded literals.
    // Loaded lazily, only for non-Chinese UI.
    @Volatile private var dict: Map<String, Array<String>>? = null
    @Volatile private var templates: List<Pair<String, Array<String>>> = emptyList()
    private val trCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun dict(c: Context): Map<String, Array<String>> {
        dict?.let { return it }
        synchronized(this) {
            dict?.let { return it }
            val map = HashMap<String, Array<String>>()
            runCatching {
                val text = c.applicationContext.assets.open("i18n-dict.json")
                    .bufferedReader().use { it.readText() }
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next(); val a = root.optJSONArray(k) ?: continue
                    if (a.length() >= 3) map[k] = arrayOf(a.optString(0), a.optString(1), a.optString(2))
                }
            }
            templates = map.entries.filter { it.key.contains("$") }
                .sortedByDescending { it.key.length }
                .map { it.key to it.value }
            dict = map
            return map
        }
    }

    private val HAN = Regex("[\\u4e00-\\u9fff]")

    /**
     * Translate a hardcoded Chinese UI string for the current language.
     * Exact dictionary hit first; otherwise template match where the
     * dictionary key carries ${...} placeholders and the runtime string
     * has values substituted (prefix/suffix anchored). Unknown strings
     * pass through unchanged (never blank, never crash).
     */
    fun tr(c: Context, s: String): String {
        val l = lang(c)
        if (l == "zh" || s.isEmpty() || !HAN.containsMatchIn(s)) return s
        val idx = when (l) { "fr" -> 1; "ja" -> 2; else -> 0 }
        val cacheKey = l + "|" + s
        trCache[cacheKey]?.let { return it }
        val d = dict(c)
        d[s]?.get(idx)?.takeIf { it.isNotBlank() }?.let { trCache[cacheKey] = it; return it }
        // Template: key contains ${...}; match literal segments in order.
        for ((key, vals) in templates) {
            val parts = key.split(Regex("(?<!%\\d)\\\$\\{[^}]*\\}|(?<!%\\d)\\\$[A-Za-z_][A-Za-z0-9_]*"))
            if (parts.size < 2) continue
            var pos = 0; val captured = mutableListOf<String>(); var ok = true
            for ((i, part) in parts.withIndex()) {
                if (part.isEmpty()) continue
                val at = s.indexOf(part, pos)
                if (at < 0 || (i == 0 && at != 0)) { ok = false; break }
                if (i > 0) captured += s.substring(pos, at)
                pos = at + part.length
            }
            if (!ok) continue
            if (parts.first().isEmpty() && captured.firstOrNull()?.let { HAN.containsMatchIn(it) } == true) continue
            if (parts.last().isNotEmpty() && pos != s.length) continue
            if (parts.last().isEmpty() && pos > s.length) continue
            if (captured.size != parts.size - 1) {
                if (parts.last().isEmpty()) captured += s.substring(pos) else continue
            }
            var out = vals[idx]; var n = 0
            out = Regex("(?<!%\\d)\\\$\\{[^}]*\\}|(?<!%\\d)\\\$[A-Za-z_][A-Za-z0-9_]*").replace(out) {
                captured.getOrNull(n++) ?: it.value
            }
            if (out.isNotBlank()) { trCache[cacheKey] = out; return out }
        }
        trCache[cacheKey] = s
        return s
    }

    /** Inside View.apply {} the receiver is the view; use its context. */
    fun tr(v: View, s: String): String = tr(v.context, s)

    fun t(c: Context, zh: String, en: String): String = when (lang(c)) {
        "zh" -> zh
        "en" -> en
        else -> tr(c, zh).takeIf { it != zh } ?: en
    }

    private val CATEGORY_EN = mapOf(
        "双格" to "Diptych", "单格" to "Single Frame", "风格" to "Style",
        "人像" to "Portrait", "风景" to "Landscape", "街头" to "Street",
        "胶片" to "Film", "夜景" to "Night", "宠物" to "Pets",
        "证件照" to "ID Photo", "修复" to "Repair", "节日" to "Seasonal",
        "节日限定" to "Seasonal", "跨年" to "New Year", "圣诞" to "Christmas",
        "建筑" to "Architecture", "美食" to "Food", "旅行" to "Travel",
        "日常" to "Everyday", "复古" to "Retro", "黑白" to "Black & White",
        "电影" to "Cinema", "动漫" to "Anime", "插画" to "Illustration",
        "收藏" to "Favourites", "全部" to "All", "最近" to "Recent",
        "导入" to "Imported", "自定义" to "Custom", "基础" to "Essentials",
        // Cloud prompt-pack v15 categories and top-level groups.
        "人物" to "People", "近景" to "Close-up", "远景" to "Wide Scene",
        "DIY发散" to "DIY Remix", "证件照与职业形象" to "ID & Professional",
        "产品广告" to "Product Ads", "建筑空间" to "Architecture & Space",
        "儿童" to "Kids", "封面海报" to "Covers & Posters",
        "冲击风格" to "Bold Styles", "场景" to "Scenes",
        "海报平面" to "Posters & Print", "海报与平面" to "Posters & Print",
        "风格实验" to "Style Lab", "我的提示词" to "My Prompts"
    )
    fun category(c: Context, name: String): String = when (lang(c)) {
        "zh" -> name
        "en" -> CATEGORY_EN[name] ?: tr(c, name)
        else -> tr(c, name).takeIf { it != name } ?: CATEGORY_EN[name] ?: name
    }
    fun locale(c: Context): Locale = c.resources.configuration.locales[0]
}
