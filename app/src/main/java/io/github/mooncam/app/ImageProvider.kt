package io.github.mooncam.app

enum class ImageProvider(val displayName: String, val endpoint: String?, val catalogNote: String = "") {
    LOCAL("仅拍照（不上传）", null),
    OPENAI("OpenAI · GPT Image 2.6", "https://api.openai.com/v1/images/edits"),
    OPENCODE("OpenCode Console", "https://opencode.ai/inference/openai/v1/images/edits"),
    SEEDREAM("火山方舟 · Seedream", "https://ark.cn-beijing.volces.com/api/v3/images/generations",
        "正式图像 API；高用 Flash，最高用 5.5"),
    QWEN("阿里云百炼 · Qwen-Image", "https://{workspace}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/images/generations",
        "这里接北京地域；需要 API Key 和业务空间 ID"),
    HUNYUAN("腾讯 TokenHub · 混元", "https://tokenhub.tencentmaas.com/v1/wand/hunyuan-image/v3-generation",
        "参考图生图 · Hy-Image 3.0"),
    BAIDU("百度千帆 · 图像编辑", "https://qianfan.baidubce.com/v2/images/edits",
        "使用千帆 API Key 调用 qwen-image-edit"),
    KLING("可灵 · 参考图生图", null, "仅目录：暂未接入任务提交、查询与结果保存"),
    MINIMAX("MiniMax · 图像", null, "仅目录：待验证参考图编辑与回传");

    internal val catalogName: String get() = when (this) {
        LOCAL -> "仅拍照"
        OPENAI -> "GPT Image 2.6"
        OPENCODE -> "OpenCode"
        SEEDREAM -> "Seedream"
        QWEN -> "Qwen-Image"
        HUNYUAN -> "混元"
        BAIDU -> "千帆图像编辑"
        KLING -> "可灵"
        MINIMAX -> "MiniMax"
    }

    // Old ledger entries recorded model IDs but did not record the key revision.
    internal fun matchesHistoricalModel(model: String?): Boolean {
        if (!canEdit || model == null) return false
        val prefix = if (this == OPENCODE) "opencode/" else ""
        return PhotoQuality.entries.any { model == prefix + editModel(it) }
    }

    val canEdit: Boolean get() = endpoint != null
    val isDomestic: Boolean get() = this in listOf(SEEDREAM, QWEN, HUNYUAN, BAIDU)
    internal val visionModel: String? get() = when (this) {
        OPENAI -> "gpt-4.1-mini"
        QWEN -> "qwen3-vl-plus"
        else -> null
    }
    val requiresWorkspace: Boolean get() = this == QWEN

    fun editModel(quality: PhotoQuality): String? = when (this) {
        LOCAL, KLING, MINIMAX -> null
        OPENAI -> if (quality == PhotoQuality.MAX) "gpt-image-2.6-sunburst" else "gpt-image-2.6-flare"
        OPENCODE -> "gpt-image-2.5-sunburst"
        SEEDREAM -> if (quality == PhotoQuality.MAX) "doubao-seedream-5-5-261028" else "doubao-seedream-5-0-flash-260915"
        QWEN -> if (quality == PhotoQuality.MAX) "qwen-image-3.0-pro" else "qwen-image-3.0"
        HUNYUAN -> "hy-image-v3"
        BAIDU -> "qwen-image-edit"
    }

    fun url(workspace: String? = null): String {
        val target = requireNotNull(endpoint)
        if (!requiresWorkspace) return target
        require(workspace != null && validWorkspaceId(workspace))
        return target.replace("{workspace}", workspace)
    }

    fun costNote(quality: PhotoQuality): String = when (this) {
        SEEDREAM -> if (quality == PhotoQuality.MAX) "¥0.28/张（单张参考、2K 档估算）" else "¥0.12/张（单张估算）"
        QWEN -> if (quality == PhotoQuality.MAX) "约 US$0.037/张（单张参考、1K）" else "约 US$0.028/张（单张参考、1K）"
        HUNYUAN, BAIDU -> "按供应商账单，当前未提供本机估算"
        else -> "以服务商账单为准"
    }

    companion object {
        private val workspaceIdPattern = Regex("(?i)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        fun validWorkspaceId(value: String) = workspaceIdPattern.matches(value)
        fun fromId(id: String?): ImageProvider = entries.firstOrNull { it.name == id } ?: OPENAI
    }
}
