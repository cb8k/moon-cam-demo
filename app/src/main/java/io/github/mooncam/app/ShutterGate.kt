package io.github.mooncam.app

/** Main-thread state: ordinary UI actions must not tear down CameraX while an original is in flight. */
internal class ShutterGate {
    // Watchdog clears busy from its own thread; every access is synchronized
    // so a hung callback/save can never leave the shutter latched.
    @Volatile var busy: Boolean = false
        private set
    private var queuedExit: (() -> Unit)? = null

    @Synchronized fun begin(): Boolean {
        if (busy) return false
        busy = true
        return true
    }

    @Synchronized fun deferExit(action: () -> Unit): Boolean {
        if (!busy) return false
        queuedExit = action
        return true
    }

    @Synchronized fun clearExit() { queuedExit = null }

    @Synchronized fun finish(): (() -> Unit)? {
        busy = false
        return queuedExit.also { queuedExit = null }
    }
}
