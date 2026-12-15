package io.github.mooncam.app

import kotlin.math.abs

internal object AlbumSwipeMotion {
    enum class Axis { UNDECIDED, HORIZONTAL, VERTICAL }
    fun lock(dx: Float, dy: Float, threshold: Float): Axis {
        val x = abs(dx)
        val y = abs(dy)
        if (maxOf(x, y) < threshold) return Axis.UNDECIDED
        if (y > x * 1.1f) return Axis.VERTICAL
        return if (x > y * 1.38f) Axis.HORIZONTAL else Axis.UNDECIDED
    }

    fun direction(dx: Float, dy: Float, minimum: Float): Int {
        if (abs(dx) < minimum || abs(dx) < abs(dy) * 1.25f) return 0
        return if (dx < 0) 1 else -1
    }

    fun adjacent(current: Int, count: Int, direction: Int): Int? =
        (current + direction).takeIf {
            current in 0 until count && direction in setOf(-1, 1) && it in 0 until count
        }
}
