package io.github.mooncam.app

/** Applied at dispatch, never appended to the saved recipe or prompt history. */
internal object MoonPromptGuard {
    private const val MARKER = "[Moon finishing rules v3]"

    private val rules = """
            $MARKER
            图像质量：以服务实际允许的较高输出规格呈现，并保留原图支持的细节。不要伪造纹理、毛发或笔画；不要为了追求锐度消除配方指定的失焦、颗粒、平涂或抽象效果。
            人脸一致性（最高优先级）：人物以本次上传的待冲洗照片为准，逐人保留身份、脸型、五官比例与间距、眼睛形状、鼻唇形态、痣与疤痕、发型发色、年龄感、表情、姿势和视线；人数不变，不增减、不合并、不把多人修成同一张脸。禁止换脸、美颜磨皮、瘦脸大眼、改变年龄或性别特征。风格化只改变媒介与笔触，脸仍须一眼认出是同一个人。仅在用户明确要求时改变指定项目，不套用风格参考中的人物身份，不强制在非人像画面添加人物。
            文字一致性（最高优先级）：原图中的招牌、包装、书页、屏幕等可见文字逐字保留原拼写、字形、方向与位置；看不清的字保持原样模糊，禁止猜字、补字、翻译、镜像或重绘成伪字。
            文字优先级：
            1. 明确要求无字时不要新增或重绘标题、字幕、Logo、水印或伪字。
            2. 原图中要求保留的可见文字保持原拼写、文字方向、笔画与原有合法透视，不重画、不翻译、不补造看不清的字符；若要改字，正文以用户明确给出的字符串为准，不得改字、漏字、变形、镜像或制造乱码。
            3. 只有配方明确要求且用户没有给出文字时，才可用一行简短、真实且可读的标题；若无法可靠呈现则留空。没有明确排字需求时不要添加文案、随机小字、装饰性伪字或水印。手写、套色和印刷错位只允许改变字的外观，不得损害字形识别。
        """.trimIndent()

    /**
     * 云端包带 guard 时用云端锁定段（包在启动/store 初始化时从缓存载入单例，
     * 刷新后自动生效）；无包或包里没 guard 时回退内置 v3。
     */
    private fun activeRules(): String =
        MoonPromptPack.currentOrNull()?.guard?.takeIf { it.isNotBlank() } ?: rules

    internal fun apply(base: String): String {
        val normalized = base.trimEnd()
        val active = activeRules()
        // 已带任一版锁定段（内置或云端）都不重复叠加。
        if (normalized.endsWith(active) || normalized.endsWith(rules)) return normalized
        return normalized + "\n\n" + active
    }
}
