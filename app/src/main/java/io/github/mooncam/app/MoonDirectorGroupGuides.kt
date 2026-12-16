package io.github.mooncam.app

/**
 * Original schematic placements only. No imported coordinates, photographs or recognition results.
 * Keep separate contours to teach spacing without treating a group as one person.
 */
internal object MoonDirectorGroupGuides {
    private fun path(vararg nums: Float, closed: Boolean = false) =
        DirectorStroke(nums.asList().chunked(2).map { DirectorPoint(it[0], it[1]) }, closed)

    private fun bust(x: Float, top: Float, h: Float, w: Float, turn: Int = 0): List<DirectorStroke> {
        val baseline = top + h
        val eye = top + h * .23f
        return listOf(
            path(x - w*.27f,eye,x - w*.24f,top+h*.07f,x,top,x+w*.24f,top+h*.07f,x+w*.27f,eye,
                x+w*.19f,top+h*.38f,x,top+h*.48f,x-w*.19f,top+h*.38f,closed=true),
            path(x-w*.15f+turn*w*.06f,eye,x+w*.15f+turn*w*.06f,eye),
            path(x+turn*w*.11f,top+h*.12f,x+turn*w*.19f,top+h*.28f,x+turn*w*.11f,top+h*.39f),
            path(x-w*.19f,top+h*.41f,x-w*.19f,top+h*.56f,x-w*.43f,top+h*.66f,
                x-w*.48f,baseline,x+w*.48f,baseline,x+w*.43f,top+h*.66f,x+w*.19f,top+h*.56f,
                x+w*.19f,top+h*.41f)
        )
    }

    val entries = listOf(
        MoonDirectorTemplate("couple-offset-pair", "双人错肩", "情侣",
            "两人肩线错开半步，保留脸之间的空隙；不要为迁就轮廓而遮住对方",
            bust(.31f,.22f,.57f,.32f) + bust(.66f,.29f,.50f,.33f),
            rule="错肩留隙", keywords=listOf("双人","情侣","半身","错肩")),
        MoonDirectorTemplate("selfie-environment-space", "街景留白", "自拍",
            "将脸落在画面右侧，左边留给街景或步道；手机抬到眼睛高度。",
            bust(.68f,.20f,.62f,.44f) + path(.36f,.06f,.36f,.94f), rule="主体偏右，环境留白", keywords=listOf("自拍", "风景留白")),
        MoonDirectorTemplate("selfie-table-overhead", "桌边俯角", "自拍",
            "把手机举到眼睛上方，抬眼看镜头，留出桌面和手边的东西。",
            bust(.50f,.16f,.58f,.52f) + path(.06f,.84f,.94f,.84f), rule="俯角与眼线", keywords=listOf("自拍", "高机位")),
        MoonDirectorTemplate("selfie-angle-window", "斜侧看光", "自拍",
            "取半身，脸微转向光线，手机略高于眼睛，保持两眼可见",
            bust(.50f,.13f,.74f,.62f,-1),
            rule="侧脸与眼线", keywords=listOf("侧脸","窗边","自拍")),
        MoonDirectorTemplate("selfie-shoulder-return", "肩上回看", "自拍",
            "转肩后再回看镜头，头与肩别一起转，保持脸和肩之间的空间",
            bust(.54f,.19f,.70f,.56f,1) + path(.25f,.58f,.40f,.52f,.61f,.59f),
            rule="头肩错开", keywords=listOf("转肩","回看","自拍")),
        MoonDirectorTemplate("duo-side-by-side", "双人并肩", "情侣",
            "同距并肩、都看镜头，脸之间留缝，肩线不需要刻意拉平",
            bust(.30f,.25f,.54f,.29f) + bust(.70f,.24f,.55f,.29f),
            rule="并肩留缝", keywords=listOf("双人","朋友","合影")),
        MoonDirectorTemplate("duo-back-to-back", "双人背靠背", "情侣",
            "背部彼此接近，脸分别朝向相反方向，让两侧鼻尖和所有鞋子都入镜",
            bust(.39f,.09f,.50f,.17f,-1) + bust(.62f,.18f,.46f,.14f,1),
            rule="一左一右侧脸", keywords=listOf("背靠背","双人","合影")),
        MoonDirectorTemplate("duo-facing-inward", "双人相对", "情侣",
            "两人稍转向对方，眼睛和鼻尖都留在各自轮廓内，不遮住另一张脸",
            bust(.28f,.26f,.51f,.29f,1) + bust(.72f,.26f,.51f,.29f,-1),
            rule="相对不遮挡", keywords=listOf("双人","相对","合影")),
        MoonDirectorTemplate("group-four-single-row", "四人一排", "集体",
            "四人排一横列，拍摄者居中退后让脚完整入镜；第二人叉腰、第四人抱臂",
            bust(.17f,.31f,.43f,.19f) + bust(.39f,.30f,.44f,.19f) +
                bust(.61f,.29f,.45f,.19f) + bust(.83f,.31f,.43f,.19f),
            rule="一排四人", keywords=listOf("四人","并排","集体照")),
        MoonDirectorTemplate("group-five-staggered", "五人前后排", "集体",
            "前三人略低，后两人从前排的空隙露出完整脸；别只拉远相机",
            bust(.19f,.47f,.37f,.24f) + bust(.50f,.49f,.37f,.24f) + bust(.81f,.47f,.37f,.24f) +
                bust(.34f,.16f,.43f,.22f) + bust(.66f,.16f,.43f,.22f),
            rule="三前两后", keywords=listOf("五人","前后排","集体照")),
        MoonDirectorTemplate("group-three-wedge", "三人合照", "集体",
            "中间一人稍靠后，两侧各留半步；确认三张脸完整可见",
            bust(.50f,.15f,.44f,.24f) + bust(.22f,.34f,.47f,.25f) + bust(.78f,.34f,.47f,.25f),
            rule="前后错层", keywords=listOf("三人","合影","合照","合群","集体"))
    )

    fun isDiagram(id: String): Boolean = entries.any { it.id == id && it.category in listOf("情侣","集体") }
}
