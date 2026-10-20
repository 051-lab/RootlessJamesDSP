package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.security.MessageDigest

enum class LiveprogTerminal { PUBLISHED, FAILED, SUPERSEDED, CANCELLED }
enum class LiveprogPublish(val runtimeCode: Int) {
    PUBLISHED(1), BUSY(0), INVALID(-1), CLOSED(-2), STALE(-3), REJECTED(-4), FAILED(-5)
}
data class LiveprogDiagnostic(
    val loadCode: Int = 0, val kind: Int = 0, val section: Int = 0,
    val sourceLine: Long = 0, val sectionLine: Long = 0, val message: String = ""
)
data class LiveprogPrepared(
    val candidate: Long = 0, val generation: Long = 0, val runtimeCode: Int = 1,
    val diagnostic: LiveprogDiagnostic = LiveprogDiagnostic()
)

class LiveprogResult(
    val requestId: Long,
    val generation: Long,
    val path: String,
    source: ByteArray,
    val terminal: LiveprogTerminal,
    val runtimeCode: Int? = null,
    val diagnostic: LiveprogDiagnostic = LiveprogDiagnostic(),
    val failure: String? = null
) {
    private val bytes = source.copyOf()
    val source: ByteArray get() = bytes.copyOf()
    val sourceHash: String = MessageDigest.getInstance("SHA-256").digest(bytes).let { digest ->
        val hex = "0123456789abcdef"
        buildString(64) {
            for (byte in digest) {
                val value = byte.toInt() and 255
                append(hex[value ushr 4]); append(hex[value and 15])
            }
        }
    }
}

/** Implementations own candidates until publication succeeds or discard returns. */
interface LiveprogNative {
    fun prepare(source: ByteArray): LiveprogPrepared
    fun publish(candidate: Long, enabled: Boolean): LiveprogPublish
    fun discard(candidate: Long)
    fun close()
}
