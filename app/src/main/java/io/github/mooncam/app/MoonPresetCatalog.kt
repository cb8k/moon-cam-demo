package io.github.mooncam.app

internal object MoonPresetCatalog {
    private fun preset(id: String, title: String, category: PresetCategory, direction: String) =
        GradePreset(id, GradeRecipe(title, direction, category.creative, category))

    val all = listOf(
        preset("quality_night_noise", "夜景轻降噪", PresetCategory.QUALITY,
            "去除暗部彩噪和零散亮点，保留夜景该有的暗调与细小颗粒。不要提亮成白天，不要光晕、蜡面或生成原来没有的细节。"),
        preset("quality_motion", "轻微虚焦修整", PresetCategory.QUALITY,
            "只修整轻微发虚的真实边缘，局部微调清晰度。无法判断的眼睛、字样和纹理保持模糊，禁止补绘。不要改曝光或构图。"),
        preset("quality_clean", "压缩痕迹清理", PresetCategory.QUALITY,
            "降低 JPEG 色块、边缘振铃和斑驳噪声，保持色彩与曝光，留住原有细小纹理。不要涂抹边界，不要创造新细节。"),
        preset("quality_skin", "人像质感保全", PresetCategory.QUALITY,
            "只清理肤色区域的数码彩噪，保留毛孔、细纹、痣和原始妆容。边缘保持自然，不磨皮、不美颜、不锐化眼睛。"),
        preset("color_moonlight", "月光放映室 · 冷幕暖肤", PresetCategory.COLOR,
            "环境保留安静的青灰冷调，肤色微暖不橙；高光有纸白过渡，黑位不抬成灰，不加光斑与颗粒。"),
        preset("color_stage_led", "舞台 LED · 保蓝压紫", PresetCategory.COLOR,
            "蓝色舞台气氛保留，局部抑制溢出的品红和紫色。护住高光，保证肤色与背景有区分，暗处保留层次。"),
        preset("color_rain", "雨后城市 · 雾青灰", PresetCategory.COLOR,
            "压低鲜艳绿和高饱和红，让湿地反光保持微冷，灰色有层次，避免整体偏青。保留现场亮度关系。"),
        preset("color_tungsten", "钨丝灯 · 暖夜", PresetCategory.COLOR,
            "保留暖光氛围，矫正肤色和纸白的极端黄橙，阴影保持中性，避免黄雾和过重暖滤镜。"),
        preset("color_film_muted", "柔灰胶片 · 低饱和", PresetCategory.COLOR,
            "柔化高光阶调和过强饱和度，保留肤色暖感，暗部保留灰阶但不要泛灰。不增加颗粒、漏光或柔焦。"),
        preset("style_naive", "稚拙手工招贴", PresetCategory.STYLE,
            "把场景提炼为稚拙而不幼稚的独立艺术插画，用略歪线条、手剪轮廓和克制色面，保留主体姿态；不仿模板，不加假字或水印。"),
        preset("style_riso", "错版孔版印刷", PresetCategory.STYLE,
            "用至多三种专色把照片重绘成孔版印刷插画，可见网点、纸纤维和局部轻微错位，保留原照的视线走向。画面不要变成照片叠滤镜。"),
        preset("style_woodcut", "两色木刻", PresetCategory.STYLE,
            "以粗细刀痕和大面积墨色负形重绘；主体轮廓可识别，限制黑墨与单一暖红，留出透气纸白，不用灰色渐变。"),
        preset("artist_hokusai", "葛饰北斋 · 浮世绘线色", PresetCategory.ARTIST,
            "参考葛饰北斋版画的流动轮廓、分块套色和米白纸面。取原照特有的姿态与空间关系，不套用现成海浪，不写签名、题跋或印章。"),
        preset("artist_monet", "莫奈 · 反光与碎笔触", PresetCategory.ARTIST,
            "观察原照里的光源与反射，以印象派短碎色笔和冷暖并置转译空气感。保留场景识别点，不添加睡莲、签名或临摹构图。"),
        preset("artist_matisse", "马蒂斯 · 剪纸形体", PresetCategory.ARTIST,
            "把原照中的动作和主要外形转为剪纸块面，色彩明快而节制，轮廓有手剪微颤，刻意留白；不复制具体作品，不署名。"),
        preset("artist_klee", "保罗·克利 · 线与色面", PresetCategory.ARTIST,
            "以游走细线、透明叠色和儿童画般的节奏抽象重构原照。保留主体的空间朝向而非写实画面。不写签名，不复制现成作品。"),
        preset("layout_album", "独立专辑封面 · 1:1 构图", PresetCategory.LAYOUT,
            "按正方形内的视觉中心设计单张独立音乐封面。取照片最重要的一个轮廓，缩小主体，留出宽松负空间，无文字、无厂牌和无装饰边框。"),
        preset("layout_contact", "胶片接触印样", PresetCategory.LAYOUT,
            "从原照重新构图出三张连续感的近景切片，像一条胶片接触印样。分格等宽，不新增人物、故事或时间标记，不加文字和水印。")
    )
}
