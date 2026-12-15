package io.github.mooncam.app

/** The store can expose an earlier user-imported id for a canonical bundled recipe. */
internal data class ViewerRecipeIdentity(
    val id: String,
    val canonicalId: String,
    val title: String,
    val category: String
) {
    private val aliases get() = setOf(id, canonicalId)
    fun isFavorite(favorites: Set<String>): Boolean = aliases.any { it in favorites }
    fun toggledFavorites(favorites: Set<String>): Set<String> = if (isFavorite(favorites))
        favorites - aliases else favorites + id
}

internal fun resolveViewerRecipe(
    recordedId: String?, recipes: List<ViewerRecipeIdentity>
): ViewerRecipeIdentity? {
    // A legacy title is display-only, never authority for favorites or cover mutations.
    val id = recordedId?.takeIf { it.isNotBlank() } ?: return null
    val matches = recipes.filter { it.id == id || it.canonicalId == id }
    val canonical = matches.map { it.canonicalId }.distinct().singleOrNull() ?: return null
    return matches.firstOrNull { it.id == id } ?: matches.firstOrNull { it.canonicalId == canonical }
}
