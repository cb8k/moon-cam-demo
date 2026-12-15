package io.github.mooncam.app

import kotlin.math.abs

internal data class StillViewport(val width: Int, val height: Int, val rotation: Int) {
    init { require(width > 0 && height > 0) }

    // Ignore integer rounding during layout; preserve real crop and rotation changes.
    fun needsRebindComparedTo(bound: StillViewport?): Boolean {
        if (bound == null || rotation != bound.rotation) return true
        val cross = abs(width.toLong() * bound.height - bound.width.toLong() * height)
        // Either viewport can be rounded, so keep the comparison symmetric.
        return cross > maxOf(width, height, bound.width, bound.height).toLong()
    }
}
