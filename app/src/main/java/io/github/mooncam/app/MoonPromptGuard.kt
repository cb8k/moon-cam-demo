package io.github.mooncam.app

/** Applied at dispatch, never appended to the saved recipe or prompt history. */
internal object MoonPromptGuard {
    private const val MARKER = "[Moon finishing rules v2]"

    private val rules = """
            $MARKER
            图像质量：以服务实际允许的较高输出规格呈现，并保留原图支持的细节。不要伪造纹理、毛发或笔画；不要为了追求锐度消除配方指定的失焦、颗粒、平涂或抽象效果。
            人物一致性：人物以本次上传的待冲洗照片为准；保留可辨认的身份、脸型、五官比例、年龄感、表情、姿势和视线。仅在明确要求时改变指定项目，不套用风格参考中的人物身份，不强制在非人像画面添加人物。
            文字优先级：
            1. 明确要求无字时不要新增或重绘标题、字幕、Logo、水印或伪字。
            2. 原图中要求保留的可见文字保持原拼写、文字方向、笔画与原有合法透视，不重画、不翻译、不补造看不清的字符；若要改字，正文以用户明确给出的字符串为准，不得改字、漏字、变形、镜像或制造乱码。
            3. 只有配方明确要求且用户没有给出文字时，才可用一行简短、真实且可读的标题；若无法可靠呈现则留空。没有明确排字需求时不要添加文案、随机小字、装饰性伪字或水印。手写、套色和印刷错位只允许改变字的外观，不得损害字形识别。
        """.trimIndent()

    internal fun apply(base: String): String {
        val normalized = base.trimEnd()
        return if (normalized.endsWith(rules)) normalized else normalized + "\n\n" + rules
    }
}
