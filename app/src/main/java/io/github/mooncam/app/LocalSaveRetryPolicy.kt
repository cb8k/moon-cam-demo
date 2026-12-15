package io.github.mooncam.app

/** Retry only device-side persistence, without stalling later completed generations. */
internal object LocalSaveRetryPolicy {
    const val MAX_ATTEMPTS = 3

    fun nextFailure(previous: Int, recoverable: Boolean): Int =
        if (recoverable) previous.coerceIn(0, MAX_ATTEMPTS - 1) + 1 else MAX_ATTEMPTS

    fun canTry(attempts: Int): Boolean = attempts < MAX_ATTEMPTS

    fun <T> next(work: Iterable<T>, attempts: (T) -> Int, createdAt: (T) -> Long): T? =
        work.asSequence().filter { canTry(attempts(it)) }
            .minWithOrNull(compareBy<T>(attempts, createdAt))
}
