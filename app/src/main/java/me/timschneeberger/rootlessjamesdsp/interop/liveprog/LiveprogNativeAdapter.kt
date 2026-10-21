package me.timschneeberger.rootlessjamesdsp.interop.liveprog

/** Narrow JNI boundary used by the serialized control worker. */
interface LiveprogCandidateCalls {
    fun prepare(handle: Long, source: ByteArray): LiveprogNativePrepared
    fun prepareWithInitialParameters(handle: Long, source: ByteArray, names: Array<ByteArray>, values: FloatArray): LiveprogNativePrepared =
        error("Initial LiveProg parameters unavailable")
    fun publish(handle: Long, candidate: Long, enabled: Boolean): Int
    fun discard(handle: Long, candidate: Long): Int
    fun control(handle: Long, operation: Int, name: ByteArray?, value: Float): LiveprogNativeControl =
        error("Native controls unavailable")
    fun drainOutput(handle: Long): Long = 0
}

/** Serialized worker only. Optional release runs once, after the coordinator's final cleanup/drain. */
class LiveprogNativeAdapter(
    private val handle: Long,
    private val calls: LiveprogCandidateCalls,
    private val release: () -> Unit = {}
) : LiveprogNative {
    init { require(handle > 0) { "Invalid native engine handle" } }
    override val engineGeneration: Long get() = handle
    private var closed = false

    override fun prepare(source: ByteArray): LiveprogPrepared {
        check(!closed) { "Native adapter is closed" }
        return prepared(calls.prepare(handle, source))
    }

    override fun prepare(source: ByteArray, initialParameters: List<LiveprogInitialParameter>): LiveprogPrepared {
        check(!closed) { "Native adapter is closed" }
        if (initialParameters.isEmpty()) return prepare(source)
        val names = initialParameters.map { it.name.toByteArray(Charsets.UTF_8) }.toTypedArray()
        val values = FloatArray(initialParameters.size) { initialParameters[it].value }
        return prepared(calls.prepareWithInitialParameters(handle, source, names, values))
    }

    private fun prepared(result: LiveprogNativePrepared): LiveprogPrepared {
        return LiveprogPrepared(result.candidate, result.runtimeRevision, result.runtimeCode,
            LiveprogDiagnostic(result.loadCode, result.diagnosticKind, result.section,
                result.sourceLine, result.sectionLine, result.message))
    }

    override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish {
        check(!closed) { "Native adapter is closed" }
        val code = calls.publish(handle, candidate, enabled)
        return LiveprogPublish.entries.firstOrNull { it.runtimeCode == code }
            ?: error("Unexpected native publication code: $code")
    }

    override fun discard(candidate: Long) {
        check(!closed) { "Native adapter is closed" }
        val code = calls.discard(handle, candidate)
        check(code == 1 || code == -1 || code == -2) { "Native candidate cleanup failed: $code" }
    }

    override fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome {
        check(!closed) { "Native adapter is closed" }
        val result = calls.control(handle, operation.nativeCode, name?.toByteArray(Charsets.UTF_8), value)
        check(result.names.size == result.values.size) { "Invalid native variable snapshot" }
        val variables = result.names.indices.map { LiveprogVariable(result.names[it], result.values[it]) }
        return LiveprogControlOutcome(result.runtimeCode, result.parameterCode, result.runtimeRevision, variables)
    }

    override fun drainOutput(): Long {
        check(!closed) { "Native adapter is closed" }
        return calls.drainOutput(handle)
    }

    override fun close() {
        if (closed) return
        closed = true
        release()
    }

}
