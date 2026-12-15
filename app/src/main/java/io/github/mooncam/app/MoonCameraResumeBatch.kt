package io.github.mooncam.app

/** Coalesces requests until the next camera preview UI tick. UI-thread only. */
internal class MoonCameraResumeBatch {
    private var queued = false
    private var forceRebind = false

    fun offer(rebind: Boolean): Boolean {
        forceRebind = forceRebind || rebind
        if (queued) return false
        queued = true
        return true
    }

    fun take(): Boolean? {
        if (!queued) return null
        val result = forceRebind
        clear()
        return result
    }

    fun clear() {
        queued = false
        forceRebind = false
    }
}
