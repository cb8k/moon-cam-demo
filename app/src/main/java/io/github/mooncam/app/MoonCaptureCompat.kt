package io.github.mooncam.app

import android.content.Context
import android.os.Build
import java.util.Locale

/**
 * Per-device capture compatibility profile.
 *
 * Principle (Otto, 2026-12-19): no phone's built-in camera quirks may make
 * Moon-Cam unable to take a photo. Every risky pipeline feature (OEM
 * extension, Ultra HDR, high resolution, device-tuned sizes) is a trial:
 * if a capture hangs with no callback, the ladder degrades to a plain
 * CameraX pipeline, retakes automatically, and remembers the working
 * level for this exact device + profile so the next shot starts there
 * instead of hanging again first.
 *
 * Levels:
 *  0 FULL    profile defaults (extension trial for PORTRAIT/LOW_LIGHT)
 *  1 PLAIN   no OEM extension, no Ultra HDR
 *  2 SAFE    PLAIN + standard resolution, no device-tuned sizes, <=1920 wide
 *  3 MINIMAL SAFE + <=1280 wide, MINIMIZE_LATENCY forced
 */
internal object MoonCaptureCompat {
    const val LEVEL_FULL = 0
    const val LEVEL_PLAIN = 1
    const val LEVEL_SAFE = 2
    const val LEVEL_MINIMAL = 3

    /** No takePicture callback within this window => degrade + retake. */
    const val CALLBACK_TIMEOUT_MS = 8_000L

    private const val PREFS = "moon_capture_compat"

    private fun deviceKey(): String {
        fun norm(v: String?) = (v ?: "").trim().uppercase(Locale.ROOT)
            .filter { it in 'A'..'Z' || it in '0'..'9' }
        return norm(Build.MANUFACTURER) + "|" + norm(Build.MODEL) + "|" + Build.VERSION.SDK_INT
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun levelKey(profile: OriginalCaptureProfile, front: Boolean) =
        "level|${deviceKey()}|${profile.name}|${if (front) "front" else "rear"}"

    fun level(context: Context, profile: OriginalCaptureProfile, front: Boolean): Int {
        val stored = prefs(context).getInt(levelKey(profile, front), -1)
        if (stored >= 0) return stored.coerceIn(LEVEL_FULL, LEVEL_MINIMAL)
        // Seeded from field evidence: Meizu 20 / Flyme hung in EVERY mode
        // on 1.5.8 (plain AUTO included), so it starts on the minimal
        // pipeline instead of re-proving the hang profile by profile.
        return if (isMeizu20()) LEVEL_MINIMAL else LEVEL_FULL
    }

    fun isMeizu20(): Boolean {
        fun norm(v: String?) = (v ?: "").trim().uppercase(Locale.ROOT)
            .filter { it in 'A'..'Z' || it in '0'..'9' }
        val maker = norm(Build.MANUFACTURER)
        return (maker == "MEIZU" || maker == "MEIZUTECHNOLOGY") &&
            norm(Build.MODEL) in setOf("MEIZU20", "M381Q")
    }

    /** Test hook: force a stored level for every profile (S20 ladder QA). */
    fun forceLevel(context: Context, level: Int) {
        val edit = prefs(context).edit()
        OriginalCaptureProfile.entries.forEach { profile ->
            listOf(false, true).forEach { front ->
                edit.putInt(levelKey(profile, front), level.coerceIn(LEVEL_FULL, LEVEL_MINIMAL))
            }
        }
        edit.apply()
    }

    /** Record that [profile] hung at its current level; returns the new level. */
    fun recordHang(context: Context, profile: OriginalCaptureProfile, front: Boolean): Int {
        val next = (level(context, profile, front) + 1).coerceAtMost(LEVEL_MINIMAL)
        prefs(context).edit().putInt(levelKey(profile, front), next).apply()
        return next
    }

    /** Force at least [minLevel] (e.g. an extension hang bans extensions). */
    fun recordAtLeast(
        context: Context, profile: OriginalCaptureProfile, front: Boolean, minLevel: Int
    ): Int {
        val next = maxOf(level(context, profile, front), minLevel)
            .coerceAtMost(LEVEL_MINIMAL)
        prefs(context).edit().putInt(levelKey(profile, front), next).apply()
        return next
    }

    private fun provenKey(feature: String, profile: OriginalCaptureProfile, front: Boolean) =
        "proven|$feature|${deviceKey()}|${profile.name}|${if (front) "front" else "rear"}"

    /** Extension proven = a real capture succeeded through it on this device. */
    fun extensionProven(context: Context, profile: OriginalCaptureProfile, front: Boolean) =
        prefs(context).getBoolean(provenKey("ext", profile, front), false)

    fun markExtensionProven(context: Context, profile: OriginalCaptureProfile, front: Boolean) {
        prefs(context).edit().putBoolean(provenKey("ext", profile, front), true).apply()
    }

    /**
     * Ultra HDR is OFF by default on every device: several HALs advertise
     * it and then stall still capture (Meizu 20 confirmed). It only turns
     * on after a proven successful Ultra HDR capture on this device, which
     * in practice means it stays off until a future opt-in proves it.
     */
    fun ultraHdrProven(context: Context, profile: OriginalCaptureProfile, front: Boolean) =
        prefs(context).getBoolean(provenKey("ultrahdr", profile, front), false)

    /** Still width cap for a level; null = no cap beyond profile defaults. */
    fun stillWidthCap(level: Int): Int? = when {
        level >= LEVEL_MINIMAL -> 1920
        level >= LEVEL_SAFE -> 2560
        else -> null
    }

    fun forceMinLatency(level: Int): Boolean = level >= LEVEL_MINIMAL

    /**
     * Pure ladder decision, unit-testable without a device:
     * degrade only when the shutter is still busy, no frame callback has
     * arrived yet, this shot has not already been retried, and it is not
     * the 200 MP path (which has its own recovery).
     */
    fun shouldDegrade(
        busy: Boolean,
        stage: String,
        alreadyRetried: Boolean,
        requested200: Boolean
    ): Boolean = busy && !alreadyRetried && !requested200 &&
        (stage == "submitted" || stage == "exposing")

    /** Human-readable pipeline summary for traces / error reports. */
    fun describe(context: Context, profile: OriginalCaptureProfile, front: Boolean): String =
        "compatLevel=" + level(context, profile, front) +
            " extProven=" + extensionProven(context, profile, front) +
            " device=" + deviceKey()
}
