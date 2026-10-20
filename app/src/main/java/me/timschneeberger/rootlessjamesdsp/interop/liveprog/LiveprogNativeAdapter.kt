package me.timschneeberger.rootlessjamesdsp.interop.liveprog

/** Narrow JNI boundary; engine ownership remains with the local engine. */
interface LiveprogCandidateCalls {
    fun prepare(handle: Long, source: ByteArray): LiveprogNativePrepared
    fun publish(handle: Long, candidate: Long, enabled: Boolean): Int
    fun discard(handle: Long, candidate: Long): Int
}

/** Serialized worker only. Borrows a stable handle; close the coordinator before freeing the engine. */
class LiveprogNativeAdapter(private val handle: Long, private val calls: LiveprogCandidateCalls) : LiveprogNative {
    init { require(handle > 0) { "Invalid native engine handle" } }
    private var closed = false

    override fun prepare(source: ByteArray): LiveprogPrepared {
        check(!closed) { "Native adapter is closed" }
        val result = calls.prepare(handle, source)
        return LiveprogPrepared(result.candidate, result.generation, result.runtimeCode,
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

    override fun close() { closed = true }

}
