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

    private fun terminalForRuntime(code: Int): LiveprogTerminal = when (code) {
        -3 -> LiveprogTerminal.SUPERSEDED
        -2 -> LiveprogTerminal.CANCELLED
        else -> LiveprogTerminal.FAILED
    }

    private fun process(request: Request) {
        var candidate: Long? = null
        var generation = 0L
        var runtimeCode: Int? = null
        var diagnostic = LiveprogDiagnostic()
        var failure: String? = null
        var terminal = synchronized(lock) { obsolete(request) }
        try {
            while (terminal == null && candidate == null) {
                terminal = synchronized(lock) { obsolete(request) }
                if (terminal != null) break
                val prepared = native.prepare(request.source.copyOf())
                candidate = prepared.candidate.takeIf { it > 0 }
                generation = prepared.generation
                runtimeCode = prepared.runtimeCode
                diagnostic = prepared.diagnostic
                synchronized(lock) {
                    terminal = obsolete(request)
                    if (terminal == null) {
                        when {
                            runtimeCode == 0 && candidate == null -> lock.wait(10)
                            runtimeCode == 1 && candidate != null -> Unit
                            runtimeCode == 0 || runtimeCode == 1 -> {
                                failure = "Inconsistent native preparation candidate"
                                terminal = LiveprogTerminal.FAILED
                            }
                            else -> terminal = terminalForRuntime(prepared.runtimeCode)
                        }
                    }
                }
            }
            while (terminal == null) {
                synchronized(lock) {
                    terminal = obsolete(request)
                    if (terminal == null) {
                        // Native publication attempts admission once. Submission cannot overtake its commit.
                        val published = native.publish(candidate!!, request.enabled)
                        runtimeCode = published.runtimeCode
                        when (published) {
                            LiveprogPublish.PUBLISHED -> {
                                candidate = null // Ownership transferred to native runtime.
                                terminal = LiveprogTerminal.PUBLISHED
                            }
                            LiveprogPublish.BUSY -> lock.wait(10)
                            else -> terminal = terminalForRuntime(published.runtimeCode)
                        }
                    }
                }
            }
        } catch (error: Exception) {
            failure = error.message ?: error.javaClass.simpleName
            terminal = synchronized(lock) { obsolete(request) } ?: LiveprogTerminal.FAILED
        } finally {
            candidate?.let {
                try { native.discard(it) }
                catch (error: Exception) {
                    failure = error.message ?: error.javaClass.simpleName
                    // Still deliver this request's terminal and continue draining accepted work.
                }
            }
        }
        val result = LiveprogResult(request.id, generation, request.path, request.source,
            terminal, runtimeCode, diagnostic, failure)
        // Neither the submission lock nor any native control scope is held here.
        try { listener(result) } catch (_: Exception) { /* A listener cannot strand later requests. */ }
    }
}
