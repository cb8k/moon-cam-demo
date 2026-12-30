package io.github.mooncam.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal data class PresetImportResult(val added: Int, val skipped: Int, val saved: Boolean)

/**
 * 方案包内容。[favorites] 是收藏同步键集合（见 GradePresetStore.favoriteSyncKeys）；
 * null = 包里没有该字段（旧版 blob / 导出文件），与「空集合 = 明确没有收藏」区分，
 * 同步合并时前者不作删除依据。导出文件永不带收藏。
 */
internal data class PresetPackContent(val recipes: List<GradeRecipe>, val favorites: Set<String>?)

internal object PresetPack {
    const val FORMAT = "moon-cam.presets"
    const val MAX_BYTES = 8 * 1024 * 1024
    /** 收藏同步键长度上限（title:标题 或内置/云端 id），写读两侧共用。 */
    const val MAX_FAVORITE_KEY_LENGTH = 256
    private const val MAX_ROWS = 500
    private const val MAX_FAVORITES = 10_000
    private val packKeys = setOf("format", "version", "presets")
    private val rowKeys = setOf("title", "category", "prompt")

    fun read(input: InputStream): List<GradeRecipe> = readContent(input).recipes

    /**
     * [allowEmptyPresets] 仅账号同步用：账号里可以只有收藏、没有自定义方案，
     * 空 presets 是合法 blob；导入文件仍要求 1–500 套。
     */
    fun readContent(input: InputStream, allowEmptyPresets: Boolean = false): PresetPackContent {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            require(bytes.size() + read <= MAX_BYTES) { "方案包不能超过 8 MB" }
            bytes.write(buffer, 0, read)
        }
        val utf8 = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val document = utf8.decode(ByteBuffer.wrap(bytes.toByteArray())).toString().removePrefix("\uFEFF").trim()
        guardStructure(document)
        // JSONObject accepts trailing bytes; explicitly require one complete top-level document.
        val tokenizer = org.json.JSONTokener(document)
        val root = tokenizer.nextValue() as? JSONObject ?: error("方案包须为 JSON 对象")
        require(tokenizer.nextClean() == '\u0000') { "方案包有多余内容" }
        val keys = root.keys().asSequence().toSet()
        require(keys == packKeys || keys == packKeys + "favorites") { "不支持的方案包格式或版本" }
        require(root.opt("format") == FORMAT && root.opt("version") == 1) { "不支持的方案包格式或版本" }
        val rows = root.optJSONArray("presets") ?: error("缺少方案列表")
        require(rows.length() in (if (allowEmptyPresets) 0 else 1)..MAX_ROWS) { "每包需要 1–500 套方案" }
        val favorites = if ("favorites" !in keys) null else {
            val array = root.optJSONArray("favorites") ?: error("收藏列表格式不正确")
            require(array.length() <= MAX_FAVORITES) { "收藏数量过多" }
            (0 until array.length()).mapTo(linkedSetOf()) { i ->
                val key = array.opt(i) as? String ?: error("收藏列表格式不正确")
                require(key.isNotBlank() && key.length <= MAX_FAVORITE_KEY_LENGTH &&
                    key.none(Char::isISOControl)) { "收藏列表格式不正确" }
                key
            }
        }
        val recipes = List(rows.length()) { i ->
            val row = rows.optJSONObject(i) ?: error("第 ${i + 1} 套格式不正确")
            require(row.keys().asSequence().toSet() == rowKeys) { "第 ${i + 1} 套包含未知或缺失字段" }
            val title = (row.opt("title") as? String).orEmpty().trim()
            val prompt = (row.opt("prompt") as? String).orEmpty().trim()
            val category = (row.opt("category") as? String)?.let(PresetCategory::byId)
                ?: error("第 ${i + 1} 套分类无效")
            require(title.length in 1..32 && title.none(Char::isISOControl) &&
                prompt.length in 1..12000 && prompt.none { it.isISOControl() && it !in "\n\r\t" }) {
                "第 ${i + 1} 套名称或提示词长度、字符不合规"
            }
            GradeRecipe(title, prompt, category.creative, category)
        }
        return PresetPackContent(recipes, favorites)
    }

    // Bound nesting before handing the file to the recursive Android JSON parser.
    private fun guardStructure(document: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (ch in document) {
            require(ch != '\u0000') { "不支持的 JSON 字符" }
            if (quoted) {
                require(ch >= ' ') { "JSON 字符串中包含未转义字符" }
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '{', '[' -> {
                    depth++
                    require(depth <= 3) { "方案包结构嵌套过深" }
                }
                '}', ']' -> {
                    depth--
                    require(depth >= 0) { "方案包结构不正确" }
                }
                '\'', '/', '#' -> error("方案包必须使用标准 JSON")
            }
        }
        require(!quoted && depth == 0) { "方案包结构不完整" }
    }

    fun plan(recipes: List<GradeRecipe>, existing: List<GradePreset>, slots: Int): Pair<List<GradeRecipe>, Int> {
        val names = existing.mapTo(hashSetOf()) { it.recipe.title.trim().lowercase(Locale.ROOT) }
        val prompts = existing.mapTo(hashSetOf()) { it.recipe.direction.trim() }
        val newRecipes = recipes.filter {
            val name = it.title.trim().lowercase(Locale.ROOT)
            val prompt = it.direction.trim()
            if (name in names || prompt in prompts) false else {
                names.add(name)
                prompts.add(prompt)
                true
            }
        }.take(slots.coerceAtLeast(0))
        return newRecipes to recipes.size - newRecipes.size
    }

    /**
     * [favorites] 非 null 时写入收藏同步键（账号同步用，空集合也写，
     * 让取消收藏能传播且与旧 blob 的「无此字段」区分）；null 不写该字段，
     * 导出文件走这条，永不带收藏。
     */
    fun write(recipes: List<GradeRecipe>, favorites: Set<String>? = null): String = JSONObject()
        .put("format", FORMAT)
        .put("version", 1)
        .put("presets", JSONArray().apply {
            for (recipe in recipes) put(JSONObject().put("title", recipe.title)
                .put("category", recipe.category.id).put("prompt", recipe.direction))
        })
        .apply { if (favorites != null) put("favorites", JSONArray(favorites.sorted())) }
        .toString(2)
}
