package io.github.mooncam.app

import kotlin.math.abs

internal object CameraOrientation {
    /** Sensor bearing is clockwise; Android display rotation uses the opposite direction. */
    fun surfaceQuarter(sensorDegrees: Int, lastQuarter: Int?, displayQuarter: Int): Int {
        if (sensorDegrees !in 0..359) return lastQuarter ?: displayQuarter
        val next = ((360 - sensorDegrees + 45) % 360) / 90
        if (lastQuarter == null || next == lastQuarter) return next
        val lastCenter = (360 - lastQuarter * 90) % 360
        val difference = abs((sensorDegrees - lastCenter + 540) % 360 - 180)
        return if (difference >= 53) next else lastQuarter
    }

    /** Counter-rotate the controls relative to the fixed portrait display, never its layout. */
    fun controlDegrees(still: Boolean, targetQuarter: Int, displayQuarter: Int): Float {
        if (!still || targetQuarter !in 0..3 || displayQuarter !in 0..3) return 0f
        return when (Math.floorMod(displayQuarter - targetQuarter, 4)) {
            1 -> -90f
            3 -> 90f
            else -> 0f
        }
    }

    private fun signedDegrees(d: Int) = Math.floorMod(d + 180, 360) - 180

    /**
     * A correct landscape JPEG can carry a rotate tag or already have upright pixels.
     * If the decoded axes contradict the physical shutter direction, prefer the absolute
     * lens-specific request for sensor-oriented buffers. Adding ±90 to any stale tag
     * gave the same shape but could leave opposite camera directions upside down.
     */
    fun landscapeExifCorrection(
        targetQuarter: Int, expectedDegrees: Int?, uprightDegrees: Int?,
        width: Int, height: Int, exifDegrees: Int
    ): Int {
        if (targetQuarter != 1 && targetQuarter != 3) return 0
        if (expectedDegrees !in listOf(0, 90, 180, 270) || uprightDegrees !in listOf(0, 90, 180, 270) ||
            width <= 0 || height <= 0 || exifDegrees !in listOf(0, 90, 180, 270)) return 0
        val expected = expectedDegrees ?: return 0
        val delta = signedDegrees(expected - (uprightDegrees ?: return 0))
        if (abs(delta) != 90 || width == height) return 0
        val swap = exifDegrees % 180 != 0
        if ((if (swap) height else width) >= (if (swap) width else height)) return 0
        val rawAlreadyWide = width > height
        return if ((expected % 180 == 0) == rawAlreadyWide) signedDegrees(expected - exifDegrees)
            else delta
    }

    fun wideSplit(widthDp: Int, smallestDp: Int) = widthDp >= 600 && smallestDp >= 600
    fun phoneRail(landscape: Boolean, widthDp: Int, heightDp: Int, smallestDp: Int) =
        landscape && widthDp >= 520 && heightDp >= 280 && !wideSplit(widthDp, smallestDp)
}
