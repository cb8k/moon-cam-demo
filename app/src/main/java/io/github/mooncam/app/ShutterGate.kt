package io.github.mooncam.app

/** Main-thread state: ordinary UI actions must not tear down CameraX while an original is in flight. */
internal class ShutterGate {
    var busy: Boolean = false
        private set
    private var queuedExit: (() -> Unit)? = null

    fun begin(): Boolean {
        if (busy) return false
        busy = true
        return true
    }

    fun deferExit(action: () -> Unit): Boolean {
        if (!busy) return false
        queuedExit = action
        return true
    }

    fun clearExit() { queuedExit = null }

    fun finish(): (() -> Unit)? {
        busy = false
        return queuedExit.also { queuedExit = null }
    }
}
