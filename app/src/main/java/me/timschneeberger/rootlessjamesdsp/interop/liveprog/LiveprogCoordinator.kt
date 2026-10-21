package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CompletableFuture

/** Owns all native candidate operations on one control worker, independently of audio processing. */
class LiveprogCoordinator(
    private val native: LiveprogNative,
    private val listener: (LiveprogResult) -> Unit,
    private val outputListener: (LiveprogOutputStatus) -> Unit,
    private val startedListener: (LiveprogSubmission) -> Unit = {}
) : AutoCloseable {
    constructor(native: LiveprogNative, listener: (LiveprogResult) -> Unit) : this(native, listener, {})
    private sealed interface Work
    private class Request(val id: Long, val source: ByteArray, val path: String, val enabled: Boolean, val documentToken: String?, initial: List<LiveprogInitialParameter>) : Work {
        val initialParameters: List<LiveprogInitialParameter> = java.util.Collections.unmodifiableList(ArrayList(initial))
        val sourceHash = liveprogSourceHash(source)
    }
    private data class Command(val id: Long, val operation: LiveprogControlOperation, val name: String?,
        val value: Float, val completion: CompletableFuture<LiveprogControlResult>) : Work

    // Cancelling the returned future only cancels observation; close() controls native cancellation.
    fun setEnabled(enabled: Boolean) = enqueue(LiveprogControlOperation.ENABLED, null, if (enabled) 1f else 0f)
    fun setFrozen(frozen: Boolean) = enqueue(LiveprogControlOperation.FROZEN, null, if (frozen) 1f else 0f)
    fun setParameter(name: String, value: Float) = enqueue(LiveprogControlOperation.PARAMETER, name, value)
    fun requestVariables() = enqueue(LiveprogControlOperation.VARIABLES, null, 0f)

    private fun enqueue(operation: LiveprogControlOperation, name: String?, value: Float): CompletableFuture<LiveprogControlResult> =
        synchronized(lock) {
            val completion = CompletableFuture<LiveprogControlResult>()
            pending.addLast(Command(nextId(), operation, name, value, completion))
            lock.notifyAll()
            completion
        }

    private fun nextId(): Long {
        check(!closed && native.engineGeneration == engineGeneration) { "LiveProg coordinator is closed or retired" }
        check(sequence < Long.MAX_VALUE) { "LiveProg request IDs exhausted" }
        return ++sequence
    }
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") // JVM monitor supports timed BUSY retry and wakeup.
    private val lock = Object()
    private val pending = ArrayDeque<Work>()
    private val stopped = CountDownLatch(1)
    private var closed = false
    private val engineGeneration = native.engineGeneration.also { require(it > 0) }
    private var sequence = 0L
    private var latestSource = 0L
    private val worker = Thread(::run, "JDSP LiveProg control").apply { isDaemon = true; start() }

    fun submit(source: ByteArray, path: String, enabled: Boolean, documentToken: String? = null,
        initialParameters: List<LiveprogInitialParameter> = emptyList()): Long = synchronized(lock) {
        val request = Request(nextId(), source.copyOf(), path, enabled, documentToken, initialParameters)
        latestSource = request.id
        pending.addLast(request)
        lock.notifyAll()
        request.id
    }

    /** Stop submissions immediately; an enclosing callback/monitor must return before joining. */
    fun requestClose() {
        synchronized(lock) { closed = true; lock.notifyAll() }
    }

    override fun close() {
        requestClose()
        // A completion listener runs on this worker and may close its own coordinator.
        if (Thread.currentThread() !== worker) stopped.await()
    }

    private fun run() {
        try {
            while (true) {
                val (work, done) = synchronized(lock) {
                    if (pending.isEmpty() && !closed) lock.wait(20)
                    Pair(pending.pollFirst(), closed && pending.isEmpty())
                }
                when (work) {
                    is Request -> process(work)
                    is Command -> processControl(work)
                    null -> Unit
                }
                if (done) break
                drainOutput()
            }
        } finally {
            try { drainOutput() }
            finally { try { native.close() } finally { stopped.countDown() } }
        }
    }

    private fun drainOutput() {
        val status = try { LiveprogOutputStatus(native.drainOutput(), generation = engineGeneration) }
        catch (error: Exception) { LiveprogOutputStatus(failure = error.message ?: error.javaClass.simpleName, generation = engineGeneration) }
        if (status.dropped != 0L || status.failure != null) {
            try { outputListener(status) } catch (_: Exception) { /* Do not strand accepted work. */ }
        }
    }

    private fun processControl(command: Command) {
        var outcome: LiveprogControlOutcome? = null
        var status: LiveprogControlStatus? = null
        var failure: String? = null
        try {
            while (status == null) {
                synchronized(lock) {
                    if (closed || native.engineGeneration != engineGeneration) status = LiveprogControlStatus.CANCELLED
                    else {
                        val current = native.control(command.operation, command.name, command.value)
                        outcome = current
                        status = when (current.runtimeCode) {
                            0 -> { lock.wait(10); null }
                            -2 -> LiveprogControlStatus.CANCELLED
                            -4 -> LiveprogControlStatus.REJECTED
                            1 -> when (command.operation) {
                                LiveprogControlOperation.VARIABLES -> LiveprogControlStatus.SNAPSHOT
                                LiveprogControlOperation.PARAMETER -> when (current.parameterCode) {
                                    1 -> LiveprogControlStatus.APPLIED
                                    2 -> LiveprogControlStatus.RELOAD_REQUIRED
                                    0 -> LiveprogControlStatus.REJECTED
                                    else -> LiveprogControlStatus.FAILED
                                }
                                else -> LiveprogControlStatus.APPLIED
                            }
                            else -> LiveprogControlStatus.FAILED
                        }
                    }
                }
            }
        } catch (error: Exception) {
            status = LiveprogControlStatus.FAILED
            failure = error.message ?: error.javaClass.simpleName
        }
        val result = LiveprogControlResult(command.id, command.operation, checkNotNull(status),
            outcome?.runtimeCode, outcome?.parameterCode ?: 0, engineGeneration,
            outcome?.variables ?: emptyList(), failure, outcome?.runtimeRevision)
        // Completing a future may execute caller code, including close(). Native/queue scopes have ended.
        command.completion.complete(result)
    }

    private fun obsolete(request: Request): LiveprogTerminal? = when {
        closed -> LiveprogTerminal.CANCELLED
        native.engineGeneration != engineGeneration -> LiveprogTerminal.SUPERSEDED
        request.id != latestSource -> LiveprogTerminal.SUPERSEDED
        else -> null
    }

    private fun terminalForRuntime(code: Int): LiveprogTerminal = when (code) {
        -3 -> LiveprogTerminal.SUPERSEDED
        -2 -> LiveprogTerminal.CANCELLED
        else -> LiveprogTerminal.FAILED
    }

    private fun process(request: Request) {
        // This event and the terminal are ordered on control, outside queue/native locks.
        try {
            startedListener(LiveprogSubmission(request.id, engineGeneration, request.path,
                request.sourceHash, request.documentToken))
        } catch (_: Exception) { /* A retired view cannot strand accepted work. */ }
        var candidate: Long? = null
        var runtimeRevision: Long? = null
        var runtimeCode: Int? = null
        var diagnostic = LiveprogDiagnostic()
        var failure: String? = null
        var terminal = synchronized(lock) { obsolete(request) }
        try {
            while (terminal == null && candidate == null) {
                terminal = synchronized(lock) { obsolete(request) }
                if (terminal != null) break
                val prepared = native.prepare(request.source.copyOf(), request.initialParameters)
                candidate = prepared.candidate.takeIf { it > 0 }
                runtimeRevision = prepared.runtimeRevision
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
        val result = LiveprogResult(request.id, engineGeneration, request.path, request.source,
            terminal, runtimeCode, diagnostic, failure, runtimeRevision, request.sourceHash, request.documentToken)
        // Neither the submission lock nor any native control scope is held here.
        try { listener(result) } catch (_: Exception) { /* A listener cannot strand later requests. */ }
    }
}
