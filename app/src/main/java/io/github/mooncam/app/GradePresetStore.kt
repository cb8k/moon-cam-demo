package io.github.mooncam.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class GradePreset(val id: String, val recipe: GradeRecipe, val custom: Boolean = false, val imported: Boolean = false)

class GradePresetStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = context.getSharedPreferences(MoonUpgradeCompat.GRADE_PREFS, Context.MODE_PRIVATE)

    init {
        // 云端提示词包单例缓存：建 store 时把磁盘缓存载入，之后每次现取，
        // 刷新成功后所有 store 实例立刻看到新包，不用重建。
        MoonPromptPack.ensureLoaded(appContext)
        MoonAuthorPacks.ensureLoaded(appContext)
    }

    private val bundledArchive by lazy {
        runCatching { appContext.assets.open("moon_visual_archive.json").bufferedReader().use { MoonVisualArchive.read(it.readText()) } }
            .getOrElse { android.util.Log.e("MoonArchive", "Bundled recipe catalog could not be read", it); MoonVisualArchive.empty }
    }

    // 性能（2026-12-24）：archive/builtIns 此前每次访问都重建 800 条的
    // associateBy/groupBy 映射，列表逐行 coverId() 都会触发。按
    // (云端包实例, 作者条目数+首尾 id) 缓存，包刷新/作者开关变化自动失效。
    private var archiveCacheKey: String? = null
    private var archiveCache: MoonVisualArchive? = null
    private var builtInsCacheKey: String? = null
    private var builtInsCache: List<GradePreset>? = null
    private var allCacheKey: String? = null
    private var allCache: List<GradePreset>? = null

    // 卡顿专项（1.5.26）：缓存键用作者包指纹，不再为算键 flatMap 全部条目。
    private fun cacheKey(): String {
        val pack = MoonPromptPack.current(appContext)
        val packKey = pack?.let { "${it.version}:${System.identityHashCode(it)}" } ?: "bundled"
        return "$packKey|${MoonAuthorPacks.loadedStamp()}"
    }

    /** 云端包优先，无包回退内置资产。 */
    internal val archive: MoonVisualArchive
        get() {
            val key = cacheKey()
            archiveCache?.takeIf { archiveCacheKey == key }?.let { return it }
            val merged = MoonVisualArchive.merged(
                MoonPromptPack.current(appContext)?.archive ?: bundledArchive,
                MoonAuthorPacks.loadedEntries())
            archiveCacheKey = key; archiveCache = merged
            return merged
        }

    private val builtIns: List<GradePreset>
        get() {
            val key = cacheKey()
            builtInsCache?.takeIf { builtInsCacheKey == key }?.let { return it }
            val built = buildBuiltIns()
            builtInsCacheKey = key; builtInsCache = built
            return built
        }

    private fun buildBuiltIns(): List<GradePreset> {
            val pack = MoonPromptPack.current(appContext)
            if (pack == null) {
                val bundledIds = bundledArchive.entries.mapTo(hashSetOf()) { it.preset.id }
                return BUILT_INS + bundledArchive.entries.map { it.preset } +
                    MoonAuthorPacks.loadedEntries().map { it.preset }
                        .filter { it.id !in bundledIds }
            }
            // 云端 presets 整体替换内置；只兜底补回功能性的基础五套
            // （跟随相机影调等被 selected()/resolve() 依赖），云端没带也不消失。
            val cloudIds = pack.presets.mapTo(hashSetOf()) { it.id }
            val base = BUILT_INS.take(BASE_COUNT).filter { it.id !in cloudIds }
            val mainIds = (base + pack.presets + pack.archive.entries.map { it.preset })
                .mapTo(hashSetOf()) { it.id }
            return base + pack.presets + pack.archive.entries.map { it.preset } +
                MoonAuthorPacks.loadedEntries().map { it.preset }
                    .filter { it.id !in mainIds }
        }

    fun all(): List<GradePreset> {
        // 1.5.21: all() 被每次点击/选中/标签刷新反复调用，800 条合并+
        // 自定义 JSON 解析全在主线程。按包版本+自定义原文缓存，变更自动失效。
        val key = cacheKey() + "|" +
            (preferences.getString("presets", "[]") ?: "[]").hashCode()
        allCache?.takeIf { allCacheKey == key }?.let { return it }
        val result = computeAll()
        allCacheKey = key; allCache = result
        return result
    }

    private fun computeAll(): List<GradePreset> {
        val custom = customPresets()
        if (custom.isEmpty()) return builtIns
        // Update only exact earlier imports; retain their IDs and never overwrite a user's saved text.
        val owners = custom.mapNotNull { preset ->
            try { archive.find(preset)?.let { preset.id to it } } catch (t: Throwable) { null }
        }.toMap()
        val represented = owners.values.mapTo(hashSetOf()) { it.preset.id }
        val customTitles = custom.mapTo(hashSetOf()) { it.recipe.title.trim().lowercase(java.util.Locale.ROOT) }
        val bundled = builtIns.filterNot { preset ->
            preset.id in represented || (archive.find(preset.id) == null &&
                preset.recipe.title.trim().lowercase(java.util.Locale.ROOT) in customTitles)
        }
        return bundled + custom.map { preset ->
            val canonical = owners[preset.id]?.preset ?: return@map preset
            preset.copy(recipe = canonical.recipe)
        }
    }

    fun selected(): GradePreset {
        val id = preferences.getString("selected", DEFAULT_ID)
        return all().firstOrNull { it.id == id } ?: BUILT_INS.first()
    }

    fun select(id: String): Boolean {
        if (all().none { it.id == id }) return false
        val recent = nextRecents(id)
        return preferences.edit().putString("selected", id).putString("recent_ids", JSONArray(recent).toString()).commit()
    }

    fun noteUsed(id: String): Boolean {
        val preset = all().firstOrNull { it.id == id } ?: return false
        val saved = preferences.edit().putString("recent_ids", JSONArray(nextRecents(id)).toString()).commit()
        // 匿名方案用量计数（默认开、可关；自定义只记 custom，不报本地 id）。
        if (saved) MoonTelemetry.notePresetUse(appContext, preset)
        return saved
    }

    private fun nextRecents(id: String) = (listOf(id) + recentIds()).distinct().take(5)

    fun recentIds(): List<String> = runCatching {
        val values = JSONArray(preferences.getString("recent_ids", "[]") ?: "[]")
        (0 until values.length()).map(values::optString)
    }.getOrDefault(emptyList())

    fun favoriteIds(): Set<String> = preferences.getStringSet("favorite_ids", emptySet()).orEmpty().toSet()

    /** 用户收藏变更：落盘后触发账号同步（未登录时 scheduleSync 自行忽略）。 */
    fun setFavorites(ids: Set<String>): Boolean =
        preferences.edit().putStringSet("favorite_ids", ids.toSet()).commit()

    fun save(id: String?, title: String, direction: String, creative: Boolean): GradePreset? =
        save(id, title, direction, PresetCategory.read("", creative))

    fun save(id: String?, title: String, direction: String, category: PresetCategory, markImported: Boolean = false): GradePreset? {
        val list = customPresets().toMutableList()
        val cleanTitle = title.trim()
        val cleanDirection = direction.trim()
        if (cleanTitle.length !in 1..32 || cleanDirection.length !in 1..6000 ||
            cleanTitle.any(Char::isISOControl) || cleanDirection.any { it.isISOControl() && it !in "\n\r\t" }) return null
        if (all().any { it.id != id && it.recipe.title.equals(cleanTitle, ignoreCase = true) }) return null
        if (id == null && list.size >= MAX_CUSTOM) return null
        val index = list.indexOfFirst { it.id == id }
        if (id != null && index < 0) return null
        val preset = GradePreset(id ?: UUID.randomUUID().toString(), GradeRecipe(cleanTitle, cleanDirection, category.creative, category),
            custom = true, imported = markImported || list.getOrNull(index)?.imported == true)
        if (index < 0) list.add(preset) else list[index] = preset
        return preset.takeIf { preferences.edit().putString("presets", encode(list)).commit() }
    }

    fun delete(id: String): Boolean {
        val list = customPresets()
        if (list.none { it.id == id }) return false
        val selected = preferences.getString("selected", DEFAULT_ID)
        return preferences.edit()
            .putString("presets", encode(list.filterNot { it.id == id }))
            .putString("selected", if (id == selected) DEFAULT_ID else selected)
            .commit()
    }

    internal fun importRecipes(recipes: List<GradeRecipe>): PresetImportResult {
        val custom = customPresets().toMutableList()
        val (addition, skipped) = PresetPack.plan(recipes, all(), MAX_CUSTOM - custom.size)
        if (addition.isEmpty()) return PresetImportResult(0, skipped, true)
        addition.mapTo(custom) { GradePreset(UUID.randomUUID().toString(), it, custom = true, imported = true) }
        val saved = preferences.edit().putString("presets", encode(custom)).commit()
        return PresetImportResult(if (saved) addition.size else 0, skipped, saved)
    }

    internal fun previewImport(recipes: List<GradeRecipe>): Pair<List<GradeRecipe>, Int> {
        val existing = all()
        return PresetPack.plan(recipes, existing, MAX_CUSTOM - existing.count { it.custom })
    }

    internal fun exportPack(): String = PresetPack.write(customPresets().map { it.recipe })

    private fun customPresets(): List<GradePreset> = try {
        val data = JSONArray(preferences.getString("presets", "[]") ?: "[]")
        val seenIds = hashSetOf<String>()
        // 逐项隔离+去重+限量：旧版导入的坏条目只跳过它自己，
        // 重复 id、超量、控制字符都不能拖垮方案库「我的提示词」。
        (0 until minOf(data.length(), MAX_CUSTOM * 2)).mapNotNull { i ->
            try {
                val entry = data.optJSONObject(i) ?: return@mapNotNull null
                val id = entry.optString("id").trim()
                val title = entry.optString("title").filterNot(Char::isISOControl).trim()
                val direction = entry.optString("direction")
                    .filter { !it.isISOControl() || it in "\n\r\t" }.trim()
                if (id.isBlank() || id.length > 128 || !seenIds.add(id) ||
                    title.length !in 1..32 || direction.length !in 1..6000) null
                else {
                    val creative = entry.optBoolean("creative")
                    GradePreset(id, GradeRecipe(title, direction, creative,
                        PresetCategory.read(entry.optString("category"), creative)), true, entry.optBoolean("imported"))
                }
            } catch (t: Throwable) { null }
        }.take(MAX_CUSTOM)
    } catch (t: Throwable) { emptyList() }

    private fun encode(list: List<GradePreset>): String = JSONArray().apply {
        list.forEach { preset ->
            put(JSONObject().put("id", preset.id).put("title", preset.recipe.title)
                .put("direction", preset.recipe.direction).put("creative", preset.recipe.creative)
                .put("category", preset.recipe.category.id).put("imported", preset.imported))
        }
    }.toString()

    companion object {
        const val DEFAULT_ID = "camera_look"
        const val MAX_CUSTOM = 500
        /** BUILT_INS 头部的基础五套（功能性，不随云端包增删）。 */
        private const val BASE_COUNT = 5
        val BUILT_INS = listOf(
            GradePreset(DEFAULT_ID, GradeRecipe("跟随相机影调", "跟随取景页的彩色、黑白或人像。", false)),
            GradePreset("natural", GradeRecipe("自然还原", "校正白平衡和轻微偏色，尽量贴近现场。柔和高光，保留阴影与肤色。", false)),
            GradePreset("film", GradeRecipe("清透日系胶片", "明快但不过曝，柔化高光，轻抬黑位，控制绿色与青色饱和度，暖肤色不偏橙。", false)),
            GradePreset("stage", GradeRecipe("夜场舞台", "保留现场舞台光颜色，保护亮灯和 LED 高光，增加中间调层次，肤色不染成大块紫或红。", false)),
            GradePreset("mono", GradeRecipe("高反差黑白", "中性黑白，以曲线增加黑白反差，保留头发、黑衣和墙面的暗部层次。", false))
        ) + ImportedCreativePresets.all + MoonPresetCatalog.all

        fun cameraRecipe(look: PhotoLook): GradeRecipe = when (look) {
            PhotoLook.COLOR -> GradeRecipe.COLOR
            PhotoLook.BLACK_AND_WHITE -> GradeRecipe.MONO
            PhotoLook.PORTRAIT -> GradeRecipe.PORTRAIT
        }

        fun resolve(preset: GradePreset, look: PhotoLook) =
            if (preset.id == DEFAULT_ID) cameraRecipe(look) else preset.recipe
    }
}
