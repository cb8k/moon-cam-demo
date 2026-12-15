package io.github.mooncam.app

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Single durable WorkManager chain; concurrent API calls only inside its active owner. */
internal class GenerationParallelQueue<T>(
    private val slots: Int,
    private val wake: Wake,
    private val pending: () -> List<T>,
    private val key: (T) -> String,
    private val stopped: () -> Boolean,
    private val process: (T) -> Unit,
    private val cancelCalls: () -> Unit,
    private val pool: ExecutorService = Executors.newFixedThreadPool(slots)
) {
    class Wake {
        private val revisions = AtomicLong()
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        fun revision(): Long = revisions.get()
        fun signal() = lock.withLock {
            revisions.incrementAndGet()
            changed.signalAll()
        }
        fun awaitAfter(before: Long) = lock.withLock {
            // Fallback checks stop state if the platform interrupts work without a signal.
            if (revision() == before) changed.await(1500, TimeUnit.MILLISECONDS)
        }
    }

    /** Caller must serialize the remote chain and handle persistent claims/recovery. */
    fun drain() {
        val active = LinkedHashMap<String, Future<*>>()
        try {
            while (!stopped()) {
                val revision = wake.revision()
                active.entries.removeAll { it.value.isDone }
                if (active.size < slots) {
                    for (candidate in pending()) {
                        if (active.size >= slots || stopped()) break
                        val id = key(candidate)
                        if (id in active) continue
                        val job = java.util.concurrent.FutureTask<Unit> {
                            if (!stopped()) process(candidate)
                            Unit
                        }
                        // Publish completion after FutureTask enters its terminal state.
                        active[id] = job
                        pool.execute {
                            try { job.run() } finally { wake.signal() }
                        }
                    }
                }
                if (active.isEmpty()) return
                wake.awaitAfter(revision)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (active.isNotEmpty() && (stopped() || Thread.currentThread().isInterrupted)) {
                active.values.forEach { it.cancel(true) }
                cancelCalls()
            }
            pool.shutdownNow()
            if (active.isNotEmpty() && !Thread.currentThread().isInterrupted) {
                try { pool.awaitTermination(8, TimeUnit.SECONDS) }
                catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }
    }
}
