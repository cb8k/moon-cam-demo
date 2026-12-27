package io.github.mooncam.app

import android.content.Context

/**
 * Short-term capture-quality options (2026-12-24, CameraX capability fill-in).
 *
 * RAW dual-save is opt-in (default off): the JPEG original is always saved
 * first and stays authoritative; the DNG is an extra archive copy for
 * post-processing and never replaces or blocks the original.
 * Night extension strength is the OEM night-mode intensity (0-100),
 * applied only when the bound camera reports it available.
 */
internal object MoonCaptureQuality {
    private const val PREFS = "moon_capture_quality"
    private const val KEY_RAW_DUAL = "raw_dual_save"
    private const val KEY_NIGHT_STRENGTH = "night_extension_strength"

    /** Strength steps offered in settings; 60 is the balanced default. */
    val NIGHT_STRENGTH_STEPS = listOf(30, 60, 90)
    const val NIGHT_STRENGTH_DEFAULT = 60

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun rawDualEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RAW_DUAL, false)

    fun setRawDualEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_RAW_DUAL, enabled).apply()
    }

    fun nightStrength(context: Context): Int =
        prefs(context).getInt(KEY_NIGHT_STRENGTH, NIGHT_STRENGTH_DEFAULT)
            .let { stored -> NIGHT_STRENGTH_STEPS.minByOrNull { kotlin.math.abs(it - stored) } }
            ?: NIGHT_STRENGTH_DEFAULT

    /** Cycle 30 -> 60 -> 90 -> 30; returns the new value. */
    fun cycleNightStrength(context: Context): Int {
        val current = nightStrength(context)
        val next = NIGHT_STRENGTH_STEPS[
            (NIGHT_STRENGTH_STEPS.indexOf(current) + 1) % NIGHT_STRENGTH_STEPS.size]
        prefs(context).edit().putInt(KEY_NIGHT_STRENGTH, next).apply()
        return next
    }

    fun nightStrengthLabel(strength: Int): String = when (strength) {
        30 -> "弱"
        90 -> "强"
        else -> "中"
    }
}
