package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch

/** Owns all native candidate operations on one control worker, independently of audio processing. */
class LiveprogCoordinator(
    private val native: LiveprogNative,
    private val listener: (LiveprogResult) -> Unit
) : AutoCloseable {
    private data class Request(val id: Long, val source: ByteArray, val path: String, val enabled: Boolean)
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") // JVM monitor supports timed BUSY retry and wakeup.
    private val lock = Object()
    private val pending = ArrayDeque<Request>()
    private val stopped = CountDownLatch(1)
    private var closed = false
    private var latest = 0L
    private val worker = Thread(::run, "JDSP LiveProg control").apply { isDaemon = true; start() }

    fun submit(source: ByteArray, path: String, enabled: Boolean): Long = synchronized(lock) {
        check(!closed) { "LiveProg coordinator is closed" }
        check(latest < Long.MAX_VALUE) { "LiveProg request IDs exhausted" }
        val request = Request(++latest, source.copyOf(), path, enabled)
        pending.addLast(request)
        lock.notifyAll()
        request.id
    }

    override fun close() {
        synchronized(lock) { closed = true; lock.notifyAll() }
        // A completion listener runs on this worker and may close its own coordinator.
        if (Thread.currentThread() !== worker) stopped.await()
    }

    private fun run() {
        try {
            while (true) {
                val request = synchronized(lock) {
                    while (pending.isEmpty() && !closed) lock.wait()
                    if (pending.isEmpty()) null else pending.removeFirst()
                } ?: break
                process(request)
            }
        } finally {
            try { native.close() } finally { stopped.countDown() }
        }
    }

    private fun obsolete(request: Request): LiveprogTerminal? = when {
        closed -> LiveprogTerminal.CANCELLED
        request.id != latest -> LiveprogTerminal.SUPERSEDED
        else -> null
    }

    private fun process(request: Request) {
        var candidate: Long? = null
        var generation = 0L
        var terminal = synchronized(lock) { obsolete(request) }
        try {
            if (terminal == null) {
                val prepared = native.prepare(request.source.copyOf())
                candidate = prepared.candidate
                generation = prepared.generation
                while (terminal == null) {
                    synchronized(lock) {
                        terminal = obsolete(request)
                        if (terminal == null) {
                            // Publication must be nonblocking. Submission cannot overtake its commit.
                            when (native.publish(candidate!!, request.enabled)) {
                                LiveprogPublish.PUBLISHED -> {
                                    candidate = null // Ownership transferred to native runtime.
                                    terminal = LiveprogTerminal.PUBLISHED
                                }
                                LiveprogPublish.FAILED -> terminal = LiveprogTerminal.FAILED
                                LiveprogPublish.BUSY -> lock.wait(10)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            terminal = synchronized(lock) { obsolete(request) } ?: LiveprogTerminal.FAILED
        } finally {
            candidate?.let { native.discard(it) }
        }
        val result = LiveprogResult(request.id, generation, request.path, request.source, terminal)
        // Neither the submission lock nor any native control scope is held here.
        try { listener(result) } catch (_: Exception) { /* A listener cannot strand later requests. */ }
    }
}
