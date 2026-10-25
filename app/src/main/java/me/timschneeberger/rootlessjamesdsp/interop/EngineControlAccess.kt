package me.timschneeberger.rootlessjamesdsp.interop

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Serialize control callers without holding the PCM monitor during native work. */
internal class EngineControlAccess(private val processingMonitor: Any, @PublishedApi internal val readHandle: () -> Long) {
    @PublishedApi internal val controlMonitor = ReentrantLock()
    val isHeldByCurrentThread get() = controlMonitor.isHeldByCurrentThread

    fun <T> withHandle(fallback: T, block: (Long) -> T): T = controlMonitor.withLock {
        val handle = synchronized(processingMonitor) { readHandle() }
        // The snapshot is an identity, not a lifetime lease. Each native entrypoint must
        // acquire its registry lease; retirement rejects late calls and drains admitted ones.
        if (handle == 0L) fallback else block(handle)
    }

    /** Requires a volatile/atomic identity provider. Never acquires the PCM monitor or waits. */
    inline fun <T> tryWithHandle(busy: T, closed: T, block: (Long) -> T): T {
        if (!controlMonitor.tryLock()) return busy
        try {
            val handle = readHandle()
            return if (handle == 0L) closed else block(handle)
        } finally { controlMonitor.unlock() }
    }

    /** Commit only short Kotlin metadata/notifications; never wait on native control here. */
    fun <T> commitIfCurrent(expectedHandle: Long, fallback: T, block: () -> T): T =
        synchronized(processingMonitor) {
            if (expectedHandle == 0L || readHandle() != expectedHandle) fallback else block()
        }

}
