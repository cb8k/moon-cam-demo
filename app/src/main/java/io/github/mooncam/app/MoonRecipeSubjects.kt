package io.github.mooncam.app

/** Browsing metadata only. Recipe IDs, prompts, request parameters and saved history are unchanged. */
internal object MoonRecipeSubjects {
    const val personalTab = "我的提示词"
    val groups = listOf("人像", "风景", "实物")
    fun browseTabs() = listOf(personalTab, "全部", "收藏") + groups
    private const val PERSON = 1
    private const val SCENE = 2
    private const val OBJECT = 4
    private const val ALL = PERSON or SCENE or OBJECT
    private val routes = mutableMapOf<String, Int>().apply {
        fun add(mask: Int, vararg ids: String) = ids.forEach { id -> put(id, mask) }
        fun archive(mask: Int, vararg ids: Int) = ids.forEach { i -> put("ml-va-" + i.toString().padStart(4, '0'), mask) }
        // Original visual archive: route by source-photo suitability, not visual medium.
        archive(PERSON, 5, 15, 16, 18, 20, 21, 25, 27, 33, 38, 39, 40, 46, 55, 59, 67,
            68, 69, 70, 71, 75, 78, 79, 80, 81, 82, 83, 85, 87, 98, 99)
        archive(SCENE, 9, 26, 30, 52, 56, 63, 90, 94)
        archive(OBJECT, 2, 4, 6, 10, 17, 48, 53, 60, 61, 65, 66, 73, 84, 91, 97)
        // These photo-led conversions accept a recognizable subject of multiple types.
        archive(ALL, 1, 3, 7, 8, 13, 19, 23, 28, 32, 34, 35, 36, 37, 50, 51, 64, 72, 74, 93, 96, 100)
        add(PERSON or OBJECT, "ml-fx-0021", "ml-fx-0022", "ml-fx-0025", "ml-fx-0026",
            "ml-fx-0027", "ml-fx-0028", "ml-fx-0030")
        add(SCENE or OBJECT, "ml-fx-0023", "ml-fx-0024", "ml-fx-0029")
        add(PERSON,"quality_skin","color_moonlight","color_stage_led","stage")
        add(SCENE,"color_rain","artist_monet","creative_travel_ink")
        add(SCENE or OBJECT,"quality_night_noise")
        add(OBJECT,"creative_defocus_grid")
        add(ALL,"camera_look","natural","film","mono","quality_motion","quality_clean","color_tungsten","color_film_muted",
            "style_naive","style_riso","style_woodcut","artist_hokusai","artist_matisse","artist_klee",
            "layout_album","layout_contact","creative_abstract_geometry","creative_neon_spirit","creative_constructivism")
    }.toMap()
    // Specific single-subject treatments plus general adjustments compatible with either headcount.
    private val singlePortrait = setOf("ml-va-0015","ml-va-0018","ml-va-0071","ml-fx-0030",
        "quality_skin","color_moonlight","natural","mono","color_stage_led","stage")
    private val groupPortrait = setOf("ml-va-0038", "ml-va-0040", "ml-va-0081", "ml-va-0087",
        "ml-pt-0111","ml-pt-0112","ml-pt-0113","ml-pt-0116","ml-pt-0118","ml-pt-0120",
        "color_stage_led","stage","natural","quality_skin","mono")
    private fun mask(id: String): Int = routes[id] ?: if (id.startsWith("ml-pt-")) PERSON else 0
    fun supports(id: String, group: String): Boolean {
        val groupBit = when (group) { "人像" -> PERSON; "风景" -> SCENE; "实物" -> OBJECT; else -> 0 }
        return mask(id) and groupBit != 0
    }
    fun searchTerms(id: String): List<String> = groups.filter { supports(id, it) }
        .flatMap { listOf(it) + subjectTags(id, it) }

    fun specificity(id: String) = Integer.bitCount(mask(id))
    fun subjectTags(id: String, group: String): List<String> =
        if (group != "人像" || !supports(id, group)) emptyList()
        else buildList {
            if (id.startsWith("ml-pt-") || id in singlePortrait) add("单人")
            if (id in groupPortrait) add("群像")
        }
}
