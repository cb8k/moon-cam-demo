package io.github.mooncam.app

internal data class RollFacet(val category: PresetCategory?, val title: String?)
internal data class RollFilter(val kind: Kind, val category: PresetCategory? = null, val title: String? = null) {
    enum class Kind { ALL, ORIGINAL, DEVELOPED, LOCAL, CATEGORY, RECIPE, UNKNOWN }

    val label: String get() = when (kind) {
        Kind.ALL -> "全部照片"
        Kind.ORIGINAL -> "仅原片"
        Kind.DEVELOPED -> "全部 AI"
        Kind.LOCAL -> "本地滤镜"
        Kind.CATEGORY -> title ?: category?.label.orEmpty()
        Kind.RECIPE -> title.orEmpty()
        Kind.UNKNOWN -> "未分类"
    }

    fun <T> project(group: RollGroup<T>, facetOf: (RollEntry<T>) -> RollFacet?): RollGroup<T>? {
        val entry = when (kind) {
            Kind.ALL -> return group
            Kind.ORIGINAL -> group.entries.firstOrNull { it.role == RollEntry.Role.ORIGINAL }
            Kind.DEVELOPED -> group.completed.firstOrNull()
            Kind.LOCAL -> group.local.firstOrNull()
            Kind.CATEGORY -> group.completed.firstOrNull {
                val facet = facetOf(it)
                facet?.category == category && (title == null || title == facet?.title)
            }
            Kind.RECIPE -> group.completed.firstOrNull { facetOf(it)?.title == title }
            Kind.UNKNOWN -> group.completed.firstOrNull { facetOf(it)?.category == null }
        }
        return entry?.let { group.copy(preferredCoverKey = it.key) }
    }
}
