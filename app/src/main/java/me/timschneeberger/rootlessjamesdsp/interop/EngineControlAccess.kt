package me.timschneeberger.rootlessjamesdsp.interop

/** Serialize control callers without holding the PCM monitor during native work. */
internal class EngineControlAccess(private val processingMonitor: Any, private val readHandle: () -> Long) {
    private val controlMonitor = Any()
    val isHeldByCurrentThread get() = Thread.holdsLock(controlMonitor)

    fun <T> withHandle(fallback: T, block: (Long) -> T): T = synchronized(controlMonitor) {
        val handle = synchronized(processingMonitor) { readHandle() }
        // The snapshot is an identity, not a lifetime lease. Each native entrypoint must
        // acquire its registry lease; retirement rejects late calls and drains admitted ones.
        if (handle == 0L) fallback else block(handle)
    }

    /** Commit only short Kotlin metadata/notifications; never wait on native control here. */
    fun <T> commitIfCurrent(expectedHandle: Long, fallback: T, block: () -> T): T =
        synchronized(processingMonitor) {
            if (expectedHandle == 0L || readHandle() != expectedHandle) fallback else block()
        }

}
