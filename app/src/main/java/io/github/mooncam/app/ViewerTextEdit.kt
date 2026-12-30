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

internal const val VIEWER_REPAIR_TITLE = "画面修复"

/** 画面修复（Otto 2026-12-26 批准）：去杂物/去水印二合一，仅限用户自己的图片，
 *  提交前必须勾选声明。专用提示词走现有冲洗通道，快速档 1 点。 */
internal fun viewerRepairRecipe(): GradeRecipe = GradeRecipe(
    VIEWER_REPAIR_TITLE,
    "去除画面中的水印文字与杂物，自然补全被遮挡的背景，保持主体、构图、光线与色彩不变，不要添加任何新元素，不要改变人物面部与姿态。",
    creative = true, category = PresetCategory.STYLE
)
