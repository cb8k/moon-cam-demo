package io.github.mooncam.app

/** UI-thread state: repeated refreshes don't decode, and an older A may not replace a newer A. */
internal class MoonDirectorReferenceRequest {
    data class Ticket(val id: String, val generation: Long)
    var id: String? = null
        private set
    var failed: Boolean = false
        private set
    private var generation = 0L
    private var pending = false

    fun select(next: String?): Ticket? {
        if (id == next) return null
        id = next
        failed = false
        pending = next != null
        ++generation
        return next?.let { Ticket(it, generation) }
    }

    fun complete(ticket: Ticket, decoded: Boolean): Boolean {
        if (!pending || ticket.id != id || ticket.generation != generation) return false
        pending = false
        failed = !decoded
        return true
    }
}
