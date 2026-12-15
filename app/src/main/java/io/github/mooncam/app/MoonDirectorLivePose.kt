package io.github.mooncam.app

import android.graphics.Matrix
import android.graphics.Rect
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import java.util.concurrent.Executor

/** Anchors are in the normalized *displayed* viewfinder, not the CameraX buffer. */
internal object DirectorLiveProfiles {
    data class Spec(
        val body: DirectorBody,
        val angles: List<MoonDirectorPoseDecision.TargetAngle>,
        val bottoms: List<Int>,
        val priorHeight: Float,
        val calibratedHalfPortrait: Boolean = false,
    ) {
        fun profile(frontMirrored: Boolean) = MoonDirectorPoseDecision.Profile(
            centerX = if (frontMirrored) 1f - body.centerX else body.centerX,
            centerY = body.centerY,
            subjectHeight = body.height * priorHeight,
            targetAngles = angles,
            scaleTolerance = .16f,
        )
    }

    fun supported(template: MoonDirectorTemplate?): Spec? {
        val body = template?.body ?: return null
        return when (template.id) {
            "stance-center" -> Spec(body, listOf(
                MoonDirectorPoseDecision.TargetAngle(11, 23, 25, 174f, 28f),
                MoonDirectorPoseDecision.TargetAngle(12, 24, 26, 166f, 30f),
            ), listOf(27, 28), .90f)
            "half-portrait" -> Spec(body, emptyList(), listOf(11, 12), .78f,
                calibratedHalfPortrait = true)
            else -> null
        }
    }
}

internal data class DirectorLiveJoint(val x: Float, val y: Float, val confidence: Float)

internal data class DirectorPoseFrame(
    val uprightJoints: List<DirectorLiveJoint>?,
    val crop: Rect,
    val rotation: Int,
    val sensorToBuffer: Matrix,
    val timeMs: Long,
) {
    fun decision(
        spec: DirectorLiveProfiles.Spec,
        sensorToView: Matrix,
        width: Int,
        height: Int,
        mirror: Boolean,
    ): MoonDirectorPoseDecision.Instruction {
        val unknown = MoonDirectorPoseDecision.Instruction.UNKNOWN
        if (width < 2 || height < 2 || crop.isEmpty) return unknown
        val upright = uprightJoints?.takeIf { it.size == 33 } ?: return unknown
        val bufferToSensor = Matrix()
        if (!sensorToBuffer.invert(bufferToSensor)) return unknown
        val bufferToView = Matrix().apply { setConcat(sensorToView, bufferToSensor) }
        val xy = FloatArray(2 * upright.size)
        upright.forEachIndexed { index, point ->
            val source = DirectorLivePoseGeometry.toBuffer(point.x, point.y, rotation, crop.left, crop.top, crop.width(), crop.height()) ?: return unknown
            xy[index * 2] = source.first
            xy[index * 2 + 1] = source.second
        }
        bufferToView.mapPoints(xy) // CameraX includes the preview's front-camera reflection.
        val joints = upright.mapIndexed { i, v ->
            MoonDirectorPoseDecision.Joint(xy[i * 2] / width, xy[i * 2 + 1] / height, v.confidence)
        }
        val aspect = width.toFloat() / height
        if (spec.calibratedHalfPortrait) {
            return MoonDirectorPoseDecision.evaluateHalfPortrait(joints, mirror, aspect)
        }
        return MoonDirectorPoseDecision.evaluate(joints, spec.profile(mirror), 0,
            spec.bottoms, listOf(11, 12, 23, 24), aspect)
    }
}

/** ImageProxy is borrowed synchronously; MoonDirectorAnalysis alone closes it. */
internal interface DirectorPoseBackend : AutoCloseable {
    fun analyze(frame: ImageProxy, startedMs: Long): DirectorPoseFrame? = null
    fun submit(frame: ImageProxy, startedMs: Long, callback: (DirectorPoseFrame) -> Unit) {
        analyze(frame, startedMs)?.let(callback)
    }
}

internal class MoonDirectorLivePose(
    private val executor: Executor,
    private val create: () -> DirectorPoseBackend,
    private val deliver: (Long, DirectorPoseFrame) -> Unit,
) {
    /** Written only on UI thread, read on analyzer executor. 0 means disabled. */
    @Volatile private var ticket: Long = 0L
    @Volatile private var captureBusy = false
    private var running: DirectorPoseBackend? = null
    private var runningTicket: Long = 0L

    fun setRequest(next: Long) {
        if (ticket == next) return
        ticket = next
        if (next == 0L) executor.execute {
            if (ticket == 0L) dispose()
        }
    }

    fun suspendFrames(suspend: Boolean) { captureBusy = suspend }

    fun onFrame(frame: ImageProxy) {
        val current = ticket
        if (current == 0L) {
            dispose()
            return
        }
        if (captureBusy) return
        if (runningTicket != current) {
            dispose()
            runningTicket = current
        }
        val backend = running ?: create().also { running = it }
        backend.submit(frame, SystemClock.elapsedRealtime()) { observation ->
            if (ticket == current && !captureBusy) deliver(current, observation)
        }
    }

    private fun dispose() {
        val backend = running
        running = null
        runningTicket = 0L
        backend?.close()
    }
}
