package io.github.mooncam.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class GradePreset(val id: String, val recipe: GradeRecipe, val custom: Boolean = false, val imported: Boolean = false,
    val englishTitle: String = "", val coverUrl: String = "",
    // Localized display copy from the cloud pack (2026-12-29): fr/ja titles
    // and one-line descriptions in zh/en/fr/ja. Generation always uses
    // recipe.direction (original prompt), never these.
    val titleFr: String = "", val titleJa: String = "",
    val descZh: String = "", val descEn: String = "", val descFr: String = "", val descJa: String = "",
    // Multilingual design covers (2026-12-30): coverUrl is the zh cover;
    // en/fr/ja variants from the cloud pack, missing -> zh fallback.
    val coverEn: String = "", val coverFr: String = "", val coverJa: String = "") {
    fun localizedCoverUrl(context: android.content.Context): String =
        when (MoonI18n.lang(context)) {
            "en" -> coverEn; "fr" -> coverFr; "ja" -> coverJa; else -> coverUrl
        }.ifBlank { coverUrl }
}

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
                return bundledArchive.entries.map { it.preset } +
                    MoonAuthorPacks.loadedEntries().map { it.preset }
                        .filter { it.id !in bundledIds }
            }
            // 1.5.35 Otto: 基础五套自生成全删，App 只留爬取+作者提示词。
            val mainIds = (pack.presets + pack.archive.entries.map { it.preset })
                .mapTo(hashSetOf()) { it.id }
            return pack.presets + pack.archive.entries.map { it.preset } +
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

    /**
     * 真正选过的默认方案；没选过/已删/已下架时返回 null（QA UI-05）。
     * 基础五套删除后 DEFAULT_ID 不在库里，绝不拿包内第一条冒充当前默认。
     */
    fun selectedOrNull(): GradePreset? {
        val id = preferences.getString("selected", null) ?: return null
        if (id == DEFAULT_ID) return null
        return all().firstOrNull { it.id == id }
    }

    /**
     * 兼容旧调用点的非空版本：无默认时返回 id=DEFAULT_ID 的合成条目，
     * 标题明说未选，resolve() 把它映射回跟随相机影调，不冒充任何库内方案。
     */
    fun selected(): GradePreset = selectedOrNull()
        ?: GradePreset(DEFAULT_ID, GradeRecipe("未选默认方案", cameraRecipe(PhotoLook.COLOR).direction, false))

    fun select(id: String): Boolean {
        if (all().none { it.id == id }) return false
        val recent = nextRecents(id)
        preferences.edit().putString("selected", id).putString("recent_ids", JSONArray(recent).toString()).apply(); return true
    }

    fun noteUsed(id: String): Boolean {
        val preset = all().firstOrNull { it.id == id } ?: return false
        preferences.edit().putString("recent_ids", JSONArray(nextRecents(id)).toString()).apply(); val saved = true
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
    fun setFavorites(ids: Set<String>): Boolean {
        val saved = replaceFavoritesFromSync(ids)
        if (saved) MoonPromptSync.scheduleSync(appContext)
        return saved
    }

    /** 同步合并结果写回收藏：不触发再次同步，防回路。 */
    internal fun replaceFavoritesFromSync(ids: Set<String>): Boolean =
        preferences.edit().putStringSet("favorite_ids", ids.toSet()).apply().let { true }

    /**
     * 本机收藏 → 同步键。自定义方案 id 是本地 UUID、跨设备/重装不稳定，
     * 用 title:小写标题作键（与方案同步同以标题为身份）；内置/云端 id 稳定，原样。
     * 已删自定义方案留下的孤儿 UUID、超长坏 id 不上账号，避免垃圾键被基线锁死；
     * 当前包里不存在的非 UUID id（云端包暂时下架等）保留原样，不误删其他设备收藏。
     */
    internal fun favoriteSyncKeys(): Set<String> {
        val customById = customPresets().associateBy { it.id }
        return favoriteIds().mapNotNull { id ->
            val custom = customById[id]
            when {
                custom != null -> FAVORITE_TITLE_PREFIX +
                    custom.recipe.title.trim().lowercase(java.util.Locale.ROOT)
                id.length > PresetPack.MAX_FAVORITE_KEY_LENGTH || ORPHAN_UUID.matches(id) -> null
                else -> id
            }
        }.toSet()
    }

    /**
     * 同步键 → 本机收藏 id 并写回。须在 replaceCustomRecipes 之后调用，
     * title:键按当前自定义方案解析回本地 id；解析不到的（方案已被合并删除等
     * 悬空收藏）丢弃，其余键（内置/云端 id）原样保留。
     */
    internal fun applyFavoriteSyncKeys(keys: Set<String>): Boolean {
        val customByTitle = customPresets()
            .associateBy { it.recipe.title.trim().lowercase(java.util.Locale.ROOT) }
        val ids = keys.mapNotNull { key ->
            if (key.startsWith(FAVORITE_TITLE_PREFIX)) {
                val title = key.removePrefix(FAVORITE_TITLE_PREFIX)
                    .trim().lowercase(java.util.Locale.ROOT)
                customByTitle[title]?.id
            } else key
        }.toSet()
        return replaceFavoritesFromSync(ids)
    }

    fun save(id: String?, title: String, direction: String, creative: Boolean): GradePreset? =
        save(id, title, direction, PresetCategory.read("", creative))

    fun save(id: String?, title: String, direction: String, category: PresetCategory, markImported: Boolean = false): GradePreset? {
        val list = customPresets().toMutableList()
        val cleanTitle = title.trim()
        val cleanDirection = direction.trim()
        if (cleanTitle.length !in 1..32 || cleanDirection.length !in 1..12000 ||
            cleanTitle.any(Char::isISOControl) || cleanDirection.any { it.isISOControl() && it !in "\n\r\t" }) return null
        if (all().any { it.id != id && it.recipe.title.equals(cleanTitle, ignoreCase = true) }) return null
        if (id == null && list.size >= MAX_CUSTOM) return null
        val index = list.indexOfFirst { it.id == id }
        if (id != null && index < 0) return null
        val preset = GradePreset(id ?: UUID.randomUUID().toString(), GradeRecipe(cleanTitle, cleanDirection, category.creative, category),
            custom = true, imported = markImported || list.getOrNull(index)?.imported == true)
        // 编辑过的条目挪到队尾：browseRecipes 对 personal 反转，
        // 刚改完的排最前，用户回去一眼能找到（QA UI-12）。
        if (index < 0) list.add(preset) else { list.removeAt(index); list.add(preset) }
        val saved = preset.takeIf { preferences.edit().putString("presets", encode(list)).commit() }
        if (saved != null) MoonPromptSync.scheduleSync(appContext)
        return saved
    }

    fun delete(id: String): Boolean {
        val list = customPresets()
        if (list.none { it.id == id }) return false
        val selected = preferences.getString("selected", null)
        val editor = preferences.edit()
            .putString("presets", encode(list.filterNot { it.id == id }))
            // 删掉当前默认就回到未选，不写 DEFAULT_ID 残留、不冒充第一条。
            .apply { if (id == selected) remove("selected") }
            // 同步清收藏/最近里的孤儿 id，收藏页不再误报「还没有收藏」。
            .putStringSet("favorite_ids", favoriteIds() - id)
            .putString("recent_ids", JSONArray(recentIds() - id).toString())
        val deleted = editor.commit()
        if (deleted) MoonPromptSync.scheduleSync(appContext)
        return deleted
    }

    internal fun importRecipes(recipes: List<GradeRecipe>): PresetImportResult {
        val custom = customPresets().toMutableList()
        val (addition, skipped) = PresetPack.plan(recipes, all(), MAX_CUSTOM - custom.size)
        if (addition.isEmpty()) return PresetImportResult(0, skipped, true)
        addition.mapTo(custom) { GradePreset(UUID.randomUUID().toString(), it, custom = true, imported = true) }
        val saved = preferences.edit().putString("presets", encode(custom)).commit()
        if (saved) MoonPromptSync.scheduleSync(appContext)
        return PresetImportResult(if (saved) addition.size else 0, skipped, saved)
    }

    internal fun previewImport(recipes: List<GradeRecipe>): Pair<List<GradeRecipe>, Int> {
        val existing = all()
        return PresetPack.plan(recipes, existing, MAX_CUSTOM - existing.count { it.custom })
    }

    internal fun exportPack(): String = PresetPack.write(customPresets().map { it.recipe })

    /** 自动同步用：本机自定义方案列表。 */
    internal fun customRecipes(): List<GradeRecipe> = customPresets().map { it.recipe }

    /**
     * 自动同步用：以合并结果整体替换本机自定义方案。
     * 同名保留原 id 与 imported 标记；不触发再次同步（防回路）。
     */
    internal fun replaceCustomRecipes(recipes: List<GradeRecipe>): Boolean {
        val existing = customPresets().associateBy { it.recipe.title.trim().lowercase(java.util.Locale.ROOT) }
        val list = recipes.take(MAX_CUSTOM).map { recipe ->
            val old = existing[recipe.title.trim().lowercase(java.util.Locale.ROOT)]
            GradePreset(old?.id ?: UUID.randomUUID().toString(), recipe,
                custom = true, imported = old?.imported ?: true)
        }
        val selected = preferences.getString("selected", null)
        val editor = preferences.edit().putString("presets", encode(list))
        if (selected != null && list.none { it.id == selected } &&
            all().none { it.id == selected }) {
            editor.remove("selected")
        }
        return editor.commit()
    }

    private fun customPresets(): List<GradePreset> = try {
        val data = JSONArray(preferences.getString("presets", "[]") ?: "[]")
        val seenIds = hashSetOf<String>()
        // 逐项隔离+去重+限量：旧版导入/同步写回的坏条目只跳过它自己，
        // 重复 id、超量、控制字符都不能拖垮方案库「我的提示词」。
        (0 until minOf(data.length(), MAX_CUSTOM * 2)).mapNotNull { i ->
            try {
                val entry = data.optJSONObject(i) ?: return@mapNotNull null
                val id = entry.optString("id").trim()
                val title = entry.optString("title").filterNot(Char::isISOControl).trim()
                val direction = entry.optString("direction")
                    .filter { !it.isISOControl() || it in "\n\r\t" }.trim()
                if (id.isBlank() || id.length > 128 || !seenIds.add(id) ||
                    title.length !in 1..32 || direction.length !in 1..12000) null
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
        /** 自定义方案收藏的同步键前缀，后接小写标题。 */
        private const val FAVORITE_TITLE_PREFIX = "title:"
        /** 自定义方案 id 的 UUID 形状；不在当前自定义列表里的即已删方案的孤儿收藏。 */
        private val ORPHAN_UUID =
            Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        val BUILT_INS: List<GradePreset> = emptyList()
        // 1.5.33: BUILT_INS 只留基础五套功能性方案。自生成目录
        // (MoonPresetCatalog/ImportedCreativePresets)已删除，离线回退走
        // assets/prompt-pack.json 内置 v15 包，不再回退自生成条目。

        fun cameraRecipe(look: PhotoLook): GradeRecipe = when (look) {
            PhotoLook.COLOR -> GradeRecipe.COLOR
            PhotoLook.BLACK_AND_WHITE -> GradeRecipe.MONO
            PhotoLook.PORTRAIT -> GradeRecipe.PORTRAIT
        }

        fun resolve(preset: GradePreset, look: PhotoLook) =
            if (preset.id == DEFAULT_ID) cameraRecipe(look) else preset.recipe
    }
}
