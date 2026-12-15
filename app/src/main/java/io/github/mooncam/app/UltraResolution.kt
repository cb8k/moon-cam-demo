package io.github.mooncam.app

import kotlin.math.abs

internal object UltraResolution {
    private const val TARGET = 200_000_000L

    fun is200(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height in 190_000_000L..210_000_000L

    fun jpegRotation(sensorDegrees: Int, surfaceQuarter: Int) =
        Math.floorMod(sensorDegrees - surfaceQuarter * 90, 360)

    fun pixelsAway(width: Int, height: Int) = abs(width.toLong() * height - TARGET)
}
