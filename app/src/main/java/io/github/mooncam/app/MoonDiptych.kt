package io.github.mooncam.app

import android.content.Context

/**
 * 双格提示词单格切换：双格（上下）/ 单格·下（只要重构海报）/ 单格·上（只要原照调色）。
 * 模式全局持久化，提交冲洗时在 GradeRecipe.prompt() 里变换 direction。
 */
internal object MoonDiptych {
    enum class Mode { BOTH, LOWER, UPPER }

    @Volatile var mode: Mode = Mode.BOTH
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val saved = context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .getString("moon_diptych_mode", null)
        mode = runCatching { Mode.valueOf(saved ?: "BOTH") }.getOrDefault(Mode.BOTH)
    }

    fun save(context: Context, value: Mode) {
        mode = value
        loaded = true
        context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .edit().putString("moon_diptych_mode", value.name).apply()
    }

    /** 标准双格结构才支持单格：同时含「上半部分」与「下半部分」。 */
    fun supports(direction: String): Boolean =
        direction.contains("上半部分") && direction.contains("下半部分")

    fun isDiptychEntry(section: String?, direction: String): Boolean =
        section == "双格" || supports(direction)

    /** 按模式变换 direction；不支持切分或双格模式原样返回。 */
    fun transform(direction: String, value: Mode = mode): String {
        if (value == Mode.BOTH || !supports(direction)) return direction
        val upperStart = direction.indexOf("上半部分")
        val lowerStart = direction.indexOf("下半部分")
        if (upperStart < 0 || lowerStart <= upperStart) return direction
        fun stripLabel(text: String) = text.trim().trimStart('：', ':', ' ', '　')
        return when (value) {
            Mode.LOWER -> {
                val lower = stripLabel(direction.substring(lowerStart + "下半部分".length))
                    .replace("下半部分", "画面")
                    .replace("上半部分", "原照部分")
                "将上传图重构为单幅竖幅全幅海报，不要上下分格、不要保留原照格、不要二分构图。" +
                    "以下重构描述适用于整个画面：" + lower
            }
            Mode.UPPER -> {
                val upper = stripLabel(direction.substring(upperStart + "上半部分".length, lowerStart))
                    .trimEnd('；', ';', '。')
                "将上传图处理为单幅竖幅全幅照片，不要上下分格、不要二分构图。" +
                    upper + "。整幅画面即为最终成片，不添加海报重构、不添加文字。"
            }
            Mode.BOTH -> direction
        }
    }
}
