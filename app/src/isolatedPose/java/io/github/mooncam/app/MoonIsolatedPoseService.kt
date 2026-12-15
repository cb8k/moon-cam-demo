package io.github.mooncam.app

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Bound only while a supported pose guide is in use. No files, credentials, URLs, or photo metadata cross IPC. */
class MoonIsolatedPoseService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var inbox: Messenger
    private var engine: PoseLandmarker? = null
    private var lastStamp = 0L
    private var rejected = false
    private var loggedFirst = false
    private var scene: MoonSceneEngine? = null
    private var sceneReceiver: Messenger? = null
    private var sceneStamp: Long = 0L
    private val sceneTimeout = Runnable { answerScene(healthy = false) }
    private val hasSceneAsset by lazy {
        runCatching { assets.openFd(MoonSceneEngine.MODEL).use { it.declaredLength == MoonSceneEngine.MODEL_BYTES } }
            .getOrDefault(false)
    }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("MoonPoseNative").apply { start() }
        worker = Handler(thread.looper) { msg ->
            when (msg.what) {
                MoonPoseIpc.REQUEST -> process(msg)
                MoonSceneIpc.REQUEST -> processScene(msg)
            }
            true
        }
        inbox = Messenger(worker)
    }
    override fun onBind(intent: Intent): IBinder = inbox.binder

    private fun process(msg: Message) {
        val receiver = msg.replyTo ?: return
        val data = msg.data
        val stamp = data.getLong("stamp")
        val width = data.getInt("width")
        val height = data.getInt("height")
        val pixels = data.getIntArray("argb")
        val bounded = stamp > 0L && width in 2..MoonPoseIpc.MAX_EDGE && height in 2..MoonPoseIpc.MAX_EDGE &&
            pixels != null && pixels.size == width*height
        val allowed = checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED
        var healthy = !rejected && allowed && bounded
        var points: FloatArray? = null
        if (healthy && pixels != null) {
            try {
                val runtime = engine ?: createChecked().also { engine = it }
                val frame = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                try {
                    lastStamp = maxOf(lastStamp + 1, stamp)
                    val result = BitmapImageBuilder(frame).build().use { runtime.detectForVideo(it, lastStamp) }
                    val landmarks = result.landmarks().firstOrNull()?.takeIf { it.size == MoonPoseIpc.POINTS }
                    points = landmarks?.let { values ->
                        FloatArray(MoonPoseIpc.POINTS * 3).also { flat ->
                            values.forEachIndexed { i, v ->
                                flat[3*i] = v.x()
                                flat[3*i+1] = v.y()
                                flat[3*i+2] = minOf(v.visibility().orElse(0f), v.presence().orElse(0f))
                            }
                        }.takeIf { it.all(Float::isFinite) }
                    }
                    if (!loggedFirst) {
                        loggedFirst = true
                        Log.i("MoonIsolatedPose", "First isolated analysis completed; INTERNET denied")
                    }
                } finally { frame.recycle() }
            } catch (_: Exception) {
                healthy = false
            } catch (_: LinkageError) {
                healthy = false
            }
        }
        if (!healthy) {
            rejected = true
            Log.w("MoonIsolatedPose", "Isolated pose unavailable; returning to static guides")
        }
        val response = Message.obtain(null, MoonPoseIpc.RESULT).apply {
            this.data = Bundle().apply {
                putLong("stamp",stamp)
                putBoolean("healthy",healthy)
                points?.let { putFloatArray("points",it) }
            }
        }
        try { receiver.send(response) } catch (_: RemoteException) { }
    }

    /** Only unsigned/local builds containing the pinned scene asset may enter this path. */
    private fun processScene(message: Message) {
        val receiver = message.replyTo ?: return
        val data = message.data
        val stamp = data.getLong("stamp")
        val width = data.getInt("width")
        val height = data.getInt("height")
        val values = data.getIntArray("argb")
        if (!hasSceneAsset || checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_DENIED ||
            sceneReceiver != null || values == null || !MoonSceneIpc.valid(stamp, SystemClock.elapsedRealtime(), width, height, values.size)) {
            return sendScene(receiver, stamp, false, null)
        }
        var supplied: Bitmap? = null
        val runtime = scene ?: MoonSceneEngine(this) { event -> worker.post {
            when (event) {
                is MoonSceneEngine.Event.Stable -> if (event.frameAtMs == sceneStamp) answerScene(true, event.data)
                is MoonSceneEngine.Event.Sampled -> if (event.frameAtMs == sceneStamp) answerScene(true)
                MoonSceneEngine.Event.RuntimeUnavailable -> answerScene(false)
            }
        } }.also { scene = it }
        sceneReceiver = receiver
        sceneStamp = stamp
        val accepted = try {
            // Do not compete with the pose engine in the first isolated QA build.
            runtime.submit(stamp, pressure = engine != null) {
                Bitmap.createBitmap(values, width, height, Bitmap.Config.ARGB_8888).also { supplied = it }
            }
        } finally { supplied?.recycle() }
        if (accepted) worker.postDelayed(sceneTimeout, 2_000L) else answerScene(false)
    }

    private fun answerScene(healthy: Boolean, observation: MoonSceneObservation? = null) {
        val receiver = sceneReceiver ?: return
        sceneReceiver = null
        worker.removeCallbacks(sceneTimeout)
        sendScene(receiver, sceneStamp, healthy, observation)
        sceneStamp = 0L
    }

    private fun sendScene(receiver: Messenger, stamp: Long, healthy: Boolean, observation: MoonSceneObservation?) {
        val msg = Message.obtain(null, MoonSceneIpc.RESULT).apply {
            data = Bundle().apply {
                putLong("stamp", stamp)
                putBoolean("healthy", healthy)
                putBoolean("stable", observation != null)
                putStringArray("subjects", observation?.subjects?.keys?.map { it.name }?.toTypedArray() ?: emptyArray<String>())
                putInt("people", observation?.visiblePersonCount ?: 0)
            }
        }
        try { receiver.send(msg) } catch (_: RemoteException) { }
    }

    private fun createChecked(): PoseLandmarker {
        val model = "moon_pose/pose_landmarker_lite.task"
        // The isolated UID cannot write MediaPipe's asset shadow cache. Map the exact
        // uncompressed APK asset offset read-only and let the descriptor-owning stream close.
        val descriptor = assets.openFd(model)
        val start = descriptor.startOffset
        val length = descriptor.declaredLength
        val stream = try {
            check(start >= 0 && length == 5_777_746L) { "Unexpected local model asset extent" }
            descriptor.createInputStream()
        } catch (failure: Exception) {
            runCatching { descriptor.close() }
            throw failure
        }
        val mapped = stream.use { input ->
            input.channel.map(FileChannel.MapMode.READ_ONLY, start, length)
        }
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(mapped.asReadOnlyBuffer())
        check(sha.digest().joinToString("") { "%02x".format(it) } ==
            "59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a")
        val base = BaseOptions.builder().setModelAssetBuffer(mapped).setDelegate(Delegate.CPU).build()
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumPoses(1)
            .setMinPoseDetectionConfidence(.58f).setMinPosePresenceConfidence(.60f)
            .setMinTrackingConfidence(.55f).setOutputSegmentationMasks(false).build()
        return PoseLandmarker.createFromOptions(this, options)
    }

    override fun onDestroy() {
        worker.post {
            answerScene(false)
            scene?.close()
            scene = null
            try { engine?.close() } catch (_: RuntimeException) { } catch (_: LinkageError) { }
            engine = null
        }
        thread.quitSafely()
        super.onDestroy()
    }
}
