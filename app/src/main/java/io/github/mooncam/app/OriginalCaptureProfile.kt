package io.github.mooncam.app

internal enum class OriginalCaptureProfile(val label: String, val shortName: String) {
    AUTO("自动", "原片·自动"),
    PORTRAIT("人像", "原片·人像"),
    HDR("高动态", "原片·高动态"),
    DETAIL("高细节", "原片·细节"),
    LOW_LIGHT("弱光", "原片·弱光"),
    ACTION("抓拍", "原片·抓拍");

    val requestsHighResolution: Boolean get() = this == DETAIL
    // AUTO must stay on the plain CameraX pipeline: OEM AUTO/HDR extensions
    // (Flyme/Meizu 20 in particular) can accept takePicture and never call
    // back, latching the shutter busy forever. Extensions are opt-in via
    // the explicit PORTRAIT / LOW_LIGHT profiles only.
    val usesDeviceExtensions: Boolean get() = this == LOW_LIGHT || this == PORTRAIT
    val prioritizeSpeed: Boolean get() = this == ACTION
    val jpegQuality: Int get() = if (prioritizeSpeed) 97 else 100
    fun prefersMinLatency(require200: Boolean, highResolution: Boolean, withExtension: Boolean): Boolean =
        !require200 && !highResolution && !withExtension && (this == AUTO || this == ACTION)

    fun wantsNight(dim: Boolean): Boolean = this == LOW_LIGHT || this == AUTO && dim

    companion object {
        fun fromSaved(value: String?) = entries.firstOrNull { it.name == value } ?: AUTO

        /** Never upscale a preview, and never decode the full-size image just to show a tiny thumbnail. */
        fun previewDimensions(width: Int, height: Int, edge: Int): Pair<Int, Int> {
            require(width > 0 && height > 0 && edge > 0)
            val longest = maxOf(width, height)
            if (longest <= edge) return width to height
            return (width.toLong() * edge / longest).toInt().coerceAtLeast(1) to
                (height.toLong() * edge / longest).toInt().coerceAtLeast(1)
        }
    }
}
