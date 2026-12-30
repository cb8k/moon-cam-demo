package io.github.mooncam.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 双格作者包按需下载（Otto 2026-12-23：设置里开启之后才去云端下载
 * 对应的提示词和图片，不默认载入）。
 *
 * 主包只含非作者条目 + VAE（随主包，开关默认关）+ 作者
 * 目录清单（authors 数组）。XQB/XXD/后续作者各一个独立作者包：
 * GET https://moon.oblivia.cc/v1/prompt-pack/author/<code小写>
 * 格式见 diptych-prompts/AUTHOR-PACK-FORMAT.md。
 *
 * 未开启的作者零下载、零载入；开启时下载并缓存到 filesDir，离线可用；
 * 关闭不删缓存（再开秒开），设置页可清理已关闭作者的缓存。
 * 封面走 cover_url 懒加载，不随包下载图片二进制。
 */
internal object MoonAuthorPacks {
    data class AuthorInfo(
        val code: String,
        val name: String,
        val count: Int,
        val version: Int,
        val bytes: Long,
        val available: Boolean,
        val bundled: Boolean
    )

    enum class State { READY, DOWNLOADING, FAILED, NOT_DOWNLOADED, UNAVAILABLE }

    private class AuthorPack(
        val code: String,
        val version: Int,
        val subjects: Map<String, List<String>>,
        val archive: MoonVisualArchive
    )

    private const val BASE_URL = "https://moon.oblivia.cc/v1/prompt-pack/author/"
    private const val PREFS = "moon_author_packs"
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_ARCHIVE = 1000

