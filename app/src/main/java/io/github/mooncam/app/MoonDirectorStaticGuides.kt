package io.github.mooncam.app

/**
 * Original geometry guides, not photo references or live scene detection.
 * Named rules and keywords can be reused by later analyzers without changing the template IDs.
 */
internal object MoonDirectorStaticGuides {
    private fun path(vararg xy: Float, closed: Boolean = false): DirectorStroke {
        require(xy.size % 2 == 0 && xy.size >= if (closed) 6 else 4)
        return DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0], it[1]) }, closed)
    }

    internal val entries = listOf(
        MoonDirectorTemplate("architecture-frame", "借框取景", "建筑",
            "用门洞或窗框围住远处主体，两边各留出一点边缘",
            listOf(path(.16f,.93f,.16f,.31f,.30f,.13f,.70f,.13f,.84f,.31f,.84f,.93f),
                path(.38f,.43f,.62f,.43f,.62f,.71f,.38f,.71f,closed=true)),
            rule = "框景", keywords = listOf("门框","窗框","前景")),
        MoonDirectorTemplate("architecture-rise", "仰拍收束", "建筑",
            "镜头朝上，把两侧建筑边缘朝画面上方收拢；不必强行拉直",
            listOf(path(.16f,.94f,.39f,.17f),path(.84f,.94f,.61f,.17f),path(.50f,.12f,.50f,.92f)),
            rule = "收束透视", keywords = listOf("仰拍","高楼","透视")),
        MoonDirectorTemplate("architecture-rhythm", "立面节奏", "建筑",
            "选取几组重复窗格，让横竖边缘整齐；四周用相近的间距收边",
            listOf(path(.10f,.29f,.90f,.29f),path(.10f,.71f,.90f,.71f),path(.19f,.16f,.19f,.84f),
                path(.40f,.16f,.40f,.84f),path(.60f,.16f,.60f,.84f),path(.81f,.16f,.81f,.84f)),
            rule = "重复", keywords = listOf("窗格","立面","几何")),
        MoonDirectorTemplate("landscape-ground", "地表纹理", "风景",
            "让地平线靠近上方，优先保留下方有层次的地表",
            listOf(path(.04f,.32f,.96f,.32f),path(.09f,.82f,.28f,.76f),path(.42f,.65f,.58f,.61f)),
            rule = "水平分层", keywords = listOf("地平线","地面","纹理")),
        MoonDirectorTemplate("landscape-waterline", "水面倒影", "风景",
            "把水岸放在中线附近，让本体与倒影都完整入镜",
            // Keep mirrored reference ticks in the clear area above the bottom hint.
            listOf(path(.05f,.50f,.95f,.50f),path(.50f,.18f,.50f,.82f),
                path(.37f,.34f,.63f,.34f),path(.37f,.66f,.63f,.66f)),
            rule = "镜面对称", keywords = listOf("海边","水面","倒影","湖泊")),
        MoonDirectorTemplate("landscape-leading-s", "弯路入画", "风景",
            "让道路从画面下缘进入，再沿弯线把视线引向远处",
            listOf(path(.20f,.96f,.34f,.89f,.66f,.79f,.78f,.68f,.70f,.59f,.46f,.53f,.37f,.46f,.45f,.36f,.68f,.27f)),
            rule = "曲线引导", keywords = listOf("弯道","河流","旅行")),
        MoonDirectorTemplate("food-table-triangle", "三点餐桌", "美食",
            "从上方取景，三道菜分占三个位置，主盘靠下、配菜不遮挡",
            listOf(path(.34f,.66f,.65f,.31f,.77f,.62f,closed=true),
                path(.31f,.66f,.37f,.66f),path(.62f,.31f,.68f,.31f),path(.74f,.62f,.80f,.62f)),
            rule = "三角布局", keywords = listOf("餐桌","多盘","俯拍")),
        MoonDirectorTemplate("food-counter-space", "盘侧留白", "美食",
            "把主盘放在左下方，右上方只保留桌面或一件小道具",
            listOf(path(.14f,.47f,.49f,.47f,.49f,.80f,.14f,.80f,closed=true),path(.64f,.14f,.64f,.85f)),
            rule = "负空间", keywords = listOf("俯拍","桌面","留白")),
        MoonDirectorTemplate("product-duo-balance", "双物平衡", "商品",
            "主商品靠左下，配件放右上；两件物品不要贴边或互相遮挡",
            listOf(path(.17f,.45f,.47f,.45f,.47f,.80f,.17f,.80f,closed=true),
                path(.61f,.22f,.81f,.22f,.81f,.49f,.61f,.49f,closed=true)),
            rule = "不对称平衡", keywords = listOf("搭配","配件","陈列")),
        MoonDirectorTemplate("product-copy-space", "文案留位", "商品",
            "主体放在下半区，顶部留出干净背景，便于拍后排文案",
            listOf(path(.07f,.37f,.93f,.37f),path(.33f,.43f,.67f,.43f,.67f,.85f,.33f,.85f,closed=true)),
            rule = "负空间", keywords = listOf("海报","文字","留白")),
        MoonDirectorTemplate("stage-instrument-detail", "乐器局部", "现场",
            "沿乐器的主要方向斜向取景，让演奏动作和发声部位留在画面内",
            listOf(path(.12f,.80f,.87f,.24f),path(.29f,.42f,.64f,.42f,.64f,.73f,.29f,.73f,closed=true)),
            rule = "对角与局部", keywords = listOf("乐器","演出","特写")),
        MoonDirectorTemplate("stage-layers", "舞台层次", "现场",
            "保留上方灯光和下方少量观众前景，把表演区域放在两者之间",
            listOf(path(.05f,.24f,.95f,.24f),path(.05f,.77f,.95f,.77f),
                path(.27f,.31f,.73f,.31f,.73f,.70f,.27f,.70f,closed=true)),
            rule = "前中后景", keywords = listOf("舞台","灯光","观众")),
    )
}
