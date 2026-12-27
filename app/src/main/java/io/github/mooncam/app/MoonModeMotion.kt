package io.github.mooncam.app

import kotlin.math.abs

/** Modes are -1 video, 0 photo and 1 AI; the rail shows AI, photo, video left to right. */
internal object MoonModeMotion {
    fun slotWidth(availablePx: Int, minTargetPx: Int, preferredPx: Int, contentPx: Int): Int {
        val limit = (availablePx / 4).coerceAtLeast(1)
        return maxOf(minTargetPx, preferredPx, contentPx).coerceIn(1, limit)
    }
    fun slotCenter(mode: Float, width: Int, slot: Int) = width / 2f - (mode.coerceIn(-1f,2f) - 0.5f) * slot
    fun drag(origin: Int, distance: Float, step: Float): Float {
        val target = origin + distance / step.coerceAtLeast(1f)
        val min = (origin - 1).coerceAtLeast(-1).toFloat()
        val max = (origin + 1).coerceAtMost(2).toFloat()
        return when {
            target < min -> min + ((target - min) * .13f).coerceAtLeast(-.18f)
            target > max -> max + ((target - max) * .13f).coerceAtMost(.18f)
            else -> target
        }
    }
    fun settle(origin: Int, distance: Float, step: Float, cancelled: Boolean = false): Int =
        if (cancelled || abs(distance) < step.coerceAtLeast(1f) * .37f) origin
        else (origin + if (distance > 0f) 1 else -1).coerceIn(-1, 2)
}
