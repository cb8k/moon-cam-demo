package io.github.mooncam.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 云端提示词包：GET https://moon.oblivia.cc/v1/prompt-pack，公开只读，
 * 不带账号 token、不依赖登录（开源版同样直连拉取）。
 *
 * 包格式：{version, updated_at, guard, subjects:{id:[分组]},
 * presets:[{id,title,category,direction}], archive:[moon_visual_archive.json 同格式数组]}
 *
 * 本地缓存 filesDir/prompt-pack.json + prefs 存 etag/version。离线/失败用缓存，
 * 无缓存用内置。包数据单例缓存，刷新成功后整体替换，读取方每次现取。
 */
internal object MoonPromptPack {
    private const val URL = "https://moon.oblivia.cc/v1/prompt-pack"
    private const val PREFS = "moon_prompt_pack"
    private const val KEY_ETAG = "etag"
    private const val KEY_VERSION = "version"
    private const val CACHE_FILE = "prompt-pack.json"
    private const val BUNDLED_ASSET = "prompt-pack.json"
    /** 低于此版本的包含已下架的自生成提示词，一律丢弃（缓存/下发都拒）。 */
    private const val MIN_VERSION = 15
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_PRESETS = 500
    private const val MAX_ARCHIVE = 2000
    private const val MAX_SUBJECTS = 3000
    private const val MAX_GROUPS = 32
    /** Brand/IP-flagged recipes hidden in the Play channel only
        (Labubu/LEGO/Gundam/block-toy titles, audit 2026-12-29).
        Direct-install keeps them; author packs stay default-off. */
    val PLAY_HIDDEN_IDS = setOf("ml-zh-0013", "ml-zh-0014", "ml-be-0005", "ml-si-0004", "ml-xq-0052")

    internal class Pack(
        val version: Int,
        val updatedAt: String,
        val guard: String?,
        val subjects: Map<String, List<String>>,
        val subjectOrder: List<String>,
        val presets: List<GradePreset>,
        val archive: MoonVisualArchive,
        /** subjects 里的细标签（非场景/作者分组），只进搜索不进页签（QA UI-07）。 */
        val fineTags: Map<String, List<String>> = emptyMap(),
        val authors: List<MoonAuthorPacks.AuthorInfo> = emptyList()
    )

    internal sealed interface FetchResult {
        data class Updated(val version: Int) : FetchResult
        data class UpToDate(val version: Int) : FetchResult
        data object Failed : FetchResult
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile private var cached: Pack? = null
    /** cached 是否来自云端缓存（内置回退包不发 ETag，避免 304 卡在旧包）。 */
    @Volatile private var cachedFromCloud = false
    @Volatile private var loadAttempted = false
    private var fetching = false
    private val pendingCallbacks = mutableListOf<(FetchResult) -> Unit>()

    /** 启动/建 store 时调用：把磁盘缓存载入单例。重复调用无副作用。 */
    fun ensureLoaded(context: Context) {
        if (loadAttempted) return
        synchronized(lock) {
            if (loadAttempted) return
            loadAttempted = true
            val app = context.applicationContext
            val file = File(app.filesDir, CACHE_FILE)
            val fromCache = runCatching {
                if (!file.isFile || file.length() !in 1..MAX_BYTES) null
                else parse(file.readText(Charsets.UTF_8))
            }.getOrElse {
                // 旧缓存 version<15/含自生成特征/损坏：强制失效，删文件+清
                // etag/version，启动 fetch 重新拉取，不再回退旧包内容。
                android.util.Log.w("MoonPromptPack",
                    "Discarding stale prompt pack cache: ${it.message}")
                runCatching { file.delete() }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_ETAG).remove(KEY_VERSION).apply()
                null
            }
            cachedFromCloud = fromCache != null
            // 无有效云端缓存时回退内置 v15 包（assets/prompt-pack.json），
            // 离线也有 crawl 102 + VAE 154，不再回退自生成内置目录。
            cached = fromCache ?: runCatching {
                app.assets.open(BUNDLED_ASSET).bufferedReader(Charsets.UTF_8)
                    .use { parse(it.readText()) }
            }.getOrElse {
                android.util.Log.e("MoonPromptPack", "Bundled prompt pack could not be read", it)
                null
            }
        }
    }

    /** 当前云端包（无缓存为 null，读取方回退内置）。 */
    fun current(context: Context): Pack? {
        ensureLoaded(context)
        return cached
    }

