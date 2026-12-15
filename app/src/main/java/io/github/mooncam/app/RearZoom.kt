package io.github.mooncam.app

internal object RearZoom {
    const val WIDE = 1f
    const val THREE = 3f
    fun isUltra(effective: Float) = effective in 0.25f..<0.95f
    fun needsNativeUltraWhenExtensionLimits(advertisedMin: Float, activeMin: Float, extensionActive: Boolean): Boolean =
        extensionActive && isUltra(advertisedMin) && activeMin.isFinite() && activeMin > advertisedMin + .025f

    fun isNearThree(effective: Float) = effective in 2.65f..3.10f

    fun cameraRatio(effective: Float, intrinsic: Float, min: Float, max: Float): Float? {
        if (!effective.isFinite() || !intrinsic.isFinite() || intrinsic <= 0f || min <= 0f || max < min) return null
        val local = effective / intrinsic
        if (local < min - 0.02f || local > max + 0.02f) return null
        return local.coerceIn(min, max)
    }
}
