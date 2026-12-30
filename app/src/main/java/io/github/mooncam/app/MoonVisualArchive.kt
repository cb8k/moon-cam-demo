package io.github.mooncam.app

import org.json.JSONArray
import java.util.Locale
import java.security.MessageDigest

internal class MoonVisualArchive private constructor(val entries: List<Entry>) {
    data class Entry(val preset: GradePreset, val volume: String, val section: String, val aliases: String, val previousPromptSha256: String,
        val legacyPromptSha256: Set<String> = emptySet(), val hasCurrentBundledCover: Boolean = true,
        val englishTitle: String = "", val coverUrl: String = "",
        val coverEn: String = "", val coverFr: String = "", val coverJa: String = "") {
        fun localizedCoverUrl(context: android.content.Context): String =
            when (MoonI18n.lang(context)) {
                "en" -> coverEn; "fr" -> coverFr; "ja" -> coverJa; else -> coverUrl
            }.ifBlank { coverUrl }
    }
    private val metadata = entries.associateBy { it.preset.id }
    private val legacyByTitle = entries.groupBy { it.preset.recipe.title.trim().lowercase(Locale.ROOT) }
    fun find(id: String) = metadata[id]
    fun find(preset: GradePreset): Entry? {
        find(preset.id)?.let { return it }
        if (!preset.custom) return null
        val sameTitle = legacyByTitle[preset.recipe.title.trim().lowercase(Locale.ROOT)] ?: return null
        val direction = preset.recipe.direction.trim()
        if (sameTitle.any { it.preset.recipe.direction == direction }) {
            return sameTitle.first { it.preset.recipe.direction == direction }
        }
        val fingerprint = if (sameTitle.any { it.previousPromptSha256.isNotEmpty() || it.legacyPromptSha256.isNotEmpty() })
            MessageDigest.getInstance("SHA-256").digest(direction.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) } else return null
        return sameTitle.firstOrNull { it.previousPromptSha256 == fingerprint || fingerprint in it.legacyPromptSha256 }
    }
    // Retire discovery only. Exact IDs, metadata, legacy imports and historical results
    // still resolve through find()/entries. Explicit user imports remain the user's own list.
    fun isDiscoveryCandidate(preset: GradePreset) =
        preset.custom || preset.id !in retiredFromDiscovery

    fun canBrowse(preset: GradePreset, tab: String, favorites: Set<String>, query: String = ""): Boolean {
        if (tab == "收藏" && preset.id in favorites) return true
        if (!isDiscoveryCandidate(preset)) return false
        // Retain every recipe's ID, direction, and history. Suppress these sibling variants
        // from unsearched discovery only; explicit search can still find either version.
        return preset.custom || preset.id !in variantsOutsideDefault || query.isNotBlank()
    }

    fun subsections(volume: String) = entries.filter {
        it.volume == volume && isDiscoveryCandidate(it.preset)
    }.map { it.section }.distinct()

    fun matches(preset: GradePreset, tab: String, section: String, query: String, favorites: Set<String>): Boolean {
        if (!canBrowse(preset, tab, favorites, query)) return false
        val meta = find(preset)
        if (tab == "收藏" && preset.id !in favorites) return false
        if (tab in volumes && meta?.volume != tab) return false
        if (section.isNotEmpty() && meta?.section != section) return false
        return matchesQuery(preset, meta, query, emptyList())
    }

    private fun matchesQuery(preset: GradePreset, meta: Entry?, query: String, extra: List<String>): Boolean {
        if (query.isBlank()) return true
        val haystack = discoverySearchText(preset, meta, extra)
        return query.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).all { it in haystack }
    }

    fun discoverySearchText(preset: GradePreset, meta: Entry?, extra: List<String> = emptyList()): String {
        val id = meta?.preset?.id ?: preset.id
        val terms = if (preset.custom) emptyList() else MoonRecipeSubjects.searchTerms(id)
        return (listOf(preset.recipe.title, preset.recipe.direction, meta?.aliases.orEmpty(),
            meta?.section.orEmpty(), meta?.volume.orEmpty(), preset.recipe.category.label, preset.id, id) +
            discoveryTags(preset, "") + terms + extra).joinToString(" ").lowercase(Locale.ROOT)
    }

    private fun canonical(preset: GradePreset) = find(preset)?.preset?.id ?: preset.id

    fun belongsToSubject(preset: GradePreset, subject: String) =
        !preset.custom && MoonRecipeSubjects.supports(canonical(preset), subject)

    fun discoveryTags(preset: GradePreset, subject: String): List<String> {
        val meta = find(preset)
        val style = when (meta?.volume) {
            "海报", "平面", "未来影像" -> meta.volume
            else -> when (preset.recipe.category) {
                PresetCategory.LAYOUT -> "版式"
                PresetCategory.QUALITY -> "画质"
                PresetCategory.COLOR -> "调色"
                PresetCategory.ARTIST -> "艺术家"
                // section 原始名只在已映射时才露面，未知 section 回退
                // 「风格」，英文模式不再整行中文（QA UI-02）。
                PresetCategory.STYLE -> meta?.section?.takeIf {
                    it in setOf("双格", "海报", "平面", "未来影像", "风格")
                } ?: "风格"
            }
        }
        return MoonRecipeSubjects.subjectTags(canonical(preset), subject) + style
    }

    fun discoveryOrder(preset: GradePreset) = MoonRecipeSubjects.specificity(canonical(preset))

    fun browseRecipes(
        recipes: List<GradePreset>, tab: String, tag: String, query: String, favorites: Set<String>
    ): List<GradePreset> {
        if (tab !in MoonRecipeSubjects.browseTabs()) return emptyList()
        // 卡顿专项（1.5.26）：tab 级判定（是否细分类/是否开启）只算一次，
        // 不再逐条访问 groups/enabledGroups。
        val tabIsGroup = tab in MoonRecipeSubjects.groups
        val tabEnabled = !tabIsGroup || MoonRecipeSubjects.isGroupEnabled(tab)
        // 逐项隔离：一条坏数据（旧导入/同步脏字段）只跳过它自己，不整页崩。
        val candidates = recipes.distinctBy { it.id }.filter { preset ->
            try {
                (tab != MoonRecipeSubjects.personalTab || preset.custom) &&
                    matchesDiscovery(preset, tab, tag, query, favorites, tabIsGroup, tabEnabled)
            } catch (t: Throwable) { false }
        }
        return when {
            tab == MoonRecipeSubjects.personalTab -> candidates.asReversed()
            tabIsGroup && query.isBlank() ->
                candidates.map { it to discoveryOrder(it) }.sortedBy { it.second }.map { it.first }
            else -> candidates
        }
    }

    fun browseTags(recipes: List<GradePreset>, tab: String, favorites: Set<String>): List<String> {
        if (tab != "全部" && tab !in MoonRecipeSubjects.groups) return emptyList()
        val tags = browseRecipes(recipes, tab, "", "", favorites).asSequence().filterNot { it.custom }
            .flatMap { preset ->
                try { discoveryTags(preset, tab).asSequence() } catch (t: Throwable) { emptySequence() }
            }.toSet()
        val featured = listOf("单人", "群像", "画质", "调色", "海报", "平面", "未来影像", "版式", "艺术家")
        return featured.filter { it in tags } + (tags - featured.toSet()).sorted()
    }

    fun matchesDiscovery(preset: GradePreset, tab: String, tag: String, query: String, favorites: Set<String>): Boolean =
        matchesDiscovery(preset, tab, tag, query, favorites,
            tab in MoonRecipeSubjects.groups,
            tab !in MoonRecipeSubjects.groups || MoonRecipeSubjects.isGroupEnabled(tab))

    private fun matchesDiscovery(preset: GradePreset, tab: String, tag: String, query: String,
                                 favorites: Set<String>, tabIsGroup: Boolean, tabEnabled: Boolean): Boolean {
        // 分类开关：已关闭分类的 tab 不出方案；「全部」不混入只属于已关闭
        // 分类的方案。收藏/我的提示词是用户自己的清单，不受开关影响。
        if (tabIsGroup && !tabEnabled) return false
        // 作者门：关掉的作者条目不出现在选择/库/全部；收藏/我的不受影响。
        if (tab != "收藏" && tab != MoonRecipeSubjects.personalTab && !preset.custom &&
            !MoonRecipeSubjects.authorVisible(canonical(preset))) return false
        if (tab == "全部" && !preset.custom &&
            !MoonRecipeSubjects.visibleInAll(canonical(preset))) return false
        if (tabIsGroup && !belongsToSubject(preset, tab)) return false
        val tags = discoveryTags(preset, tab)
        if (tag.isNotEmpty() && tag !in tags) return false
        if (!canBrowse(preset, tab, favorites, query) || (tab == "收藏" && preset.id !in favorites)) return false
        return matchesQuery(preset, find(preset), query, listOf(tab) + tags)
    }

    companion object {
        /** 主包条目 + 已载入作者包条目合并（同 id 主包优先）。 */
        fun merged(base: MoonVisualArchive, extra: List<Entry>): MoonVisualArchive {
            if (extra.isEmpty()) return base
            val ids = base.entries.mapTo(hashSetOf()) { it.preset.id }
            return MoonVisualArchive(base.entries + extra.filter { it.preset.id !in ids })
        }

        // Prompt-level review found matching mechanics, not identical outputs. Keep each
        // specialized variant searchable; the first-time list favors the general counterpart.
        // 1.5.33: 自生成变体映射已删，默认列表不再隐藏任何条目。
        private val variantsOutsideDefault = emptySet<String>()
        // Hand-reviewed directions whose primary subject is a new glyph, mark or type layout.
        // Do not infer from tags: photo-led collage, editorial layouts and portraits stay visible.
        // 2026-12-16 prompt-library cleanup removed glyph/type-led and slogan entries
        // from the bundled archive outright; nothing is merely hidden any more.
        private val retiredFromDiscovery = emptySet<String>()
        val volumes = VisualArchiveTaxonomy.displayGroups
        val empty = MoonVisualArchive(emptyList())
        private fun coverField(item: org.json.JSONObject, key: String): String =
            item.optString(key).trim().takeIf {
                it.length in 1..512 && it.startsWith("https://moon.oblivia.cc/") &&
                    it.none { ch -> ch.isISOControl() || ch == ' ' }
            }.orEmpty()
        fun read(json: String): MoonVisualArchive {
            val data = JSONArray(json)
            require(data.length() <= 2000)
            val ids = hashSetOf<String>()
            return MoonVisualArchive(List(data.length()) { i ->
                val item = data.getJSONObject(i)
                val id = item.getString("id")
                val volume = item.getString("volume")
                val section = item.getString("collection")
                val title = item.getString("title")
                val direction = item.getString("prompt")
                val type = requireNotNull(PresetCategory.byId(item.getString("baseCategory")))
                require(id.matches(Regex("ml-[a-z]{2}-([0-9]{4}|new-[0-9]{8})")) && ids.add(id) &&
                    volume in VisualArchiveTaxonomy.sourceGroups && section.isNotBlank() && title.length in 1..32 && direction.length in 1..12000 && type.creative)
                val tags = item.getJSONArray("tags")
                val route = VisualArchiveTaxonomy.route(volume, section, title)
                fun loc(key: String, max: Int) = item.optString(key).trim()
                    .takeIf { it.length in 1..max && it.none(Char::isISOControl) }.orEmpty()
                Entry(GradePreset(id, GradeRecipe(title, direction, type.creative, type),
                    englishTitle = item.optString("english"),
                    titleFr = loc("title_fr", 96), titleJa = loc("title_ja", 96),
                    descZh = loc("desc_zh", 160), descEn = loc("desc_en", 200),
                    descFr = loc("desc_fr", 200), descJa = loc("desc_ja", 200),
                    coverUrl = coverField(item, "cover_url"), coverEn = coverField(item, "cover_en"),
                    coverFr = coverField(item, "cover_fr"), coverJa = coverField(item, "cover_ja")),
                    route.group, route.section,
                    "$volume $section " + item.getString("english") + " " + (0 until tags.length()).joinToString(" ") { tags.getString(it) },
                    item.optString("previousPromptSha256"),
                    item.optJSONArray("legacyPromptSha256")?.let { hashes ->
                        require(hashes.length() <= 16)
                        (0 until hashes.length()).map { hashes.getString(it) }.toSet().also { values ->
                            require(values.all { it.matches(Regex("[0-9a-f]{64}")) })
                        }
                    }.orEmpty(), item.optBoolean("hasCurrentBundledCover", true), item.getString("english"),
                    // 封面懒加载地址：只收自家域名 https，坏包任意 URL 直接丢弃。
                    coverField(item, "cover_url"), coverField(item, "cover_en"),
                    coverField(item, "cover_fr"), coverField(item, "cover_ja"))
            })
        }
    }
}
