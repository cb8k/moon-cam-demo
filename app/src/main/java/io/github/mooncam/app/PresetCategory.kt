package io.github.mooncam.app

enum class PresetCategory(val id: String, val label: String, val creative: Boolean, val hint: String) {
    QUALITY("quality", "画质优化", false, "降噪、清晰度、细节恢复；尽量不改色彩和内容"),
    COLOR("color", "调色", false, "只改色彩、光比和明暗；保留原有内容"),
    STYLE("style", "创意 · 风格化", true, "按媒介或视觉风格重构照片"),
    ARTIST("artist", "创意 · 艺术家参考", true, "借鉴具名艺术家的用色、构图或笔触，不加签名"),
    LAYOUT("layout", "创意 · 海报与拼贴", true, "按版式重新组织主体、留白和元素");

    companion object {
        fun byId(id: String): PresetCategory? = entries.firstOrNull { it.id == id }

        // cn.8 and older stored just a Boolean. Keep their behavior unchanged.
        fun read(id: String, creative: Boolean): PresetCategory =
            byId(id)?.takeIf { it.creative == creative } ?: if (creative) STYLE else COLOR
    }
}
