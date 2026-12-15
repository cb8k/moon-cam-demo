package io.github.mooncam.app

/** Reverse the detector's upright crop transform before CameraX's sensor/view transform. */
internal object DirectorLivePoseGeometry {
    fun toBuffer(
        x: Float, y: Float, angle: Int, left: Int, top: Int, width: Int, height: Int,
    ): Pair<Float, Float>? {
        if (!x.isFinite() || !y.isFinite() || width < 2 || height < 2) return null
        val (u, v) = when (angle) {
            0 -> x to y
            90 -> y to (1f - x)
            180 -> (1f - x) to (1f - y)
            270 -> (1f - y) to x
            else -> return null
        }
        return (left + u * width) to (top + v * height)
    }
}
