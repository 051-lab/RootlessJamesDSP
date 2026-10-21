package me.timschneeberger.rootlessjamesdsp.service

internal class DarwinRequestGate<T>(initial: T? = null) {
    @PublishedApi
    internal val lock = Any()

    @PublishedApi
    internal var requested = initial

    @PublishedApi
    internal var closed = false

    fun close() = synchronized(lock) {
        closed = true
        requested = null
    }

    fun request(value: T): Boolean = synchronized(lock) {
        if (closed) return@synchronized false
        requested = value
        true
    }

    fun <R> request(value: T, action: () -> R): R? = synchronized(lock) {
        if (closed) return@synchronized null
        requested = value
        action()
    }

    /** Ownership leaves the pending slot under the gate; disposal completes on control outside it. */
    fun <R> replaceRequest(value: T, takePending: () -> R?, dispose: (R) -> Unit): Boolean {
        val pending = synchronized(lock) {
            if (closed) return false
            requested = value
            takePending()
        }
        pending?.let(dispose)
        return true
    }

    fun isCurrent(value: T): Boolean = synchronized(lock) {
        !closed && requested == value
    }

    fun restoreIfCurrent(failed: T, fallback: T?): Boolean = synchronized(lock) {
        if (closed || requested != failed) return@synchronized false
        requested = fallback
        true
    }

    inline fun runIfCurrent(value: T, action: () -> Unit): Boolean = synchronized(lock) {
        if (closed || requested != value) return@synchronized false
        action()
        true
    }
}
