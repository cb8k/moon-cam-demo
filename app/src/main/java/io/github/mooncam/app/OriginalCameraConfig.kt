package io.github.mooncam.app

import android.hardware.camera2.CaptureRequest
import android.util.Size
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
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

    /**
     * [zsl] zero-shutter-lag (caller verified CameraInfo.isZslSupported and
     * compat FULL; never combined with an OEM extension or RAW, which own
     * their own pipelines). [rawJpeg] simultaneous DNG+JPEG dual output
     * (caller verified the format is advertised). [tuneQuality] explicit
     * EDGE / NOISE_REDUCTION request options instead of HAL defaults:
     * before 2026-12-24 these were unset on every profile; now quality
     * profiles ask HIGH_QUALITY and latency profiles ask the ZSL variants.
     * Only set at compat FULL so the degrade ladder stays untouched.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun capture(
        targetRotation: Int, flash: Int, withExtension: Boolean,
        ultraHdr: Boolean = false, zsl: Boolean = false,
        rawJpeg: Boolean = false, tuneQuality: Boolean = false
    ): ImageCapture {
        val minLatency = forceMinLatency ||
            profile.prefersMinLatency(require200, useHighResolution, withExtension)
        val builder = ImageCapture.Builder()
            .apply {
                when {
                    rawJpeg -> setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                    ultraHdr -> setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                }
            }
            .setCaptureMode(when {
                zsl && !withExtension && !rawJpeg && !require200 ->
                    ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
                minLatency -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                else -> ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            })
            .setJpegQuality(if (require200) 100 else profile.jpegQuality)
            .setResolutionSelector(if (require200) ultraStill() else resolution(useHighResolution && stillWidthCap == null, stillWidthCap ?: device.normalStillWidth))
            .setTargetRotation(targetRotation)
            .setFlashMode(flash)
        if (tuneQuality && !withExtension && !require200) {
            val latency = minLatency || zsl
            Camera2Interop.Extender(builder)
                .setCaptureRequestOption(
                    CaptureRequest.EDGE_MODE,
                    if (latency) CaptureRequest.EDGE_MODE_ZERO_SHUTTER_LAG
                    else CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                .setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    if (latency) CaptureRequest.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG
                    else CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        }
        return builder.build()
    }
}
