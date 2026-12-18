package io.github.mooncam.app

/**
 * Viral face-first compositions (2026-12-17, Otto picked): exaggerated,
 * widely-shared poses that can be shot anywhere daily, face visible with
 * clear expression/gaze. Landmark/forced-perspective scenes (leaning tower,
 * pinching the sun, holding buildings) and back/silhouette-only poses were
 * deliberately dropped. Lines live in MoonDirectorPracticalGuides and carry
 * facial lines (face arc, brows, eyes, nose, mouth, gaze) - not body only.
 * Inspiration: influencer / viral pose cases, original geometry only.
 */
internal object MoonDirectorViralGuides {
    val entries = listOf(
        MoonDirectorTemplate("viral-peek-fingers", "指缝偷看", "自拍",
            "双手遮住大半张脸，从指缝里看镜头，眼睛是主角",
            body = DirectorBody(.50f, .55f, .70f, DirectorBody.Variant.PORTRAIT),
            rule = "指缝露眼", keywords = listOf("遮脸", "偷看", "自拍", "表情")),
        MoonDirectorTemplate("viral-mirror-duo", "镜面双人", "自拍",
            "站在镜子边，真实的脸和镜里的脸同框，两张脸都看向镜头",
            body = DirectorBody(.34f, .55f, .72f, DirectorBody.Variant.PORTRAIT),
            rule = "真脸与镜像", keywords = listOf("镜子", "双人", "自拍")),
        MoonDirectorTemplate("viral-rain-glass", "雨玻璃贴手", "人像",
            "隔着带雨点的玻璃看镜头，一只手轻贴玻璃",
            body = DirectorBody(.44f, .58f, .70f, DirectorBody.Variant.PORTRAIT),
            rule = "雨点与眼神", keywords = listOf("雨", "玻璃", "情绪")),
        MoonDirectorTemplate("viral-blinds-shadow", "百叶窗影", "人像",
            "让百叶窗影条斜过脸，影条避开眼睛",
            body = DirectorBody(.50f, .60f, .72f, DirectorBody.Variant.PORTRAIT),
            rule = "影条不压眼", keywords = listOf("百叶窗", "光影", "人像")),
        MoonDirectorTemplate("viral-spin-skirt", "旋转回眸", "他拍",
            "转一圈裙摆飞起来，脸回头看镜头",
            body = DirectorBody(.50f, .55f, .84f),
            rule = "裙摆与回眸", keywords = listOf("旋转", "裙摆", "动态")),
        MoonDirectorTemplate("viral-jump-split", "跳跃定格", "他拍",
            "跳起来双腿打开、双臂向两侧展开，脸正对镜头笑",
            body = DirectorBody(.50f, .50f, .80f),
            rule = "腾空表情", keywords = listOf("跳跃", "定格", "活力")),
        MoonDirectorTemplate("viral-wall-gravity", "墙面重力", "他拍",
            "侧躺在地面、脚蹬墙面装作站在墙上，脸转向镜头",
            body = DirectorBody(.50f, .48f, .70f),
            rule = "重力翻转", keywords = listOf("墙面", "翻转", "趣味")),
        MoonDirectorTemplate("viral-wide-shoe", "广角巨鞋", "他拍",
            "低机位广角，一只脚伸向镜头变大，脸在上方看镜头",
            body = DirectorBody(.50f, .48f, .76f),
            rule = "近大远小", keywords = listOf("广角", "低机位", "夸张")),
    )
}
