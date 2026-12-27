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
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_PRESETS = 500
    private const val MAX_ARCHIVE = 2000
    private const val MAX_SUBJECTS = 3000
    private const val MAX_GROUPS = 32

    internal class Pack(
        val version: Int,
        val updatedAt: String,
        val guard: String?,
        val subjects: Map<String, List<String>>,
        val subjectOrder: List<String>,
        val presets: List<GradePreset>,
        val archive: MoonVisualArchive,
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
    @Volatile private var loadAttempted = false
    private var fetching = false
    private val pendingCallbacks = mutableListOf<(FetchResult) -> Unit>()

    /** 启动/建 store 时调用：把磁盘缓存载入单例。重复调用无副作用。 */
    fun ensureLoaded(context: Context) {
        if (loadAttempted) return
        synchronized(lock) {
            if (loadAttempted) return
            loadAttempted = true
            cached = runCatching {
                val file = File(context.applicationContext.filesDir, CACHE_FILE)
                if (!file.isFile || file.length() !in 1..MAX_BYTES) null
                else parse(file.readText(Charsets.UTF_8))
            }.getOrElse {
                android.util.Log.e("MoonPromptPack", "Cached prompt pack could not be read", it)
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
        val request = Request.Builder().url(URL)
            .header("Accept", "application/json")
            .apply {
                // 公开只读：不带账号 token。ETag 只在本地包可用时才发。
                val etag = prefs.getString(KEY_ETAG, null)
                if (previous != null && !etag.isNullOrBlank()) header("If-None-Match", etag)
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
            synchronized(lock) { cached = pack; loadAttempted = true }
            return if (previous != null && previous.version == pack.version) {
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
        require(version > 0) { "version must be positive" }
        val presetsJson = root.optJSONArray("presets") ?: error("missing presets")
        val archiveJson = root.optJSONArray("archive") ?: error("missing archive")
        require(presetsJson.length() in 1..MAX_PRESETS) { "presets count out of range" }
        require(archiveJson.length() in 1..MAX_ARCHIVE) { "archive count out of range" }

        // archive 与内置资产同格式，复用同一套严格校验（id 形态、条数、方向长度等）。
        val archive = MoonVisualArchive.read(archiveJson.toString())
        require(archive.entries.isNotEmpty()) { "archive empty" }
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
                require(title.length in 1..32 && title.none(Char::isISOControl)) {
                    "preset $i title invalid"
                }
                require(direction.length in 1..6000 &&
                    direction.none { it.isISOControl() && it !in "\n\r\t" }) {
                    "preset $i direction invalid"
                }
                // 与 archive 同 id 的条目以 archive 为准，避免列表出现重复 id。
                if (id in archiveIds || !seen.add(id)) continue
                add(GradePreset(id, GradeRecipe(title, direction, category.creative, category)))
            }
        }
        require(presets.isNotEmpty()) { "presets empty after dedupe" }

        // guard 可选：过短/过长视为没有，派发时回退内置 v3，不因它整包失败。
        val guard = root.optString("guard").trim()
            .takeIf { it.length in 50..8000 }

        val subjects = parseSubjects(root.optJSONObject("subjects"))
        val subjectOrder = parseSubjectOrder(root.optJSONArray("subject_order"))
        return Pack(version, root.optString("updated_at"), guard, subjects,
            subjectOrder, presets, archive, parseAuthors(root.optJSONArray("authors")))
    }

    /** 分组名校验：新分类随包下发，名字要短、无控制字符、不与固定 tab 撞名。 */
    private fun validGroupName(name: String): Boolean =
        name.length in 1..16 && name.none(Char::isISOControl) &&
            name !in setOf(MoonRecipeSubjects.personalTab, "全部", "收藏")

    private fun parseSubjectOrder(json: JSONArray?): List<String> {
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

    private fun parseSubjects(json: JSONObject?): Map<String, List<String>> {
        if (json == null) return emptyMap()
        val result = mutableMapOf<String, List<String>>()
        val seenGroups = hashSetOf<String>()
        val keys = json.keys()
        while (keys.hasNext() && result.size < MAX_SUBJECTS) {
            val id = keys.next()
            val groups = json.optJSONArray(id) ?: continue
            // 接受云端新分类名（动态 tab 的来源），但总量封顶防坏包刷出几百个 tab。
            val valid = (0 until groups.length())
                .map { groups.optString(it).trim() }
                .filter(::validGroupName)
                .distinct()
                .filter { it in seenGroups || seenGroups.size < MAX_GROUPS }
                .take(8)
            if (id.isNotBlank() && valid.isNotEmpty()) {
                seenGroups += valid
                result[id] = valid
            }
        }
        return result
    }
}
