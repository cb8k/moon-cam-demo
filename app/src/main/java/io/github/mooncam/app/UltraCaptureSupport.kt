package io.github.mooncam.app

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Size
import java.util.Locale

internal data class UltraCaptureSupport(
    val cameraId: String,
    val jpeg: Size,
    val maxPixelMode: Boolean,
    val preview: Size?,
    val sensorRotation: Int
) {
    /** Only public camera-reported capabilities, not manufacturer advertising or private modes. */
    data class Inspection(val support: UltraCaptureSupport?, val regular: Size?, val maximum: Size?, val reason: String) {
        fun summary(): String {
            fun describe(size: Size?) = size?.let {
                val mp = it.width.toLong() * it.height / 1_000_000.0
                "${it.width} × ${it.height}（${String.format(Locale.US, "%.1f", mp)} MP）"
            } ?: "未提供"
            return "常规 JPEG 最大：${describe(regular)}\n最大分辨率 JPEG：${describe(maximum)}\n\n$reason"
        }
    }
    companion object {
        fun inspect(context: Context, cameraId: String): Inspection = runCatching {
            val manager = context.getSystemService(CameraManager::class.java)
            val c = manager.getCameraCharacteristics(cameraId)
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK)
                return Inspection(null, null, null, "当前不是后置主摄。")
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return Inspection(null, null, null, "系统未提供常规 JPEG 能力表。")
            val rotation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val ordinary = map.getOutputSizes(ImageFormat.JPEG).orEmpty().toList() +
                map.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty()
            val regularMax = ordinary.maxByOrNull { it.area() }
            val maxMap = if (Build.VERSION.SDK_INT >= 31)
                c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION) else null
            val maximum = maxMap?.getOutputSizes(ImageFormat.JPEG).orEmpty().toList()
            val maxJpeg = maximum.maxByOrNull { it.area() }
            val normal = ordinary.find200()
            if (normal != null)
                return Inspection(UltraCaptureSupport(cameraId, normal, false, null, rotation),
                    regularMax, maxJpeg, "系统提供 200 MP JPEG，可用常规拍摄接口尝试。")
            val jpeg = maximum.find200()
                ?: return Inspection(null, regularMax, maxJpeg, "公开 JPEG 能力表没有约 2 亿像素的输出。")
            if (Build.VERSION.SDK_INT < 31 ||
                c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR
                ) != true) return Inspection(null, regularMax, maxJpeg, "系统没有开放最大分辨率传感器模式。")
            val preview = (map.getOutputSizes(ImageFormat.PRIVATE).orEmpty().toList() +
                map.getOutputSizes(SurfaceTexture::class.java).orEmpty()).distinct()
                .filter { it.area() in 76_800L..2_073_600L }
                .minByOrNull { kotlin.math.abs(it.area() - 460_800L) }
                ?: return Inspection(null, regularMax, maxJpeg, "有 200 MP JPEG，但未提供可用于拍前测光的预览尺寸。")
            Inspection(UltraCaptureSupport(cameraId, jpeg, true, preview, rotation), regularMax, maxJpeg,
                "系统提供最大分辨率 JPEG，可尝试单张 200 MP 拍摄；能否组合预览需实际拍摄验证。")
        }.getOrElse { Inspection(null, null, null, "未能读取当前设备的公开相机能力。") }

        private fun Size.area() = width.toLong() * height
        private fun List<Size>.find200() = filter { UltraResolution.is200(it.width, it.height) }
            .minByOrNull { UltraResolution.pixelsAway(it.width, it.height) }
    }
}
