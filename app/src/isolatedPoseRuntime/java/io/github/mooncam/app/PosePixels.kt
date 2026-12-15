package io.github.mooncam.app
import android.os.Build
import android.os.Process
import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy
import kotlin.math.max
import kotlin.math.roundToInt

internal data class MoonPosePixels(val width: Int, val height: Int, val argb: IntArray)
internal object MoonPoseAbi {
        fun canUseRuntime(): Boolean {
            val arch = System.getProperty("os.arch", "").orEmpty().lowercase(java.util.Locale.ROOT)
            val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
            return when (arch) {
                "aarch64", "arm64" -> Process.is64Bit() && "arm64-v8a" in abis
                "arm", "armv7", "armv7l", "armv8l" -> !Process.is64Bit() && "armeabi-v7a" in abis
                "x86", "i386", "i686" -> !Process.is64Bit() && "x86" in abis
                "amd64","x86_64" -> Process.is64Bit() && "x86_64" in abis
                else -> false
            }
        }
}
internal fun ImageProxy.toBoundedPosePixels(maxEdge: Int, scratch: (Int) -> IntArray): MoonPosePixels? {
    val source = cropRect
    if (source.width() <= 1 || source.height() <= 1) return null
    if (source.left < 0 || source.top < 0 || source.right > width || source.bottom > height) return null
    val planes = planes.takeIf { it.size >= 3 } ?: return null
    val y = SafePlane(planes[0])
    val cb = SafePlane(planes[1])
    val cr = SafePlane(planes[2])
    val scale = minOf(1f, maxEdge.toFloat() / max(source.width(), source.height()))
    val sw = (source.width() * scale).roundToInt().coerceAtLeast(2)
    val sh = (source.height() * scale).roundToInt().coerceAtLeast(2)
    val angle = imageInfo.rotationDegrees
    if (angle != 0 && angle != 90 && angle != 180 && angle != 270) return null
    val rotateQuarter = angle == 90 || angle == 270
    val ow = if (rotateQuarter) sh else sw
    val oh = if (rotateQuarter) sw else sh
    val colors = scratch(ow * oh)
    for (row in 0 until oh) for (col in 0 until ow) {
        val ix = DirectorPoseFrameGeometry.sourceX(angle, sw, col, row)
        val iy = DirectorPoseFrameGeometry.sourceY(angle, sh, col, row)
        val sx = source.left + (2 * ix + 1) * source.width() / (2 * sw)
        val sy = source.top + (2 * iy + 1) * source.height() / (2 * sh)
        val yy = y.at(sx, sy) ?: return null
        val uu = cb.at(sx / 2, sy / 2) ?: return null
        val vv = cr.at(sx / 2, sy / 2) ?: return null
        val c = (yy - 16).coerceAtLeast(0)
        val d = uu - 128
        val e = vv - 128
        val r = ((298*c + 409*e + 128) shr 8).coerceIn(0,255)
        val g = ((298*c - 100*d - 208*e + 128) shr 8).coerceIn(0,255)
        val b = ((298*c + 516*d + 128) shr 8).coerceIn(0,255)
        colors[row * ow + col] = -0x1000000 or (r shl 16) or (g shl 8) or b
    }
    return MoonPosePixels(ow, oh, colors)
}

private class SafePlane(plane: ImageProxy.PlaneProxy) {
    private val pixels = plane.buffer
    private val start = pixels.position().toLong()
    private val limit = pixels.limit().toLong()
    private val row = plane.rowStride.toLong()
    private val col = plane.pixelStride.toLong()

    fun at(x: Int, y: Int): Int? {
        if (row <= 0L || col <= 0L) return null
        val p = start + y * row + x * col
        return if (p < start || p >= limit) null else pixels.get(p.toInt()).toInt() and 255
    }
}

/** Quarter-turn mapping on the sampled grid, independent of Android and the model. */
internal object DirectorPoseFrameGeometry {
    fun sourceX(angle: Int, sourceWidth: Int, col: Int, row: Int): Int = when (angle) {
        90 -> row
        180 -> sourceWidth - 1 - col
        270 -> sourceWidth - 1 - row
        else -> col
    }

    fun sourceY(angle: Int, sourceHeight: Int, col: Int, row: Int): Int = when (angle) {
        90 -> sourceHeight - 1 - col
        180 -> sourceHeight - 1 - row
        270 -> col
        else -> row
    }
}