    /** 内置目录兜底：主包清单到达前设置页也能列出作者；available 以清单为准。 */
    private val builtinCatalog = listOf(
        AuthorInfo("VAE", "Vaeen Ai Design", 154, 0, 0, available = true, bundled = true),
        AuthorInfo("XQB", "星期八", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("XXD", "小小东", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("BER", "Berryxia.AI", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("YIZ", "一泽Eze", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("JSH", "Just_sharon7", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("SIP", "sipteaandcoffee", 0, 0, 0, available = false, bundled = false),
        AuthorInfo("ZHO", "ZHO", 0, 0, 0, available = false, bundled = false)
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile private var loadAttempted = false
    private val loaded = mutableMapOf<String, AuthorPack>()
    private val downloading = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()

    /** 作者目录：主包清单优先，内置兜底补齐，顺序 VAE 在前其余按代码。 */
    fun catalog(): List<AuthorInfo> {
        val manifest = MoonPromptPack.currentOrNull()?.authors.orEmpty()
        val byCode = builtinCatalog.associateBy { it.code }.toMutableMap()
        manifest.forEach { byCode[it.code] = it }
        return byCode.values.sortedWith(compareBy({ it.code != "VAE" }, { it.code }))
    }

    fun info(code: String): AuthorInfo? = catalog().firstOrNull { it.code == code }

    private fun cacheFile(context: Context, code: String) =
        File(context.applicationContext.filesDir, "author-pack-${code.lowercase()}.json")

    /**
     * 启动载入：只载已开启作者的本地缓存，未开启的连文件都不读（零载入）。
     * VAE 随主包，不走这里。
     */
    fun ensureLoaded(context: Context) {
        if (loadAttempted) return
        synchronized(lock) {
            if (loadAttempted) return
            loadAttempted = true
            MoonRecipeSubjects.load(context)
            catalog().filter { !it.bundled && MoonRecipeSubjects.isGroupEnabled(it.code) }
                .forEach { author ->
                    val file = cacheFile(context, author.code)
                    if (file.isFile && file.length() in 1..MAX_BYTES) {
                        runCatching { parse(file.readText(Charsets.UTF_8), author.code) }
                            .onSuccess { loaded[author.code] = it }
                            .onFailure {
                                // 缓存损坏：删文件+记失败，状态行如实报
                                // 下载失败可重试，不再假报「已下载」。
                                android.util.Log.w("MoonAuthorPacks",
                                    "Cached ${author.code} pack unreadable: ${it.message}")
                                runCatching { file.delete() }
                                failed += author.code
                            }
                    }
                }
        }
    }

    /** 该作者条目当前是否已载入可用（VAE 随主包恒可用）。 */
    fun isLoaded(code: String): Boolean =
        info(code)?.bundled == true || synchronized(lock) { code in loaded }

    fun state(context: Context, code: String): State {
        val author = info(code) ?: return State.UNAVAILABLE
        if (author.bundled) return State.READY
        synchronized(lock) {
            if (code in loaded) return State.READY
            if (code in downloading) return State.DOWNLOADING
            if (code in failed) return State.FAILED
        }
        // 缓存文件在但没载入（作者开启时才启用/上次载入失败）不算
        // READY：如实报未下载，点按走 download 先试本地缓存再联网。
        return if (author.available) State.NOT_DOWNLOADED else State.UNAVAILABLE
    }

    // 卡顿专项（1.5.26）：mergedSubjects/loadedEntries 此前每次调用都复制
    // 整张 subjects map / flatMap 全部作者条目，而 supports()/browse 逐条
    // 触发——800 条浏览等于成千上万次整表复制，全在主线程。按
    // (主包 subjects 实例, 已载入作者包实例集合) 缓存，包变化自动失效。
    private var mergedCacheMain: Map<String, List<String>>? = null
    private var mergedCacheStamp: String? = null
    private var mergedCache: Map<String, List<String>>? = null
    private var entriesCacheStamp: String? = null
    private var entriesCache: List<MoonVisualArchive.Entry>? = null

    /** 已载入作者包指纹（代码+实例），供上层缓存键使用，O(作者数)。 */
    fun loadedStamp(): String = synchronized(lock) {
        if (loaded.isEmpty()) "0"
        else loaded.entries.joinToString(",") { "${it.key}@${System.identityHashCode(it.value)}" }
    }

    /** 已载入作者包的 subjects 并入主包 subjects（浏览/开关过滤统一口径）。 */
    fun mergedSubjects(main: Map<String, List<String>>): Map<String, List<String>> {
        val stamp = loadedStamp()
        if (stamp == "0") return main
        synchronized(lock) {
            mergedCache?.takeIf { mergedCacheMain === main && mergedCacheStamp == stamp }
                ?.let { return it }
            val merged = main.toMutableMap()
            loaded.values.forEach { pack ->
                pack.subjects.forEach { (id, groups) -> merged[id] = groups }
            }
            mergedCacheMain = main; mergedCacheStamp = stamp; mergedCache = merged
            return merged
        }
    }

    /** 已载入作者包的全部条目（并入方案库 archive）。 */
    fun loadedEntries(): List<MoonVisualArchive.Entry> {
        val stamp = loadedStamp()
        synchronized(lock) {
            entriesCache?.takeIf { entriesCacheStamp == stamp }?.let { return it }
            val entries = loaded.values.flatMap { it.archive.entries }
                .filter { !BuildConfig.PLAY_BUILD || it.preset.id !in MoonPromptPack.PLAY_HIDDEN_IDS }
            entriesCacheStamp = stamp; entriesCache = entries
            return entries
        }
    }

    /**
     * 开启作者时下载其作者包。已有缓存直接载入不走网络；
     * 失败保留关闭前的状态由调用方提示，可重试。回调主线程，true=已可用。
     */
    fun download(context: Context, code: String, onResult: (Boolean) -> Unit = {}) {
        val app = context.applicationContext
        ensureLoaded(app)
        if (isLoaded(code)) { mainHandler.post { onResult(true) }; return }
        // 已开启但未载入时先试本地缓存（离线也能恢复），坏缓存删掉再联网。
        val cache = cacheFile(app, code)
        if (cache.isFile && cache.length() in 1..MAX_BYTES) {
            val pack = runCatching { parse(cache.readText(Charsets.UTF_8), code) }.getOrNull()
            if (pack != null) {
                synchronized(lock) { loaded[code] = pack; failed.remove(code) }
                mainHandler.post { onResult(true) }
                return
            }
            runCatching { cache.delete() }
        }
        synchronized(lock) {
            if (!downloading.add(code)) {
                // 已在下载：回调仍要通知调用方刷新状态，不静默吞掉。
                mainHandler.post { onResult(false) }
                return
            }
            failed.remove(code)
        }
        Thread {
            val ok = runCatching { fetchBlocking(app, code) }.getOrElse {
                android.util.Log.w("MoonAuthorPacks", "$code download failed: ${it.message}")
                false
            }
            synchronized(lock) {
                downloading.remove(code)
                if (!ok) failed.add(code)
            }
            mainHandler.post { onResult(ok) }
        }.apply { isDaemon = true; name = "moon-author-pack-$code" }.start()
    }

    /**
     * 主包更新检查后跟随：已开启且已下载的作者包带 ETag 查更新，
     * 304 不动，200 原子替换缓存并重载。阻塞调用，须在后台线程。
     */
    fun refreshEnabled(context: Context) {
        val app = context.applicationContext
        ensureLoaded(app)
        catalog().filter { !it.bundled && it.available &&
            MoonRecipeSubjects.isGroupEnabled(it.code) && cacheFile(app, it.code).isFile }
            .forEach { author ->
                runCatching { fetchBlocking(app, author.code) }
                    .onFailure {
                        android.util.Log.w("MoonAuthorPacks",
                            "${author.code} refresh failed: ${it.message}")
                    }
            }
    }

    private fun fetchBlocking(app: Context, code: String): Boolean {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val request = Request.Builder().url(BASE_URL + code.lowercase())
            .header("Accept", "application/json")
            .apply {
                val etag = prefs.getString("etag_$code", null)
                if (isLoaded(code) && !etag.isNullOrBlank()) header("If-None-Match", etag)
            }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 304) return isLoaded(code)
            if (!response.isSuccessful) return false
            val body = response.body ?: return false
            if (body.contentLength() > MAX_BYTES) return false
            val text = body.string()
            if (text.length > MAX_BYTES) return false
            val pack = runCatching { parse(text, code) }.getOrElse {
                android.util.Log.w("MoonAuthorPacks", "$code pack rejected: ${it.message}")
                return false
            }
            val target = cacheFile(app, code)
            val temp = File(app.filesDir, target.name + ".tmp")
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(target)) { temp.delete(); return false }
            prefs.edit()
                .putString("etag_$code", response.header("ETag"))
                .putInt("version_$code", pack.version)
                .apply()
            synchronized(lock) { loaded[code] = pack; failed.remove(code) }
            return true
        }
    }

    /** 解析+校验作者包。任一硬性条件不满足抛异常，整包丢弃不半更新。 */
    private fun parse(text: String, expectCode: String): AuthorPack {
        val root = JSONObject(text)
        require(root.optString("format") == "moon-author-pack/1") { "format invalid" }
        val code = root.optString("code").trim().uppercase()
        require(code == expectCode) { "code mismatch" }
        val version = root.optInt("version", 0)
        require(version > 0) { "version must be positive" }
        val archiveJson = root.optJSONArray("archive") ?: error("missing archive")
        require(archiveJson.length() in 1..MAX_ARCHIVE) { "archive count out of range" }
        val archive = MoonVisualArchive.read(archiveJson.toString())
        require(archive.entries.isNotEmpty()) { "archive empty" }
        val subjects = mutableMapOf<String, List<String>>()
        val subjectsJson = root.optJSONObject("subjects") ?: error("missing subjects")
        val keys = subjectsJson.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val groups = subjectsJson.optJSONArray(id) ?: continue
            val valid = (0 until groups.length())
                .map { groups.optString(it).trim() }
                .filter { it.length in 1..16 && it.none(Char::isISOControl) }
                .distinct().take(8)
            // 每条必须自带双格+本作者代码，否则整包不可信。
            if (id.isNotBlank() && "双格" in valid && code in valid) subjects[id] = valid
        }
        require(archive.entries.all { it.preset.id in subjects }) { "subjects incomplete" }
        return AuthorPack(code, version, subjects, archive)
    }

    /** 已关闭作者是否留有本地缓存（设置页清理入口显隐）。 */
    fun hasDisabledCache(context: Context): Boolean =
        catalog().any { !it.bundled && !MoonRecipeSubjects.isGroupEnabled(it.code) &&
            cacheFile(context, it.code).isFile }

    /** 清理已关闭作者的缓存文件；已开启的不动。返回清理的作者数。 */
    fun clearDisabledCache(context: Context): Int {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var cleared = 0
        catalog().filter { !it.bundled && !MoonRecipeSubjects.isGroupEnabled(it.code) }
            .forEach { author ->
                if (cacheFile(app, author.code).delete()) cleared++
                synchronized(lock) { loaded.remove(author.code); failed.remove(author.code) }
                prefs.edit().remove("etag_${author.code}")
                    .remove("version_${author.code}").apply()
            }
        return cleared
    }
}
