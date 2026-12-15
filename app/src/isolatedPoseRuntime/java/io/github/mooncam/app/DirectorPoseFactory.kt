package io.github.mooncam.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.SystemClock
import android.os.RemoteException
import androidx.camera.core.ImageProxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object MoonPoseIpc {
    const val REQUEST = 1
    const val RESULT = 2
    const val MAX_EDGE = 256
    const val POINTS = 33
}

internal object DirectorPoseFactory {
    val available get() = MoonPoseAbi.canUseRuntime()
    fun create(context: Context): DirectorPoseBackend = MoonBoundPose(context.applicationContext)
}

private class MoonBoundPose(private val context: Context) : DirectorPoseBackend {
    private data class Pending(val stamp: Long, val frame: DirectorPoseFrame,
                               val callback: (DirectorPoseFrame) -> Unit)
    private val pending = AtomicReference<Pending?>()
    private val closed = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var remote: Messenger? = null
    private val power = context.getSystemService(PowerManager::class.java)
    @Volatile private var heat = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
    @Volatile private var latencyMs = 0L
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { state -> heat = state }
    private val listening = try { power?.addThermalStatusListener(context.mainExecutor, thermalListener); power != null }
        catch (_: RuntimeException) { false }
    // Analyzer alone owns this scratch buffer. Binder parcels a copy before send returns.
    private var scratch = IntArray(0)
    private var lastFrameMs = Long.MIN_VALUE
    private val reply = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == MoonPoseIpc.RESULT) {
            val job = pending.get()
            if (job != null && msg.data.getLong("stamp") == job.stamp &&
                pending.compareAndSet(job, null) && !closed.get()) {
                val packed = msg.data.getFloatArray("points")
                val valid = packed?.takeIf { it.size == MoonPoseIpc.POINTS * 3 && it.all(Float::isFinite) }
                val joints = valid?.let { a -> List(MoonPoseIpc.POINTS) { i ->
                    DirectorLiveJoint(a[3*i], a[3*i+1], a[3*i+2].coerceIn(0f,1f))
                } }
                if (msg.data.getBoolean("healthy")) {
                    latencyMs = (SystemClock.elapsedRealtime() - job.stamp).coerceAtLeast(0)
                    if (heat < PowerManager.THERMAL_STATUS_SEVERE) job.callback(job.frame.copy(uprightJoints = joints))
                } else {
                    // Fail closed: never retry the model on Moon's network-enabled main process.
                    close()
                }
            }
        }
        true
    })
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!closed.get()) remote = Messenger(binder)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            remote = null
            pending.set(null)
        }
        override fun onBindingDied(name: ComponentName) { close() }
        override fun onNullBinding(name: ComponentName) { close() }
    }
    private val bound = try {
        context.bindService(Intent(context, MoonIsolatedPoseService::class.java), connection, Context.BIND_AUTO_CREATE)
    } catch (_: RuntimeException) { false }

    override fun submit(frame: ImageProxy, startedMs: Long, callback: (DirectorPoseFrame) -> Unit) {
        val service = remote ?: return
        if (closed.get() || pending.get() != null || frame.format != ImageFormat.YUV_420_888) return
        val interval = MoonPoseCadence.intervalMs(heat, latencyMs) ?: return
        if (lastFrameMs != Long.MIN_VALUE && startedMs - lastFrameMs < interval) return
        lastFrameMs = startedMs
        val small = try {
            frame.toBoundedPosePixels(MoonPoseIpc.MAX_EDGE) { size ->
                if (scratch.size != size) scratch = IntArray(size)
                scratch
            }
        } catch (_: RuntimeException) { null } ?: return
        val output = DirectorPoseFrame(null, Rect(frame.cropRect), frame.imageInfo.rotationDegrees,
            Matrix(frame.imageInfo.sensorToBufferTransformMatrix), startedMs)
        val job = Pending(startedMs, output, callback)
        if (!pending.compareAndSet(null, job)) return
        val message = Message.obtain(null, MoonPoseIpc.REQUEST).apply {
            replyTo = reply
            data = Bundle().apply {
                putLong("stamp",startedMs)
                putInt("width",small.width)
                putInt("height",small.height)
                putIntArray("argb",small.argb)
            }
        }
        try {
            service.send(message)
            main.postDelayed({
                // Do not queue a replacement on a worker that may still be processing this frame.
                if (pending.compareAndSet(job, null)) close()
            }, 3500L)
        } catch (_: RemoteException) {
            pending.compareAndSet(job, null)
            close()
        } catch (_: RuntimeException) {
            pending.compareAndSet(job, null)
            close()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        remote = null
        pending.set(null)
        if (listening) try { power?.removeThermalStatusListener(thermalListener) } catch (_: RuntimeException) { }
        if (bound) try { context.unbindService(connection) } catch (_: IllegalArgumentException) { }
    }
}
