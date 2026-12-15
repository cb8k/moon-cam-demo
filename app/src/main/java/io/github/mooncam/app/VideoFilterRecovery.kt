package io.github.mooncam.app

/** Scope a processor failure to the camera and requested recording configuration. */
internal class VideoFilterRecovery {
    data class Route(val camera: String, val quality: String?, val fps: Int?, val stable: Boolean, val retro: Boolean)
    private val failed = linkedSetOf<Route>()
    private var recoverWhenFinalized = false

    fun canUseEffect(route: Route) = route !in failed

    fun markFailed(route: Route, recording: Boolean) {
        failed += route
        if (failed.size > 24) failed.remove(failed.first())
        if (recording) recoverWhenFinalized = true
    }

    fun consumeAfterFinalize(): Boolean = recoverWhenFinalized.also { recoverWhenFinalized = false }
}
