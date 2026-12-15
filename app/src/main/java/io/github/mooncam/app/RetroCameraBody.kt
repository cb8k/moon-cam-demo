package io.github.mooncam.app

internal enum class RetroSurface { LEATHER, METAL, PAPER, PLASTIC }

internal enum class RetroCameraBody(
    val plate: String, val nameZh: String, val shell: Int, val stillRecipe: LocalFilmRecipe,
    val surface: RetroSurface, val rimDp: Float
) {
    CCD("C02", "冷调数码机", 0xff3f5460.toInt(), LocalFilmRecipe.CCD, RetroSurface.METAL, 5f),
    FILM_35("F35", "皮纹旁轴", 0xff3f2920.toInt(), LocalFilmRecipe.WARM, RetroSurface.LEATHER, 9f),
    MOVIE_8("V08", "8 毫米影调", 0xff53262c.toInt(), LocalFilmRecipe.CINE8, RetroSurface.PAPER, 6f),
    INSTANT("I01", "拍立得", 0xff93704a.toInt(), LocalFilmRecipe.INSTANT, RetroSurface.PAPER, 16f),
    DISPOSABLE("D24", "一次性旅行机", 0xff826229.toInt(), LocalFilmRecipe.DISPOSABLE, RetroSurface.PLASTIC, 12f),
    DAYLIGHT("S28", "晴日口袋机", 0xff376451.toInt(), LocalFilmRecipe.DAY_SCENE, RetroSurface.PLASTIC, 9f),
    NIGHTWALK("N50", "夜街旁轴机", 0xff4d345f.toInt(), LocalFilmRecipe.NIGHT_SCENE, RetroSurface.LEATHER, 7f),
    SILVER("B35", "银盐黑白机", 0xff526065.toInt(), LocalFilmRecipe.MONO, RetroSurface.METAL, 4f);

    val videoRecipe: LocalFilmRecipe get() = stillRecipe

    fun overrideKey(video: Boolean): String = "retro_grade_${name}_${if (video) "video" else "photo"}"

    fun recipe(video: Boolean, override: String?): LocalFilmRecipe? {
        if (override == ORIGINAL) return null
        return LocalFilmRecipe.entries.firstOrNull { it.name == override }
            ?: (if (video) videoRecipe else stillRecipe)
    }

    companion object {
        const val ORIGINAL = "original_without_filter"
        // One shell: previous models remain selectable by their actual imaging pipeline.
        val releaseBodies: List<RetroCameraBody> =
            listOf(FILM_35, INSTANT, MOVIE_8, CCD, DISPOSABLE, DAYLIGHT, NIGHTWALK, SILVER)
        val available: Boolean get() = releaseBodies.isNotEmpty()

        fun releasedBody(preferred: String?): RetroCameraBody? =
            releaseBodies.firstOrNull { it.name == preferred } ?: releaseBodies.firstOrNull()
    }
}
