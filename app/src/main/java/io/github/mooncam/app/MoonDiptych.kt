package io.github.mooncam.app

import android.content.Context

/**
 * 双格提示词单格切换，只有两档：双格（原样）/ 单格（去掉原图那一半，
 * 把重构那一半做成完整单幅）。不区分上/下——原图那一半与原图无异，
 * 单独成片没有意义（Otto 2026-12-23）。
 * 模式全局持久化，提交冲洗时在 GradeRecipe.prompt() 里变换 direction。
 */
internal object MoonDiptych {
    enum class Mode { BOTH, SINGLE }

    @Volatile var mode: Mode = Mode.BOTH
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val saved = context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .getString("moon_diptych_mode", null)
        // 旧三档兼容：LOWER（旧单格）映射 SINGLE；UPPER 是原图那一半，
        // 与原图无异，映射回 BOTH，绝不映射成单格。其余未知值回 BOTH。
        mode = when (saved) {
            "SINGLE", "LOWER" -> Mode.SINGLE
            else -> Mode.BOTH
        }
    }

    fun save(context: Context, value: Mode) {
        mode = value
        loaded = true
        context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .edit().putString("moon_diptych_mode", value.name).apply()
    }

    /**
     * 标准双格结构才支持单格：原图段与重构段的标记成对出现且顺序正确
     * （标记措辞见 markerPairs，含各种写法变体）。防误判三道闸：
     * 1) 标记须在分句开头（前为标点/空白/开头），纯单格条目里的方位词
     *    不算；
     * 2) 原图段实质内容 >=10 字、重构段 >=40 字，半截描述不切；
     * 3) 主体跨越分界的拼贴（ml-va-0262）不可切。
     * 拿不准保持不支持，开关置灰按原文冲洗，绝不假支持。
     * 规则镜像自检：diptych-prompts/check-diptych-split.py（75 条实测）。
     */
    private val markerPairs = listOf(
        "上半部分" to "下半部分", "上半幅" to "下半幅", "上半" to "下半",
        "上层" to "下层", "上格" to "下格"
    )
    private val boundaryChars = setOf('。', '；', '：', '，', '、', '\n', ' ', '　', '（', '(', '「', '【')
    private val punctChars = setOf('。', '；', '：', '，', '、', '·', '…', '—', '-',
        '「', '」', '『', '』', '（', '）', '(', ')', '【', '】', '《', '》', '〈', '〉',
        '"', '\'', '“', '”', '‘', '’', ' ', '\t', '\n', '　')

    private data class Split(val origStart: Int, val origMarker: String,
        val reconStart: Int, val reconMarker: String)

    private fun substantive(text: String) = text.count { it !in punctChars }

    private fun markerPositions(direction: String, marker: String): List<Int> {
        val out = mutableListOf<Int>()
        var i = direction.indexOf(marker)
        while (i >= 0) {
            if (i == 0 || direction[i - 1] in boundaryChars) out += i
            i = direction.indexOf(marker, i + marker.length)
        }
        return out
    }

    private fun split(direction: String): Split? {
        if ("跨越上下分界" in direction || "跨上下分界" in direction) return null
        for ((orig, recon) in markerPairs) {
            for (u in markerPositions(direction, orig)) {
                for (l in markerPositions(direction, recon)) {
                    if (l <= u) continue
                    if (substantive(direction.substring(u + orig.length, l)) >= 10 &&
                        substantive(direction.substring(l + recon.length)) >= 40) {
                        return Split(u, orig, l, recon)
                    }
                }
            }
        }
        return null
    }

    fun supports(direction: String): Boolean = split(direction) != null

    fun isDiptychEntry(section: String?, direction: String): Boolean =
        section == "双格" || supports(direction)

    /**
     * 按模式变换 direction；不支持切分或双格模式原样返回。
     *
     * 单格不是截断：双格原提示词的重构段本身就是一套完整的重构描述
     * （构图、主体、文字排版、风格、禁止项俱全），单格把它修整衍生为
     * 独立完整的单幅海报提示词——细节全保留，只去掉双格框架措辞，
     * 补上单幅成片的画幅与成图指令。
     */
    fun transform(direction: String, value: Mode = mode): String {
        if (value == Mode.BOTH) return direction
        val parts = split(direction) ?: return direction
        fun stripLabel(text: String) = text.trim().trimStart('：', ':', ' ', '　')
        // 去掉一切双格框架措辞；空间方位词（画面上部/下半部/下半身）保留。
        fun deframe(text: String) = text
            .replace("二分构图海报", "海报")
            .replace("二分构图", "")
            .replace(Regex("上下两部分严格\\s*1:1[，,]?各占画面\\s*50%[。.]?"), "")
            .replace(Regex("上下严格\\s*1:1\\s*各\\s*50%[，,。.]?"), "")
            .replace("下半部分", "画面")
            .replace("上半部分", "原照")
            .replace(Regex("下半(?!身|部)"), "画面")
            .replace(Regex("上半(?!身|部)"), "原照")
            .replace("下层", "画面")
            .replace("上层", "原照")
            .replace("下格", "画面")
            .replace("上格", "原照")
            .replace("上下分格", "")
            .replace("上下分层", "")
            .replace("上下同一场景", "同一场景")
            .replace(Regex("两段分屏[：:]?"), "")
            .replace("原照格", "")
            .trim()
        val recon = deframe(stripLabel(
            direction.substring(parts.reconStart + parts.reconMarker.length)))
        return "以本次上传图为内容依据，只输出一幅完整的单幅海报成片。" +
            "不要上下分格、不要保留原照格、不要与原照拼贴对照，整幅画面就是下面这套重构设计本身：" +
            recon +
            "构图、主体尺度与位置、文字排版、色彩与风格严格按上述描述完整执行；" +
            "描述中指明的版式方向（横向/竖向）优先，未指明时采用竖幅海报比例；" +
            "原描述里为半幅画面预留的留白与文字区按整幅画面重新分配，保持同样的视觉层级与呼吸感，不要把设计压缩在画面的一半里。"
    }
}
