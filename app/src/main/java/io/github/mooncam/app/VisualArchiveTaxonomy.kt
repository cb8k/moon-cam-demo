package io.github.mooncam.app

/** Navigation labels are presentation only; stored ids and prompt provenance never change. */
internal object VisualArchiveTaxonomy {
    val displayGroups = listOf("海报", "平面", "人像", "未来影像")
    // Keep the management page's established order without dropping new archive groups.
    fun managementGroups(imported: String, mine: String) =
        listOf(imported, "全部", "收藏", mine, "人像") +
            displayGroups.filterNot { it == "人像" } + listOf("调色", "画质", "风格", "艺术")

    val sourceGroups = setOf("海报与平面", "人像风格", "未来影像")
    data class Route(val group: String, val section: String)
    fun route(volume: String, section: String, title: String): Route {
        if (volume == "未来影像") return Route(volume, section)
        if (volume == "人像风格") {
            val display = when (section) {
                "暗房胶片" -> "暗房工艺"
                "纪实电影" -> "纪实影像"
                "现代绘画", "手工版画", "地域民艺" -> "绘画版画"
                "实验出版", "数字像素" -> "编辑数码"
                "怪趣插画", "实体材料" -> "插画材质"
                else -> section
            }
            return Route("人像", display)
        }
        if (section == "电影海报") return Route("海报", "电影海报")
        if (section == "唱片封面" || title.contains("封面")) return Route("平面", "封面设计")
        if (listOf("海报", "招贴", "传单", "布告").any(title::contains)) return Route("海报", "活动招贴")
        if (section == "观念广告" || title.endsWith("广告") || title.endsWith("宣传")) return Route("海报", "观念广告")
        return Route("平面", section)
    }
}
