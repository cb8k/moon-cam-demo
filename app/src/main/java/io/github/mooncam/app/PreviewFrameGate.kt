package io.github.mooncam.app

import kotlin.math.abs

/** Keeps the shutter and preview hidden while CameraX's STREAMING refers to the previous crop. */
internal object PreviewFrameGate {
    data class Stamp(val identity: Any, val timestampNs: Long)

    fun isFresh(previous: Stamp?, next: Stamp?): Boolean {
        if (previous == null) return true // Non-TextureView or unreported timestamp: use CameraX's signal.
        if (next == null || next.timestampNs <= 0L) return false
        return next.identity !== previous.identity || next.timestampNs > previous.timestampNs
    }

    fun pinchTarget(current: Float, factor: Float, min: Float, max: Float): Float? {
        if (!current.isFinite() || current <= 0f || !factor.isFinite() || factor <= 0f ||
            !min.isFinite() || !max.isFinite() || min <= 0f || max < min) return null
        return (current.toDouble() * factor).coerceIn(min.toDouble(), max.toDouble()).toFloat()
    }

    fun nextZoom(current: Float, requested: Float, min: Float, max: Float): Float? {
        if (!current.isFinite() || !requested.isFinite() || !min.isFinite() || !max.isFinite() || min <= 0f || max < min)
            return null
        val target = requested.coerceIn(min, max)
        return target.takeIf { abs(it - current) >= 0.002f }
    }
}