    /** 无 context 的读取（guard/subjects 在派发路径上没有 context）。 */
    fun currentOrNull(): Pack? = cached

    fun cachedVersion(context: Context): Int =
        current(context)?.version
            ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_VERSION, 0)

    /**
     * 后台拉取。带 If-None-Match（仅当本地包已成功载入，避免坏缓存+304 卡死）；
     * 304 不变，200 校验通过后原子写缓存并替换单例。回调在主线程。
     * 并发调用合并为一次请求，回调全部通知。
     */
    fun fetch(context: Context, onResult: (FetchResult) -> Unit = {}) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            pendingCallbacks += onResult
            if (fetching) return
            fetching = true
        }
        Thread {
            val result = runCatching {
                fetchBlocking(app).also {
                    // 主包检查后，已开启作者包跟随查更新（ETag，304 不动）。
                    runCatching { MoonAuthorPacks.refreshEnabled(app) }
                }
            }.getOrElse {
                android.util.Log.w("MoonPromptPack", "Prompt pack fetch failed: ${it.message}")
                FetchResult.Failed
            }
            val callbacks = synchronized(lock) {
                fetching = false
                pendingCallbacks.toList().also { pendingCallbacks.clear() }
            }
            mainHandler.post { callbacks.forEach { runCatching { it(result) } } }
        }.apply { isDaemon = true; name = "moon-prompt-pack" }.start()
    }

    private fun fetchBlocking(app: Context): FetchResult {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = cached
        val previousFromCloud = cachedFromCloud
        // cache-bust 查询串 + no-cache 头：防中间缓存把旧包（自生成残留）
        // 继续喂给新版 App；服务端按 pathname 路由，查询串不影响。
        val bustUrl = URL + "?v=" + (previous?.version ?: 0) +
            "&t=" + System.currentTimeMillis()
        val request = Request.Builder().url(bustUrl)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .apply {
                // 公开只读：不带账号 token。ETag 只在本地云端包可用时才发，
                // 内置回退包不发，避免 304 后永远停在内置版。
                val etag = prefs.getString(KEY_ETAG, null)
                if (cachedFromCloud && previous != null && !etag.isNullOrBlank()) {
                    header("If-None-Match", etag)
                }
            }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 304) {
                return FetchResult.UpToDate(previous?.version ?: prefs.getInt(KEY_VERSION, 0))
            }
            if (!response.isSuccessful) return FetchResult.Failed
            val body = response.body ?: return FetchResult.Failed
            if (body.contentLength() > MAX_BYTES) return FetchResult.Failed
            val text = body.string()
            if (text.length > MAX_BYTES) return FetchResult.Failed
            // 校验不过整包丢弃，继续用旧缓存/内置，绝不半更新。
            val pack = runCatching { parse(text) }.getOrElse {
                android.util.Log.w("MoonPromptPack", "Prompt pack rejected: ${it.message}")
                return FetchResult.Failed
            }
            // 原子写：先写临时文件再 rename，进程被杀也不会留下半截缓存。
            val target = File(app.filesDir, CACHE_FILE)
            val temp = File(app.filesDir, "$CACHE_FILE.tmp")
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.delete()
                return FetchResult.Failed
            }
            prefs.edit()
                .putString(KEY_ETAG, response.header("ETag"))
                .putInt(KEY_VERSION, pack.version)
                .apply()
            synchronized(lock) { cached = pack; cachedFromCloud = true; loadAttempted = true }
            // 内置回退 -> 云端包即使同版本也算 Updated，触发 UI 重载列表。
            return if (previousFromCloud && previous != null && previous.version == pack.version) {
                FetchResult.UpToDate(pack.version)
            } else {
                FetchResult.Updated(pack.version)
            }
        }
    }

    /** 解析+校验。任一硬性条件不满足抛异常，调用方整包丢弃。 */
    internal fun parse(text: String): Pack {
        val root = JSONObject(text)
        val version = root.optInt("version", 0)
        require(version >= MIN_VERSION) { "version $version below minimum $MIN_VERSION" }
        val presetsJson = root.optJSONArray("presets") ?: error("missing presets")
        val archiveJson = root.optJSONArray("archive") ?: error("missing archive")
        require(presetsJson.length() in 1..MAX_PRESETS) { "presets count out of range" }
        require(archiveJson.length() in 1..MAX_ARCHIVE) { "archive count out of range" }

        // archive 与内置资产同格式，复用同一套严格校验（id 形态、条数、方向长度等）。
        val archive = MoonVisualArchive.read(archiveJson.toString())
        require(archive.entries.isNotEmpty()) { "archive empty" }
        // 自生成特征：旧内置 archive 的编号段（1..174）已整体下架，
        // 任何包再带该段 id 都整包拒绝。用编号判定，不在代码里留旧 id。
        require(archive.entries.none { isRetiredSelfGeneratedId(it.preset.id) }) {
            "pack contains retired self-generated archive ids"
        }
        val archiveIds = archive.entries.mapTo(hashSetOf()) { it.preset.id }

        val seen = hashSetOf<String>()
        val presets = buildList {
            for (i in 0 until presetsJson.length()) {
                val item = presetsJson.optJSONObject(i) ?: error("preset $i not an object")
                val id = item.optString("id").trim()
                val title = item.optString("title").trim()
                val direction = item.optString("direction").trim()
                val category = categoryOf(item) ?: error("preset $i category invalid")
                require(id.isNotBlank() && id.length <= 64 && id.none(Char::isISOControl)) {
                    "preset $i id invalid"
                }
                require(!isRetiredSelfGeneratedId(id)) {
                    "preset $i is a retired self-generated id"
                }
                require(title.length in 1..32 && title.none(Char::isISOControl)) {
                    "preset $i title invalid"
                }
                require(direction.length in 1..12000 &&
                    direction.none { it.isISOControl() && it !in "\n\r\t" }) {
                    "preset $i direction invalid"
                }
                if (BuildConfig.PLAY_BUILD && id in PLAY_HIDDEN_IDS) continue
                // 与 archive 同 id 的条目以 archive 为准，避免列表出现重复 id。
                if (id in archiveIds || !seen.add(id)) continue
                // 包若带 english/title_en 就认它，标题本地化不再只靠代码表。
                val english = listOf("english", "title_en", "englishTitle")
                    .firstNotNullOfOrNull { key ->
                        item.optString(key).trim().takeIf { it.length in 1..64 && it.none(Char::isISOControl) }
                    }.orEmpty()
                // 单格封面（v21 设计封面 643 条全覆盖）：只收自家域名 https。
                fun coverField(key: String) = item.optString(key).trim().takeIf {
                    it.length in 1..512 && it.startsWith("https://moon.oblivia.cc/") &&
                        it.none { ch -> ch.isISOControl() || ch == ' ' }
                }.orEmpty()
                val coverUrl = coverField("cover_url")
                fun loc(key: String, max: Int) = item.optString(key).trim()
                    .takeIf { it.length in 1..max && it.none(Char::isISOControl) }.orEmpty()
                add(GradePreset(id, GradeRecipe(title, direction, category.creative, category),
                    englishTitle = english, coverUrl = coverUrl,
                    titleFr = loc("title_fr", 96), titleJa = loc("title_ja", 96),
                    descZh = loc("desc_zh", 160), descEn = loc("desc_en", 200),
                    descFr = loc("desc_fr", 200), descJa = loc("desc_ja", 200),
                    coverEn = coverField("cover_en"), coverFr = coverField("cover_fr"),
                    coverJa = coverField("cover_ja")))
            }
        }
        require(presets.isNotEmpty()) { "presets empty after dedupe" }

        // guard 可选：过短/过长视为没有，派发时回退内置 v3，不因它整包失败。
        val guard = root.optString("guard").trim()
            .takeIf { it.length in 50..8000 }

        val subjectOrder = parseSubjectOrder(root.optJSONArray("subject_order"))
        val (subjects, fineTags) = parseSubjects(root.optJSONObject("subjects"), subjectOrder.toSet())
        return Pack(version, root.optString("updated_at"), guard, subjects,
            subjectOrder, presets, archive, fineTags, parseAuthors(root.optJSONArray("authors")))
    }

    /** 已下架自生成 archive 编号段判定（ml-va- 前缀 + 1..174）。 */
    private fun isRetiredSelfGeneratedId(id: String): Boolean {
        if (!id.startsWith("ml-va-")) return false
        val slot = id.removePrefix("ml-va-").toIntOrNull() ?: return false
        return slot in 1..174
    }

    /** 分组名校验：新分类随包下发，名字要短、无控制字符、不与固定 tab 撞名。 */
    private fun validGroupName(name: String): Boolean =
        name.length in 1..16 && name.none(Char::isISOControl) &&
            name !in setOf(MoonRecipeSubjects.personalTab, "全部", "收藏")

    private fun parseSubjectOrder(json: JSONArray?): List<String> {
        // subject_order 缺失时回退新场景顺序，不再退回旧五组把新场景
        // 全过滤掉（QA UI-10 离线/缺序回退）。
        if (json == null) return MoonRecipeSubjects.builtinGroups
        val order = (0 until json.length())
            .map { json.optString(it).trim() }
            .filter(::validGroupName)
            .distinct()
            .take(MAX_GROUPS)
        return order.ifEmpty { MoonRecipeSubjects.builtinGroups }
    }

    /** 作者目录清单：代码三字母大写，名字短；坏条目逐条丢，不拖垮整包。 */
    private fun parseAuthors(json: JSONArray?): List<MoonAuthorPacks.AuthorInfo> {
        if (json == null) return emptyList()
        return (0 until minOf(json.length(), 32)).mapNotNull { i ->
            val item = json.optJSONObject(i) ?: return@mapNotNull null
            val code = item.optString("code").trim().uppercase()
            val name = item.optString("name").trim()
            if (!Regex("^[A-Z]{3}$").matches(code) || name.length !in 1..32 ||
                name.any(Char::isISOControl)) null
            else MoonAuthorPacks.AuthorInfo(
                code, name,
                item.optInt("count", 0).coerceAtLeast(0),
                item.optInt("version", 0).coerceAtLeast(0),
                item.optLong("bytes", 0).coerceAtLeast(0),
                item.optBoolean("available", false),
                item.optBoolean("bundled", false)
            )
        }.distinctBy { it.code }
    }

    private fun categoryOf(item: JSONObject): PresetCategory? {
        val raw = item.optString("category").trim()
        PresetCategory.byId(raw)?.let { return it }
        // 容忍中文分类名，避免服务端用 label 时整包被拒。
        return when (raw) {
            "画质", "画质优化" -> PresetCategory.QUALITY
            "调色" -> PresetCategory.COLOR
            "风格", "创意", "创意 · 风格化", "风格化" -> PresetCategory.STYLE
            "艺术", "艺术家", "创意 · 艺术家参考" -> PresetCategory.ARTIST
            "版式", "海报", "平面", "创意 · 海报与拼贴" -> PresetCategory.LAYOUT
            else -> if (item.has("creative")) {
                PresetCategory.read("", item.optBoolean("creative"))
            } else null
        }
    }

    private fun parseSubjects(json: JSONObject?, allowed: Set<String>):
        Pair<Map<String, List<String>>, Map<String, List<String>>> {
        if (json == null) return emptyMap<String, List<String>>() to emptyMap()
        val result = mutableMapOf<String, List<String>>()
        val fine = mutableMapOf<String, List<String>>()
        val keys = json.keys()
        while (keys.hasNext() && result.size < MAX_SUBJECTS) {
            val id = keys.next()
            val groups = json.optJSONArray(id) ?: continue
            // 接受云端新分类名（动态 tab 的来源），但总量封顶防坏包刷出几百个 tab。
            // 1.5.35: subjects 含数百细标签，只保留 subject_order 的场景/
            // 作者分组；此前 32 组上限按出现顺序截断，场景组被细标签挤掉，
            // 页签只剩基础预设路由。细标签不进浏览分组，但保留进搜索
            // （QA UI-07：搜「电影感/霓虹」这类细标签要有结果）。
            // subject_order 缺失/为空时 allowed 只剩回退场景序，仍认已知
            // 场景/作者名，不把新场景整组过滤掉。
            val known = allowed + MoonRecipeSubjects.knownGroupNames
            val names = (0 until groups.length())
                .map { groups.optString(it).trim() }
                .filter(::validGroupName)
                .distinct()
            val valid = names.filter { it in known || MoonRecipeSubjects.isAuthorCode(it) }.take(8)
            val tags = names.filter { it !in valid }.take(12)
            if (id.isNotBlank() && valid.isNotEmpty()) result[id] = valid
            if (id.isNotBlank() && tags.isNotEmpty()) fine[id] = tags
        }
        return result to fine
    }
}
