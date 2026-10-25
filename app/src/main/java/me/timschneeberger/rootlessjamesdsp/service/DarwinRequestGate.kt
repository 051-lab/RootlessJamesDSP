package me.timschneeberger.rootlessjamesdsp.service

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class DarwinRequestGate<T>(initial: T? = null) {
    @PublishedApi
    internal val lock = ReentrantLock()

    @PublishedApi
    internal var requested = initial

    @PublishedApi
    internal var closed = false

    fun close() = lock.withLock {
        closed = true
        requested = null
    }

    fun request(value: T): Boolean = lock.withLock {
        if (closed) return@withLock false
        requested = value
        true
    }

    fun <R> request(value: T, action: () -> R): R? = lock.withLock {
        if (closed) return@withLock null
        requested = value
        action()
    }

    /** Ownership leaves the pending slot under the gate; disposal completes on control outside it. */
    fun <R> replaceRequest(value: T, takePending: () -> R?, dispose: (R) -> Unit): Boolean {
        val pending = lock.withLock {
            if (closed) return false
            requested = value
            takePending()
        }
        pending?.let(dispose)
        return true
    }

    fun isCurrent(value: T): Boolean = lock.withLock {
        !closed && requested == value
    }

    fun restoreIfCurrent(failed: T, fallback: T?): Boolean = lock.withLock {
        if (closed || requested != failed) return@withLock false
        requested = fallback
        true
    }

    inline fun runIfCurrent(value: T, action: () -> Unit): Boolean = lock.withLock {
        if (closed || requested != value) return@withLock false
        action()
        true
    }

    inline fun tryCommit(value: T, action: () -> DarwinCommitResult): DarwinCommitResult {
        if (!lock.tryLock()) return DarwinCommitResult.BUSY
        try {
            if (closed || requested != value) return DarwinCommitResult.STALE
            return action()
        } finally { lock.unlock() }
    }

}
