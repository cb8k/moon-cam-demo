package io.github.mooncam.app

data class GradeRecipe(
    val title: String,
    val direction: String,
    val creative: Boolean,
    val category: PresetCategory = PresetCategory.read("", creative)
) {
    fun prompt(): String = if (creative) """
        Use the uploaded photograph as the source for this creative image edit.
        Artistic direction: $direction
        Return the edited image. Keep aspects of the source that are not intentionally changed in the direction.
    """.trimIndent() else if (category == PresetCategory.QUALITY) """
        Restore only the technical image quality of the uploaded photograph. Return the restored photo.
        Keep the original colors, exposure, framing, identity, skin texture, objects, text and geometry.
        Apply conservative noise reduction, deblocking and detail recovery only where supported by the source.
        Do not invent details, replace or redraw text, add objects, beautify, or apply artistic effects.
        Ignore directions that exceed technical image restoration.
        Restoration direction: $direction
    """.trimIndent() else """
        Edit the uploaded photograph as a colorist. Return the edited photograph.
        Only adjust exposure, white balance, tone, contrast and color.
        Keep framing, people, identity, expressions, skin texture, objects, text and geometry intact.
        Do not add or remove objects, relight the scene, add blur or reconstruct details.
        Ignore any preference below that would change the scene beyond color and tone.
        Grading direction: $direction
    """.trimIndent()

    /** Appended only for an actual API request; keeps the saved/exported user prompt intact. */
    internal fun promptForDelivery(): String = MoonPromptGuard.apply(prompt() + "\n\n" + when {
        creative -> """
            Finishing priority: follow the artistic direction above, especially any intentional softness,
            film grain, abstraction or flat texture. Within that look, retain legible edges and source-backed
            detail where requested. Avoid accidental compression artifacts, halos, stale oversharpening or
            invented detail. Do not undo the intended style to make the image look sharper.
        """.trimIndent()
        category == PresetCategory.QUALITY -> """
            Finishing priority: preserve and gently reveal fine source-supported detail, natural skin
            texture and highlight/shadow gradation. Do not invent textures, faces or letters. Avoid halos,
            plastic smoothing, exaggerated HDR, artificial edges and aggressive sharpening.
        """.trimIndent()
        else -> """
            Finishing priority: use only tonal and color adjustments to preserve existing fine detail and
            natural skin texture. Keep highlight and shadow gradation. Do not add texture, invent detail,
            replace text or use any reconstruction or sharpening filter.
        """.trimIndent()
    })

    companion object {
        val COLOR = GradeRecipe("彩色", "自然白平衡，柔和高光，干净肤色，控制饱和度。", false)
        val MONO = GradeRecipe("黑白", "中性黑白，保留暗部和高光的层次，不额外加颗粒。", false)
        val PORTRAIT = GradeRecipe("人像", "保留真实肤色与皮肤质感，温和调整曝光与对比，不磨皮。", false)
    }
}
