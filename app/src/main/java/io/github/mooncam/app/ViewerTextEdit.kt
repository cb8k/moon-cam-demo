package io.github.mooncam.app

internal const val VIEWER_TEXT_EDIT_LIMIT = 600
internal const val VIEWER_TEXT_EDIT_TITLE = "文字改图"

internal data class ViewerTextEditTarget<T>(val input: T, val project: T)

/** Edit exactly what is visible, but retain the existing project's anchor. */
internal fun <T> viewerTextEditTarget(displayed: T?, original: T?, groupAnchor: T?): ViewerTextEditTarget<T>? =
    displayed?.let { ViewerTextEditTarget(it, original ?: groupAnchor ?: it) }

internal fun viewerTextEditRecipe(raw: String): GradeRecipe? {
    val clean = raw.trim()
    if (clean.isEmpty() || clean.length > VIEWER_TEXT_EDIT_LIMIT ||
        clean.any { it.isISOControl() && it !in "\n\r\t" }) return null
    return GradeRecipe(VIEWER_TEXT_EDIT_TITLE, clean, creative = true, category = PresetCategory.STYLE)
}
