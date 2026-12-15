package io.github.mooncam.app

import java.text.Normalizer
import java.util.Locale

/** Local states by stable template IDs. Search query remains in memory. */
internal object MoonDirectorLibraryIndex {
    const val IMPORT = "moon_director_import"
    const val PACK_PREVIEW = "moon_director_pack_preview"
    const val CLEAR = "moon_director_clear"
    fun eligible(id: String) = id.isNotBlank() && id.length <= 160 && ',' !in id && id != IMPORT && id != PACK_PREVIEW && id != CLEAR
    fun decode(raw: String?, max: Int) =
        raw.orEmpty().splitToSequence(',').map(String::trim).filter(::eligible).distinct().take(max).toList()
    fun recent(ids: List<String>, id: String) =
        if (eligible(id)) (listOf(id) + ids.filterNot { it == id }).take(12) else ids
    fun toggle(ids: List<String>, id: String) = when {
        !eligible(id) -> ids
        id in ids -> ids.filterNot { it == id }
        ids.size >= 180 -> ids
        else -> ids + id
    }
    /** Keep the applied guide in thumb reach, even when it wasn't in the recommended set. */
    fun quickPickIds(available: List<String>, selected: String?, latestLocal: String?, recommended: List<String>, aligned: List<String> = emptyList(),
                     peopleFirst: List<String> = emptyList()): List<String> {
        val valid = available.filter(::eligible).toSet()
        val suggestions = recommended.filter { it in valid }
        val withReferences = aligned.filter { it in valid }.toSet()
        val visible = suggestions.ifEmpty { available }
        val people = peopleFirst.toSet()
        return (listOfNotNull(selected, latestLocal) + visible.filter { it in people } +
            aligned.filter { it in people } + available.filter { it in people } +
            visible.filter { it in withReferences } + aligned + visible)
            .filter { it in valid }.distinct().take(6)
    }

    private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private val wordBreaks = Regex("\\s+")
    fun queryWords(query: String): List<String> =
        fold(query.take(120)).split(wordBreaks).filter(String::isNotBlank).distinct()

    fun matchesWords(words: List<String>, vararg fields: String): Boolean {
        if (words.isEmpty()) return true
        val normalizedFields = fields.map(::fold)
        return words.all { word -> normalizedFields.any { it.contains(word) } }
    }

    fun matches(query: String, vararg fields: String): Boolean = matchesWords(queryWords(query), *fields)
}
