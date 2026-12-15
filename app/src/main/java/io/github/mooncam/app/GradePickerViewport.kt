package io.github.mooncam.app

/** Presentation policy for short capture sheets; normal library browsing is not compacted. */
internal data class GradePickerViewport(
    val compact: Boolean,
    val showCategories: Boolean,
    val showSubcategories: Boolean,
    val showConfirmation: Boolean
) {
    /** Preserve the current search scope when the controls that explain it are hidden. */
    fun collapsedScope(category: String, subcategory: String): String? = when {
        !showCategories && subcategory.isNotEmpty() -> "$category · $subcategory"
        !showCategories -> category
        !showSubcategories && subcategory.isNotEmpty() -> "$category · $subcategory"
        else -> null
    }

    companion object {
        fun decide(screenHeightDp: Int, usableHeightDp: Int, editingSearch: Boolean,
                   hasSubcategories: Boolean): GradePickerViewport {
            val compact = screenHeightDp in 1..419 || usableHeightDp < 315
            return GradePickerViewport(
                compact,
                !compact || usableHeightDp >= 200,
                hasSubcategories && (!compact || (usableHeightDp >= 250 && !editingSearch)),
                !compact || usableHeightDp >= 156 || !editingSearch
            )
        }
    }
}
