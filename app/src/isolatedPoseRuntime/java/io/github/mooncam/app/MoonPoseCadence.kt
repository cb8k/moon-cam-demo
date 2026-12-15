package io.github.mooncam.app

internal object MoonPoseCadence {
    // Android PowerManager thermal status constants: MODERATE=2, SEVERE=3.
    fun intervalMs(thermal: Int, roundTripMs: Long): Long? = when {
        thermal >= 3 -> null
        thermal == 2 -> 1100L
        roundTripMs >= 550L -> 950L
        roundTripMs >= 280L -> 700L
        else -> 500L
    }
}
