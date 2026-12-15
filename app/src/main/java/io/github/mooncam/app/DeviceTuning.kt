package io.github.mooncam.app

import java.util.Locale

/** Non-invasive CameraX preferences, not hard-coded camera IDs or advertised sensor modes. */
internal enum class DeviceTuning(
    val label: String,
    val zoomShortcut: Float,
    val previewWidth: Int? = null,
    val normalStillWidth: Int? = null
) {
    GENERIC("通用", 3f),
    MEIZU_20("魅族 20", 3f, previewWidth = 1440),
    GALAXY_S25_EDGE("三星 Galaxy S25 Edge", 2f, previewWidth = 1920, normalStillWidth = 4096),
    VIVO_X300("vivo X300", 3f, previewWidth = 1440, normalStillWidth = 4096);

    /** Prefer a real, exposed lens near the requested framing when any device actually has one. */
    fun isNearbyLens(intrinsic: Float) =
        intrinsic.isFinite() && intrinsic >= zoomShortcut * 0.88f && intrinsic <= zoomShortcut * 1.035f

    fun hasShortcut(exposedLens: Boolean, maxLogicalZoom: Float) =
        exposedLens || maxLogicalZoom.isFinite() && maxLogicalZoom >= zoomShortcut

    fun shortcutLabel() = "${zoomShortcut.toInt()}×"

    companion object {
        private val samsungEdgeCode = Regex("SMS937[A-Z0-9]*")
        private fun normalized(value: String) =
            value.trim().uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }

        fun detect(manufacturer: String, brand: String, model: String): DeviceTuning {
            val maker = listOf(manufacturer, brand).map(::normalized)
            val code = normalized(model)
            if ("SAMSUNG" in maker && (samsungEdgeCode.matches(code) || code in setOf("GALAXYS25EDGE", "S25EDGE"))) {
                return GALAXY_S25_EDGE
            }
            if (maker.any { it == "MEIZU" || it == "MEIZUTECHNOLOGY" } && code in setOf("MEIZU20", "M381Q")) {
                return MEIZU_20
            }
            if (maker.any { it == "VIVO" || it.startsWith("VIVOMOBILE") } &&
                code in setOf("VIVOX300", "X300", "V2509A", "V2515")) return VIVO_X300
            return GENERIC
        }

        fun selected(saved: String?, detected: DeviceTuning) = entries.firstOrNull { it.name == saved } ?: detected
    }
}
