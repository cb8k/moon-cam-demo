package io.github.mooncam.app

/**
 * Opt-in prototype only: admits one non-contradictory instruction at a time.
 * No capture actions. Feed the monotonic frame timestamp, not callback arrival time.
 */
internal class MoonDirectorFeedbackGate {
    private var session = 0L
    private var frameAt = -1L
    private var firstAt = -1L
    private var sampleCount = 0
    private var candidate = UNKNOWN
    private var visible = UNKNOWN

    fun reset(): Long {
        session++
        frameAt = -1L
        clear()
        return session
    }

    fun frame(ticket: Long, frameMs: Long, nowMs: Long, advice: Advice): Advice? {
        if (ticket != session || frameMs < 0L || frameMs > nowMs ||
            nowMs - frameMs > EXPIRY_MS || frameMs <= frameAt) return null
        if (frameAt >= 0 && frameMs - frameAt > EXPIRY_MS) clear()
        frameAt = frameMs
        if (advice == UNKNOWN) {
            clear()
            return visible
        }
        // Never display READY while a contradictory current sample is stabilizing.
        if (advice != visible) visible = UNKNOWN
        if (advice != candidate) {
            candidate = advice
            firstAt = frameMs
            sampleCount = 1
        } else if (sampleCount < 3) sampleCount++
        val hold = if (advice == READY) READY_HOLD_MS else CHANGE_HOLD_MS
        if (sampleCount >= (if (advice == READY) 3 else 2) && frameMs - firstAt >= hold) visible = advice
        return visible
    }

    fun current(ticket: Long, nowMs: Long): Advice? {
        if (ticket != session) return null
        if (frameAt >= 0 && nowMs >= frameAt && nowMs - frameAt > EXPIRY_MS) clear()
        return visible
    }

    private fun clear() {
        firstAt = -1L
        sampleCount = 0
        candidate = UNKNOWN
        visible = UNKNOWN
    }

    companion object {
        private const val EXPIRY_MS = 1_200L
        private const val CHANGE_HOLD_MS = 300L
        private const val READY_HOLD_MS = 800L
        private val UNKNOWN = MoonDirectorPoseDecision.Instruction.UNKNOWN
        private val READY = MoonDirectorPoseDecision.Instruction.READY
    }
}
private typealias Advice = MoonDirectorPoseDecision.Instruction
