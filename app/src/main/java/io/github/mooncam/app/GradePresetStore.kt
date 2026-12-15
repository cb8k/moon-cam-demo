package io.github.mooncam.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class GradePreset(val id: String, val recipe: GradeRecipe, val custom: Boolean = false, val imported: Boolean = false)

class GradePresetStore(context: Context) {
    private val preferences = context.getSharedPreferences(MoonUpgradeCompat.GRADE_PREFS, Context.MODE_PRIVATE)

    internal val archive by lazy {
        runCatching { context.assets.open("moon_visual_archive.json").bufferedReader().use { MoonVisualArchive.read(it.readText()) } }
            .getOrElse { android.util.Log.e("MoonArchive", "Bundled recipe catalog could not be read", it); MoonVisualArchive.empty }
    }
    private val builtIns by lazy { BUILT_INS + archive.entries.map { it.preset } }

    fun all(): List<GradePreset> {
        val custom = customPresets()
        if (custom.isEmpty()) return builtIns
        // Update only exact earlier imports; retain their IDs and never overwrite a user's saved text.
        val owners = custom.mapNotNull { preset -> archive.find(preset)?.let { preset.id to it } }.toMap()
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
        if (all().none { it.id == id }) return false
        return preferences.edit().putString("recent_ids", JSONArray(nextRecents(id)).toString()).commit()
    }

    private fun nextRecents(id: String) = (listOf(id) + recentIds()).distinct().take(5)

    fun recentIds(): List<String> = runCatching {
        val values = JSONArray(preferences.getString("recent_ids", "[]") ?: "[]")
        (0 until values.length()).map(values::optString)
    }.getOrDefault(emptyList())

    fun favoriteIds(): Set<String> = preferences.getStringSet("favorite_ids", emptySet()).orEmpty().toSet()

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

    private fun customPresets(): List<GradePreset> = runCatching {
        val data = JSONArray(preferences.getString("presets", "[]") ?: "[]")
        (0 until data.length()).mapNotNull { i ->
            val entry = data.optJSONObject(i) ?: return@mapNotNull null
            val id = entry.optString("id")
            val title = entry.optString("title")
            val direction = entry.optString("direction")
            if (id.isBlank() || title.length !in 1..32 || direction.length !in 1..6000) null
            else {
                val creative = entry.optBoolean("creative")
                GradePreset(id, GradeRecipe(title, direction, creative,
                    PresetCategory.read(entry.optString("category"), creative)), true, entry.optBoolean("imported"))
            }
        }
    }.getOrDefault(emptyList())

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
