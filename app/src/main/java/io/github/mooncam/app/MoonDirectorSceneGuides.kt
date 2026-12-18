package io.github.mooncam.app

/** Scene templates added 1.2.5: night, street, travel, cafe, pet, child, sitting, walking. Original geometry only. */
internal object MoonDirectorSceneGuides {
    private fun path(vararg xy: Float, closed: Boolean = false) =
        DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0], it[1]) }, closed)

    val entries = listOf(
        MoonDirectorTemplate("night-neon", "霓虹夜景", "夜景",
            "让招牌光落在人物侧面，暗部留给街道纵深",
            listOf(path(.68f,.06f,.68f,.94f), path(.06f,.78f,.94f,.78f)),
            DirectorBody(.40f,.56f,.76f), rule = "侧光与纵深", keywords = listOf("夜景","霓虹","街道")),
        MoonDirectorTemplate("night-silhouette", "夜色剪影", "夜景",
            "把人物放进亮背景里，轮廓完整比五官重要",
            listOf(path(.22f,.14f,.78f,.14f,.78f,.86f,.22f,.86f,closed=true)),
            DirectorBody(.50f,.58f,.72f), rule = "剪影", keywords = listOf("夜景","剪影","逆光")),
        MoonDirectorTemplate("street-crossing", "斑马线动势", "街头",
            "等人物走进斑马线斜线，脚下留出前进方向的空间",
            listOf(path(.04f,.92f,.96f,.30f), path(.04f,.68f,.70f,.20f)),
            DirectorBody(.58f,.52f,.72f, DirectorBody.Variant.WALKING), rule = "斜线动势", keywords = listOf("街头","斑马线","行走")),
        MoonDirectorTemplate("street-waiting", "街角等待", "街头",
            "人物靠画面一侧站定，让街道和招牌讲完剩下的故事",
            listOf(path(.33f,.05f,.33f,.95f)),
            DirectorBody(.24f,.55f,.80f, DirectorBody.Variant.CONTRAPPOSTO), rule = "环境叙事", keywords = listOf("街头","街角","等待")),
        MoonDirectorTemplate("travel-landmark", "地标同框", "旅行",
            "人物在下三分之一，地标完整入镜，两者不要重叠",
            listOf(path(.05f,.62f,.95f,.62f), path(.62f,.08f,.62f,.62f)),
            DirectorBody(.34f,.74f,.44f), rule = "人景比例", keywords = listOf("旅行","地标","打卡")),
        MoonDirectorTemplate("cafe-window", "咖啡馆窗边", "人像",
            "坐在窗边让光从侧面进来，桌面留一角入镜",
            listOf(path(.72f,.05f,.72f,.95f), path(.05f,.80f,.95f,.80f)),
            DirectorBody(.42f,.58f,.68f, DirectorBody.Variant.SITTING), rule = "窗光坐姿", keywords = listOf("咖啡馆","窗边","坐姿")),
        MoonDirectorTemplate("sitting-steps", "台阶坐姿", "人像",
            "坐在台阶上双膝同屈、脚踩低一阶，视线略高于镜头",
            listOf(path(.08f,.72f,.92f,.72f), path(.08f,.86f,.92f,.86f)),
            DirectorBody(.50f,.56f,.74f, DirectorBody.Variant.SITTING), rule = "坐姿层次", keywords = listOf("坐姿","台阶")),
        MoonDirectorTemplate("walking-toward", "迎面走来", "人像",
            "朝镜头自然走来，步幅打开，衣摆和头发留给风",
            listOf(path(.50f,.06f,.50f,.94f)),
            DirectorBody(.50f,.54f,.84f, DirectorBody.Variant.WALKING), rule = "动态中轴", keywords = listOf("行走","动态","抓拍")),
        MoonDirectorTemplate("pet-low-angle", "宠物低机位", "宠物",
            "蹲到宠物眼睛高度，让它占画面下半，背景尽量干净",
            listOf(path(.24f,.52f,.76f,.52f,.76f,.90f,.24f,.90f,closed=true), path(.05f,.42f,.95f,.42f)),
            rule = "低机位", keywords = listOf("宠物","猫","狗")),
        MoonDirectorTemplate("child-eye-level", "儿童平视", "人像",
            "蹲下来与孩子平视，头顶留一掌空间，手边留活动余地",
            listOf(path(.06f,.30f,.94f,.30f)),
            DirectorBody(.50f,.62f,.58f), rule = "平视", keywords = listOf("儿童","孩子","亲子")),
    )
}
