package io.github.mooncam.app

internal object GalleryPaths {
    enum class Kind(val folder: String) {
        ORIGINAL("原片"), LOCAL("本地滤镜"), AI("AI冲洗")
    }
    const val ROOT = "Pictures/Moon-Cam-Test"
    fun relative(kind: Kind) = "$ROOT/${kind.folder}"
    fun classify(name: String) = when {
        name.startsWith("MOONCAM_ORIGINAL_") -> Kind.ORIGINAL
        name.startsWith("MOONCAM_LOCAL_") -> Kind.LOCAL
        else -> Kind.AI
    }
}
