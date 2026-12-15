package io.github.mooncam.app

/** Pure policy candidate. Android lifecycle and scheduling stay with the caller. */
internal object PreviewRecoveryPolicy {
    enum class Decision { IGNORE, DEFER_UNTIL_IDLE, REBIND, EXHAUSTED }

    fun decide(
        activeSession: Long,
        scheduledSession: Long,
        foregroundViewfinder: Boolean,
        busy: Boolean,
        streamReady: Boolean,
        sessionErrorStillPresent: Boolean,
        attempts: Int,
        maximumAttempts: Int
    ): Decision {
        if (!foregroundViewfinder || activeSession != scheduledSession) return Decision.IGNORE
        if (streamReady && !sessionErrorStillPresent) return Decision.IGNORE
        if (attempts >= maximumAttempts) return Decision.EXHAUSTED
        if (busy) return Decision.DEFER_UNTIL_IDLE
        return Decision.REBIND
    }
}
