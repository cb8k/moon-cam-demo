package io.github.mooncam.app

/** The filename conventions used by capture and the AI worker, including older builds. */
internal enum class PhotoKind(val label: String) {
    ORIGINAL("原片"),
    GENERATED("AI"),
    LOCAL("本地滤镜"),
    UNKNOWN("照片");

    companion object {
        private val result = Regex("^(MOONCAM|${MoonUpgradeCompat.PREVIOUS_PREFIX})_(AI_|(?:CL|BW|PT)_(?:HIGH|MAX)_)", RegexOption.IGNORE_CASE)
        fun of(displayName: String): PhotoKind = when {
            displayName.startsWith("MOONCAM_ORIGINAL_", ignoreCase = true) ||
                displayName.startsWith("${MoonUpgradeCompat.PREVIOUS_PREFIX}_ORIGINAL_", ignoreCase = true) -> ORIGINAL
            displayName.startsWith("MOONCAM_LOCAL_", ignoreCase = true) -> LOCAL
            result.containsMatchIn(displayName) -> GENERATED
            else -> UNKNOWN
        }
    }
}
