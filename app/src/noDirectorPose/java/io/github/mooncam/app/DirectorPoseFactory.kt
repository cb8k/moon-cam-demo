package io.github.mooncam.app

import android.content.Context

internal object DirectorPoseFactory {
    const val available = false
    fun create(@Suppress("UNUSED_PARAMETER") context: Context): DirectorPoseBackend =
        error("Pose feature is not packaged in this build")
}
