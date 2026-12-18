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
 * 云端构图导演线包：GET https://moon.oblivia.cc/v1/director-guides，公开只读，
 * 不带账号 token（开源版同样直连）。改线只改服务器 director-guides.json 并
 * version+1，用户启动/手动刷新即更新，不用发版。
 *
 * 包格式：{version, updated_at, guides:{模板id:[{closed,points:[[x,y],…]}]}}
 * 本地缓存 filesDir/director-guides.json + prefs 存 etag/version。离线/失败用
 * 缓存，无缓存用内置坐标（MoonDirectorPracticalGuides）。校验不过整包丢弃。
 */
internal object MoonDirectorGuidePack {
    private const val URL = "https://moon.oblivia.cc/v1/director-guides"
    private const val PREFS = "moon_director_guides"
    private const val KEY_ETAG = "etag"
    private const val KEY_VERSION = "version"
    private const val CACHE_FILE = "director-guides.json"
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_TEMPLATES = 200
    private const val MAX_STROKES = 64
    private const val MAX_POINTS = 16
    private val ID_RE = Regex("[A-Za-z0-9_-]{1,64}")
    // 低于此版本的缓存/云端包整包丢弃，回退内置线（1.5.1 内置为 v4 贴合线，旧 v3 缓存不能覆盖）。
    private const val MIN_VERSION = 4

    internal class Pack(val version: Int, val guides: Map<String, List<DirectorStroke>>)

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
                android.util.Log.e("MoonDirectorGuides", "Cached guide pack unreadable", it)
                null
            }
        }
    }

    /** 云端线（无缓存为 null，调用方回退内置）。 */
    fun guidesOrNull(): Map<String, List<DirectorStroke>>? = cached?.guides

    fun fetch(context: Context, onResult: (FetchResult) -> Unit = {}) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            pendingCallbacks += onResult
            if (fetching) return
            fetching = true
        }
        Thread {
            val result = runCatching { fetchBlocking(app) }.getOrElse {
                android.util.Log.w("MoonDirectorGuides", "Guide pack fetch failed: ${it.message}")
                FetchResult.Failed
            }
            val callbacks = synchronized(lock) {
                fetching = false
                pendingCallbacks.toList().also { pendingCallbacks.clear() }
            }
            mainHandler.post { callbacks.forEach { runCatching { it(result) } } }
        }.apply { isDaemon = true; name = "moon-director-guides" }.start()
    }

    private fun fetchBlocking(app: Context): FetchResult {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = cached
        val request = Request.Builder().url(URL)
            .header("Accept", "application/json")
            .apply {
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
            val pack = runCatching { parse(text) }.getOrElse {
                android.util.Log.w("MoonDirectorGuides", "Guide pack rejected: ${it.message}")
                return FetchResult.Failed
            }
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

    /** 解析+校验。任一硬性条件不满足抛异常，调用方整包丢弃用内置。 */
    internal fun parse(text: String): Pack {
        val root = JSONObject(text)
        val version = root.optInt("version", 0)
        require(version >= MIN_VERSION) { "version $version below minimum $MIN_VERSION" }
        val guidesJson = root.optJSONObject("guides") ?: error("missing guides")
        require(guidesJson.length() in 1..MAX_TEMPLATES) { "guides count out of range" }
        val guides = mutableMapOf<String, List<DirectorStroke>>()
        val keys = guidesJson.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            require(ID_RE.matches(id)) { "guide id invalid: $id" }
            val strokesJson = guidesJson.optJSONArray(id) ?: error("guides.$id not an array")
            require(strokesJson.length() in 1..MAX_STROKES) { "guides.$id stroke count" }
            guides[id] = buildList {
                for (i in 0 until strokesJson.length()) {
                    val stroke = strokesJson.optJSONObject(i) ?: error("stroke not an object")
                    val pointsJson = stroke.optJSONArray("points") ?: error("missing points")
                    require(pointsJson.length() in 2..MAX_POINTS) { "point count" }
                    val points = buildList {
                        for (j in 0 until pointsJson.length()) {
                            val pair = pointsJson.optJSONArray(j) ?: error("point not a pair")
                            require(pair.length() == 2) { "point must be [x,y]" }
                            val x = pair.optDouble(0, Double.NaN)
                            val y = pair.optDouble(1, Double.NaN)
                            require(x.isFinite() && y.isFinite() &&
                                x in -0.2..1.2 && y in -0.2..1.2) { "coordinate out of range" }
                            add(DirectorPoint(x.toFloat(), y.toFloat()))
                        }
                    }
                    add(DirectorStroke(points, closed = stroke.optBoolean("closed", false)))
                }
            }
        }
        require(guides.isNotEmpty()) { "guides empty" }
        return Pack(version, guides)
    }
}
