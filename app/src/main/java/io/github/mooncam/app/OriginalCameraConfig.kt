package io.github.mooncam.app

import android.util.Size
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy

/** CameraX configuration for the on-device shot. The AI service has its own independent quality setting. */
internal class OriginalCameraConfig(
    private val profile: OriginalCaptureProfile,
    private val useHighResolution: Boolean,
    private val device: DeviceTuning,
    private val require200: Boolean = false,
    private val stillWidthCap: Int? = null,
    private val forceMinLatency: Boolean = false
) {
    private fun resolution(preferHigher: Boolean, preferredWidth: Int?) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .apply {
            if (preferHigher) {
                setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            } else if (preferredWidth != null) {
                setResolutionStrategy(ResolutionStrategy(
                    Size(preferredWidth, preferredWidth * 3 / 4),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                ))
            }
        }
        .build()

    fun preview(targetRotation: Int): Preview = Preview.Builder()
        .setResolutionSelector(resolution(false, device.previewWidth))
        .setTargetRotation(targetRotation)
        .build()

    private fun ultraStill() = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
        .setResolutionFilter { sizes, _ -> sizes.filter { UltraResolution.is200(it.width, it.height) }
            .sortedBy { UltraResolution.pixelsAway(it.width, it.height) } }
        .build()

    fun capture(targetRotation: Int, flash: Int, withExtension: Boolean, ultraHdr: Boolean = false): ImageCapture = ImageCapture.Builder()
        .apply { if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
        .setCaptureMode(if (forceMinLatency ||
            profile.prefersMinLatency(require200, useHighResolution, withExtension)) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setJpegQuality(if (require200) 100 else profile.jpegQuality)
        .setResolutionSelector(if (require200) ultraStill() else resolution(useHighResolution && stillWidthCap == null, stillWidthCap ?: device.normalStillWidth))
        .setTargetRotation(targetRotation)
        .setFlashMode(flash)
        .build()
}
