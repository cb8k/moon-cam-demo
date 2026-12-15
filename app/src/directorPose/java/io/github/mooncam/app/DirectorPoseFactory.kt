package io.github.mooncam.app

import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ImageProxy

internal object DirectorPoseFactory {
    val available get() = MoonDirectorPoseEngine.canUseRuntime()

    fun create(context: Context): DirectorPoseBackend = object : DirectorPoseBackend {
        private val engine = MoonDirectorPoseEngine(context)
        private var failed = false
        private var firstInference = true
        override fun analyze(frame: ImageProxy, startedMs: Long): DirectorPoseFrame? {
            if (failed) return null
            val result = engine.analyze(frame)
            if (result is MoonDirectorPoseEngine.Result.Unavailable && result.reason in setOf(
                    MoonDirectorPoseEngine.Reason.ABI, MoonDirectorPoseEngine.Reason.MODEL_OR_RUNTIME
                )) {
                failed = true
                android.util.Log.w("MoonDirectorPose", "Local pose runtime unavailable, keeping static guide")
            }
            if (firstInference && (result is MoonDirectorPoseEngine.Result.Detected ||
                    result is MoonDirectorPoseEngine.Result.None)) {
                firstInference = false
                android.util.Log.i("MoonDirectorPose", "First analysis-frame inference completed")
            }
            if (result == MoonDirectorPoseEngine.Result.Skipped) return null
            val joints = (result as? MoonDirectorPoseEngine.Result.Detected)?.landmarks?.map {
                DirectorLiveJoint(it.x, it.y, it.confidence ?: 0f)
            }
            return DirectorPoseFrame(joints, Rect(frame.cropRect), frame.imageInfo.rotationDegrees,
                Matrix(frame.imageInfo.sensorToBufferTransformMatrix), startedMs)
        }
        override fun close() = engine.close()
    }
}
