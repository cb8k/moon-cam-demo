package io.github.mooncam.app

/** Saved long-edge size for new AI Direct captures; independent of provider model and billing. */
internal enum class MoonAiDirectResolution(val longEdge: Int, val label: String) {
    ONE_K(1024, "1K"),
    TWO_K(2048, "2K"),
    FOUR_K(3840, "4K");

    companion object {
        const val PREF = "ai_direct_output_long_edge"

        fun fromLongEdge(longEdge: Int): MoonAiDirectResolution =
            entries.firstOrNull { it.longEdge == longEdge } ?: ONE_K
    }
}
