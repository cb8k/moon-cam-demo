package io.github.mooncam.app

/** Stateless, original vector references. Coordinates describe desired position, never tracking. */
data class DirectorPoint(val x: Float, val y: Float)
data class DirectorStroke(val points: List<DirectorPoint>, val closed: Boolean = false)
data class DirectorBody(
    val centerX: Float,
    val centerY: Float,
    val height: Float,
    val variant: Variant = Variant.STANDING
) {
    enum class Variant { STANDING, CONTRAPPOSTO, PORTRAIT, SITTING, WALKING }
}

data class MoonDirectorTemplate(
    val id: String,
    val title: String,
    val category: String,
    val hint: String,
    val guides: List<DirectorStroke> = emptyList(),
    val body: DirectorBody? = null,
    val rule: String = "",
    val keywords: List<String> = emptyList(),
    val referenceAspect: Float? = null,
    val usesPackPhoto: Boolean = false,
) {
    // The overlay mirrors around preview center on front camera; refer to screen directions.
    fun previewHint(frontMirrored: Boolean): String {
        val base = if (!frontMirrored) hint else when (id) {
            "street-third" -> "侧身后回头，抬画面左侧的手"
            "moon_director_selfie_hand" -> "靠近窗边，用画面右侧的手轻托脸颊"
            "negative-portrait" -> "把人物放在左侧，保留右侧空间"
            "food-counter-space" -> "把主盘放在右下方，左上方只保留桌面或一件小道具"
            "product-duo-balance" -> "主商品靠右下，配件放左上；两件物品不要贴边或互相遮挡"
            else -> hint
        }
        return base + " · 冲洗：" + recipeHint(category)
    }


    companion object {
        val nonPersonCategories = listOf("建筑", "风景", "美食", "商品", "现场", "夜景", "街头", "旅行", "宠物")

        fun recipeHint(category: String): String = when (category) {
                    "夜景", "街头" -> "高反差胶片，保留霓虹色"
                    "人像", "自拍", "他拍", "情侣", "合影", "集体" -> "柔和肤色，轻颗粒"
                    "风景", "旅行" -> "清透蓝绿，天空不过曝"
                    "美食" -> "暖调，食物色泽优先"
                    "商品" -> "干净底色，边缘锐利"
                    "建筑" -> "线条利落，冷灰影调"
                    "现场" -> "舞台光色不修正过头"
                    "宠物" -> "毛发细节，背景轻虚化"
                    else -> "原片优先，轻度冲洗"
                }

        private fun path(vararg xy: Float, closed: Boolean = false) =
            DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0], it[1]) }, closed)

        val builtIns = listOf(
            MoonDirectorTemplate("street-third", "街角回头", "人像", "侧身后回头，抬画面右侧的手", body=DirectorBody(.44f,.54f,.80f)),
            MoonDirectorTemplate("moon_director_selfie_hand", "窗边托腮", "人像", "靠近窗边，用画面左侧的手轻托脸颊", body=DirectorBody(.49f,.55f,.82f,DirectorBody.Variant.PORTRAIT)),
            MoonDirectorTemplate("stance-center", "直立站姿", "人像", "直立站稳，重心压一条腿，肩线和脚尖对齐站姿线", body=DirectorBody(.53f,.53f,.84f, DirectorBody.Variant.CONTRAPPOSTO)),
            MoonDirectorTemplate("negative-portrait", "人像留白", "人像", "把人物放在右侧，保留左侧空间", listOf(path(.67f,.04f,.67f,.96f)), DirectorBody(.67f,.60f,.67f)),
            MoonDirectorTemplate("half-portrait", "半身特写", "人像", "把眼睛放到上方参考线附近", listOf(path(.06f,.33f,.94f,.33f)), DirectorBody(.50f,.62f,.70f, DirectorBody.Variant.PORTRAIT)),
            MoonDirectorTemplate("architecture-axis", "中轴对称", "建筑", "将建筑中心对齐中线", listOf(path(.5f,.03f,.5f,.97f),path(.25f,.17f,.25f,.85f),path(.75f,.17f,.75f,.85f))),
            MoonDirectorTemplate("architecture-depth", "消失点", "建筑", "让建筑边缘朝同一个消失点汇聚", listOf(path(.03f,.08f,.52f,.54f,.96f,.10f),path(.03f,.95f,.52f,.54f,.96f,.95f),path(.52f,.11f,.52f,.91f))),
            MoonDirectorTemplate("landscape-horizon", "天空留白", "风景", "让地平线靠近下方参考线", listOf(path(.03f,.67f,.97f,.67f))),
            MoonDirectorTemplate("landscape-diagonal", "沿线引导", "风景", "用道路或河流把视线引向远处", listOf(path(.08f,.95f,.27f,.77f,.43f,.71f,.58f,.57f,.67f,.36f),path(.47f,.36f,.87f,.36f))),
            MoonDirectorTemplate("food-table", "俯拍桌面", "美食", "从上方取景，把主盘放进中央框", listOf(path(.25f,.28f,.75f,.28f,.75f,.72f,.25f,.72f,closed=true),path(.10f,.15f,.25f,.28f),path(.75f,.72f,.90f,.85f))),
            MoonDirectorTemplate("food-detail", "斜角特写", "美食", "将主体放到两条对角线之间", listOf(path(.09f,.78f,.85f,.21f),path(.15f,.89f,.91f,.32f))),
            MoonDirectorTemplate("product-focus", "居中陈列", "商品", "保持边缘留白，让商品居中", listOf(path(.26f,.19f,.74f,.19f,.74f,.81f,.26f,.81f,closed=true),path(.44f,.50f,.56f,.50f),path(.50f,.44f,.50f,.56f))),
            MoonDirectorTemplate("stage-performer", "舞台侧光", "现场", "让表演者靠近侧光一侧", listOf(path(.08f,.17f,.70f,.72f),path(.05f,.79f,.94f,.79f))),
        ) + MoonDirectorPortraitPilot.templates + MoonDirectorStaticGuides.entries + MoonDirectorGroupGuides.entries + MoonDirectorSceneGuides.entries + MoonUpstreamPoseGuides.templates + MoonDirectorViralGuides.entries

        fun find(id: String?) = builtIns.firstOrNull { it.id == id }

        /** Stable bucket order; source tier is a secondary rank, not a reason to put landscapes ahead. */
        fun portraitLane(id: String, category: String): Int = when {
            id == "moon_director_selfie_hand" || category == "自拍" -> 0
            category == "人像" || category == "他拍" -> 1
            category == "情侣" || category == "合影" -> 2
            category == "集体" || category == "集体照" -> 3
            else -> 4
        }

        private fun peoplePicks() =
            listOf("moon_director_selfie_hand", "half-portrait", "duo-facing-inward",
                "group-three-wedge").mapNotNull(::find)

        fun recommended(scene: String?): List<MoonDirectorTemplate> {
            val preferred = when (scene?.trim()?.lowercase()) {
                "人像", "人物", "person", "portrait" -> "人像"
                "建筑", "architecture", "building" -> "建筑"
                "风景", "自然", "landscape", "scenery" -> "风景"
                "美食", "食物", "food" -> "美食"
                "商品", "product" -> "商品"
                "现场", "舞台", "演出", "concert" -> "现场"
                "夜景", "night" -> "夜景"
                "街头", "street" -> "街头"
                "旅行", "travel" -> "旅行"
                "宠物", "pet" -> "宠物"
                else -> null
            }
            if (preferred == null || preferred == "人像") return peoplePicks()
            val matching = builtIns.filter { it.category == preferred }
            val primary = if (matching.size > 4) matching.take(2) + matching.takeLast(2) else matching
            return (primary + builtIns.filterNot { it.category == preferred }.distinctBy { it.category }).take(4)
        }
    }
}
