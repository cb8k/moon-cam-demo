package io.github.mooncam.app

import kotlin.math.abs

/**
 * Modes are -1 video, 0 photo, 1 AI and 2 tools; the rail shows
 * tools, AI, photo, video left to right. The selected mode is always
 * centred (Otto 2026-12-27: AI selected sat left of centre and the
 * tools mode reachable by swiping right was easy to miss), neighbours
 * sit one slot away and the far mode peeks in at the edge, hinting
 * the strip can be swiped further. Swipe right moves towards tools,
 * swipe left towards video; tapping a label selects it directly.
 */
internal object MoonModeMotion {
    fun slotWidth(availablePx: Int, minTargetPx: Int, preferredPx: Int, contentPx: Int): Int {
        // ~25.5% of the strip: selected centred, both neighbours fully
        // visible, the fourth mode half-peeking at the far edge.
        val desired = (availablePx * 255 / 1000).coerceAtMost(preferredPx)
        val limit = (availablePx / 3).coerceAtLeast(1)
        return maxOf(minTargetPx, desired, contentPx).coerceIn(1, limit)
    }
    /** Centre of [mode] when the strip is scrolled to [position]; position itself is centred. */
    fun slotCenter(mode: Float, width: Int, slot: Int, position: Float) =
        width / 2f + (position.coerceIn(-1f, 2f) - mode) * slot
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
