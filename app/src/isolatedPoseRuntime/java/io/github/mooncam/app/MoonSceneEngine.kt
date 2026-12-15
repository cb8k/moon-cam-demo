package io.github.mooncam.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional subject engine for the isolated MediaPipe service, never the app UI process.
 * Start a new instance only when explicitly enabled in Photo mode. Close on mode/background/camera session change.
 * supplyFrame constructs/borrows a pre-scaled upright bitmap only after admission; this engine owns/recycles its copy.
 * The only callback is on this worker: post to UI with the owning session token and drop stale results after close.
 */
internal class MoonSceneEngine(
    context: Context,
    intervalMs: Long = 1_400L,
    private val deliver: (Event) -> Unit,
) : AutoCloseable {
    sealed interface Event {
        /** changed=false refreshes expiry; do not redraw or reshuffle recommendations. */
        data class Stable(val data: MoonSceneObservation, val frameAtMs: Long, val changed: Boolean) : Event
        data class Sampled(val frameAtMs: Long) : Event
        data object RuntimeUnavailable : Event
    }
    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "moon-scene").apply { priority = Thread.MIN_PRIORITY } }
    private val period = intervalMs.coerceAtLeast(1_000L)
    private val gate = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val unavailable = AtomicBoolean()
    private val next = AtomicLong(0L)
    private var detector: ObjectDetector? = null // only on worker
    private val stability = MoonSceneStability()

    fun submit(
        frameAtMs: Long,
        /** Decline this frame if sharing would delay a pose submission or an interaction. */
        pressure: Boolean,
        supplyFrame: () -> Bitmap?,
    ): Boolean {
        if (closed.get() || unavailable.get() || pressure || Looper.myLooper() === Looper.getMainLooper()) return false
        val now = SystemClock.elapsedRealtime()
        if (frameAtMs < 0L || frameAtMs > now || now - frameAtMs > 700L || now < next.get() || !gate.compareAndSet(false, true)) return false
        var frame: Bitmap? = null
        var transferred = false
        try {
            if (closed.get() || now < next.get()) return false
            next.set(now + period)
            frame = supplyFrame()?.takeIf { !it.isRecycled && it.width in 2..320 && it.height in 2..320 }
                ?.copy(Bitmap.Config.ARGB_8888, false) ?: return false
            val owned = frame
            worker.execute { run(owned, frameAtMs) }
            transferred = true
            return true
        } catch (_: RejectedExecutionException) {
            return false
        } catch (_: Exception) {
            return false
        } finally {
            if (!transferred) { frame?.recycle(); gate.set(false) }
        }
    }

    private fun run(frame: Bitmap, frameAtMs: Long) {
        var event: Event? = null
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            if (closed.get()) return
            val task = detector ?: create().also { detector = it }
            if (SystemClock.elapsedRealtime() - frameAtMs > 700L || closed.get()) return
            val result = BitmapImageBuilder(frame).build().use { task.detect(it) }
            if (SystemClock.elapsedRealtime() - frameAtMs > 700L || closed.get()) return
            val observations = result.detections().mapNotNull { hit ->
                val label = hit.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
                val rect = hit.boundingBox()
                MoonSceneDetection(label.categoryName(), label.score(), MoonSceneBox(
                    (rect.left / frame.width).coerceIn(0f, 1f),
                    (rect.top / frame.height).coerceIn(0f, 1f),
                    (rect.right / frame.width).coerceIn(0f, 1f),
                    (rect.bottom / frame.height).coerceIn(0f, 1f)
                ))
            }
            event = stability.accept(frameAtMs, MoonScenePolicy.observe(observations))?.let { Event.Stable(it.observation, frameAtMs, it.changed) } ?: Event.Sampled(frameAtMs)
        } catch (_: Exception) {
            unavailable.set(true); release(); event = Event.RuntimeUnavailable
        } catch (_: LinkageError) {
            unavailable.set(true); release(); event = Event.RuntimeUnavailable
        } finally {
            frame.recycle()
            gate.set(false)
        }
        if (!closed.get()) event?.let(deliver)
    }

    private fun create(): ObjectDetector {
        check(app.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        // An isolated UID cannot copy assets into app cache. Pin and mmap the uncompressed APK extent.
        val descriptor = app.assets.openFd(MODEL)
        val start = descriptor.startOffset
        val length = descriptor.declaredLength
        val stream = try {
            check(start >= 0 && length == MODEL_BYTES)
            descriptor.createInputStream()
        } catch (failure: Exception) {
            runCatching { descriptor.close() }
            throw failure
        }
        val mapped = stream.use { it.channel.map(FileChannel.MapMode.READ_ONLY, start, length) }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(mapped.asReadOnlyBuffer())
        check(digest.digest().joinToString("") { "%02x".format(it) } == MODEL_SHA256)
        return ObjectDetector.createFromOptions(app, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(mapped).setDelegate(Delegate.CPU).build())
            .setRunningMode(RunningMode.IMAGE)
            .setScoreThreshold(.60f)
            .setMaxResults(12)
            .setCategoryAllowlist(MoonScenePolicy.allowlist)
            .build())
    }

    private fun release() {
        try { detector?.close() } catch (_: RuntimeException) { } catch (_: LinkageError) { }
        finally { detector = null }
    }

    /** Does not wait on the UI thread. In-flight synchronous native work may finish; no new work accepted. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.execute { release() }
        worker.shutdown()
    }

    companion object {
        const val MODEL = "moon_scene/efficientdet_lite0_int8.tflite"
        const val MODEL_BYTES = 4_602_795L
        const val MODEL_SHA256 = "0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb"
    }
}
