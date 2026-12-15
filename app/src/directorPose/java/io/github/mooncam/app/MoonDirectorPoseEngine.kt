package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.os.Build
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Opt-in native pose backend. No network, photo persistence, or capture side effects.
 * Call only on the CameraX analysis executor with a current, unclosed YUV_420_888 frame.
 * The caller owns [ImageProxy.close]. Never infer from the return value of a skipped frame.
 */
internal class MoonDirectorPoseEngine(
    context: Context,
    intervalMs: Long = 500L,
    private val maxAnalysisEdge: Int = 256,
) : AutoCloseable {
    data class Landmark(
        val index: Int,
        val x: Float,
        val y: Float,
        val z: Float,
        val visibility: Float?,
        val presence: Float?,
    ) {
        /** null means not reported, not 100% confidence. */
        val confidence: Float? get() = when {
            visibility == null -> presence
            presence == null -> visibility
            else -> minOf(visibility, presence)
        }
        val insideCrop: Boolean get() = x in 0f..1f && y in 0f..1f
    }

    sealed interface Result {
        /** Coordinates normalized to this upright analysis crop, optionally mirrored once. */
        data class Detected(val landmarks: List<Landmark>, val timestampMs: Long) : Result
        data class None(val timestampMs: Long) : Result
        data class Unavailable(val reason: Reason) : Result
        data object Skipped : Result
    }

    enum class Reason { ABI, MODEL_OR_RUNTIME, FRAME_FORMAT, INVALID_FRAME, CLOSED }

    private val app = context.applicationContext
    private val minimumIntervalMs = intervalMs.coerceAtLeast(280L)
    private var task: PoseLandmarker? = null
    private var permanentlyUnavailable = false
    private var isClosed = false
    private var nextAtMs = Long.MIN_VALUE
    private var lastTimestamp = Long.MIN_VALUE

    @Synchronized
    fun analyze(frame: ImageProxy, mirrorForPreview: Boolean = false): Result {
        if (isClosed) return Result.Unavailable(Reason.CLOSED)
        // Prevent JNI acquisition and synchronous inference on the UI thread.
        if (Looper.myLooper() === Looper.getMainLooper()) return Result.Skipped
        if (!canUseRuntime()) return Result.Unavailable(Reason.ABI)
        if (permanentlyUnavailable) return Result.Unavailable(Reason.MODEL_OR_RUNTIME)
        val now = SystemClock.elapsedRealtime()
        if (now < nextAtMs) return Result.Skipped
        nextAtMs = now + minimumIntervalMs
        if (frame.format != ImageFormat.YUV_420_888) return Result.Unavailable(Reason.FRAME_FORMAT)
        val bitmap = try {
            frame.asSmallUprightBitmap(maxAnalysisEdge.coerceIn(128, 288))
        } catch (_: RuntimeException) {
            null
        } ?: return Result.Unavailable(Reason.INVALID_FRAME)
        try {
            val engine = task ?: create().also { task = it }
            val stamp = max(now, lastTimestamp + 1L)
            lastTimestamp = stamp
            val result = BitmapImageBuilder(bitmap).build().use { engine.detectForVideo(it, stamp) }
            val pose = result.landmarks().firstOrNull()?.takeIf { it.size == 33 } ?: return Result.None(stamp)
            val adapted = pose.mapIndexed { index, l ->
                Landmark(index, if (mirrorForPreview) 1f - l.x() else l.x(), l.y(), l.z(),
                    l.visibility().orElse(null)?.takeIf { it.isFinite() && it in 0f..1f },
                    l.presence().orElse(null)?.takeIf { it.isFinite() && it in 0f..1f })
            }
            if (adapted.any { !it.x.isFinite() || !it.y.isFinite() || !it.z.isFinite() }) {
                return Result.None(stamp)
            }
            return Result.Detected(adapted, stamp)
        } catch (_: RuntimeException) {
            return disable()
        } catch (_: LinkageError) {
            return disable()
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun create(): PoseLandmarker {
        val base = BaseOptions.builder().setModelAssetPath(MODEL_ASSET).setDelegate(Delegate.CPU).build()
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(.58f)
            .setMinPosePresenceConfidence(.60f)
            .setMinTrackingConfidence(.55f)
            .setOutputSegmentationMasks(false)
            .build()
        return PoseLandmarker.createFromOptions(app, options)
    }

    private fun disable(): Result.Unavailable {
        permanentlyUnavailable = true
        releaseTask()
        return Result.Unavailable(Reason.MODEL_OR_RUNTIME)
    }

    private fun releaseTask() {
        val engine = task
        task = null
        try { engine?.close() } catch (_: RuntimeException) { } catch (_: LinkageError) { }
    }

    /** Schedule closure off the UI thread as it may wait for an already-started frame. */
    @Synchronized
    override fun close() {
        isClosed = true
        releaseTask()
    }

    companion object {
        const val MODEL_ASSET = "pose_landmarker_lite.task"
        const val MODEL_SHA256 = "59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a"

        /** 0.10.35 tasks-core ships JNI for arm64, armv7, x86, and x86_64. */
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
}

private fun ImageProxy.asSmallUprightBitmap(maxEdge: Int): Bitmap? {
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
    val colors = IntArray(ow * oh)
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
    return Bitmap.createBitmap(colors, ow, oh, Bitmap.Config.ARGB_8888)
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
