package io.github.mooncam.app

/** UI-thread, one explicit arm => at most one capture. Uses monotonic timestamps only. */
internal class MoonDirectorOneShot {
    sealed interface Status {
        data object Idle : Status
        data object Waiting : Status
        data class Countdown(val seconds: Int) : Status
        data object Fire : Status
    }

    private var armedAt = -1L
    private var countdownAt = -1L
    private var frameAt = -1L
    val armed: Boolean get() = armedAt >= 0L

    fun arm(nowMs: Long) {
        cancel()
        if (nowMs >= 0L) armedAt = nowMs
    }

    fun cancel() {
        armedAt = -1L
        countdownAt = -1L
        frameAt = -1L
    }

    fun expire(nowMs: Long) {
        if (armed && (nowMs < armedAt || nowMs - armedAt >= ARM_MS ||
                (countdownAt >= 0L && nowMs - frameAt > MAX_FRAME_GAP_MS))) cancel()
    }

    fun visible(nowMs: Long): Status {
        expire(nowMs)
        if (!armed) return Status.Idle
        if (countdownAt < 0L) return Status.Waiting
        return Status.Countdown(((COUNTDOWN_MS - (nowMs - countdownAt) + 999L) / 1000L).toInt().coerceIn(1, 3))
    }

    fun frame(nowMs: Long, frameMs: Long, ready: Boolean, lightOk: Boolean): Status {
        expire(nowMs)
        if (!armed) return Status.Idle
        if (frameMs < armedAt || frameMs <= frameAt || frameMs > nowMs || nowMs - frameMs > MAX_FRAME_AGE_MS) {
            return visible(nowMs)
        }
        frameAt = frameMs
        if (!ready || !lightOk) {
            // After a visible countdown, do not restart silently (ever).
            if (countdownAt >= 0L) cancel()
            return visible(nowMs)
        }
        if (countdownAt < 0L) countdownAt = nowMs
        if (nowMs - countdownAt < COUNTDOWN_MS) return visible(nowMs)
        cancel() // Disarm before any capture callback can run.
        return Status.Fire
    }

    companion object {
        const val ARM_MS = 20_000L
        const val MAX_FRAME_GAP_MS = 750L
        private const val MAX_FRAME_AGE_MS = 500L
        private const val COUNTDOWN_MS = 3_000L
    }
}
