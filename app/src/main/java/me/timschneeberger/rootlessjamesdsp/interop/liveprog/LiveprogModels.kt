package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.security.MessageDigest

enum class LiveprogTerminal { PUBLISHED, FAILED, SUPERSEDED, CANCELLED }
enum class LiveprogPublish(val runtimeCode: Int) {
    PUBLISHED(1), BUSY(0), INVALID(-1), CLOSED(-2), STALE(-3), REJECTED(-4), FAILED(-5)
}
data class LiveprogDiagnostic(
    val loadCode: Int = 0, val kind: Int = 0, val section: Int = 0,
    val sourceLine: Long = 0, val sectionLine: Long = 0, val message: String = ""
) : java.io.Serializable
data class LiveprogPrepared(
    val candidate: Long = 0, val runtimeRevision: Long = 0, val runtimeCode: Int = 1,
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
    val failure: String? = null,
    val runtimeRevision: Long? = null,
    val sourceHash: String = liveprogSourceHash(source),
    val documentToken: String? = null
) {
    private val bytes = source.copyOf()
    val source: ByteArray get() = bytes.copyOf()
    fun submission() = LiveprogSubmission(requestId, generation, path, sourceHash, documentToken)
    fun completion() = LiveprogCompletion(submission(), terminal, diagnostic, failure)

}

internal fun liveprogSourceHash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).let { digest ->
        val hex = "0123456789abcdef"
        buildString(64) {
            for (byte in digest) {
                val value = byte.toInt() and 255
                append(hex[value ushr 4]); append(hex[value and 15])
            }
        }
    }

/** Implementations own candidates until publication succeeds or discard returns. */
interface LiveprogNative {
    val engineGeneration: Long
    fun prepare(source: ByteArray): LiveprogPrepared
    fun prepare(source: ByteArray, initialParameters: List<LiveprogInitialParameter>): LiveprogPrepared {
        check(initialParameters.isEmpty()) { "Initial LiveProg parameters unavailable" }
        return prepare(source)
    }
    fun publish(candidate: Long, enabled: Boolean): LiveprogPublish
    fun discard(candidate: Long)
    fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome =
        throw UnsupportedOperationException("Native controls unavailable")
    fun drainOutput(): Long = 0
    fun close()
}

enum class LiveprogControlOperation(val nativeCode: Int) { ENABLED(1), FROZEN(2), PARAMETER(3), VARIABLES(4) }
enum class LiveprogControlStatus { APPLIED, SNAPSHOT, RELOAD_REQUIRED, REJECTED, FAILED, CANCELLED }
data class LiveprogVariable(val name: String, val value: Float)
class LiveprogControlOutcome(
    val runtimeCode: Int, val parameterCode: Int = 0, val runtimeRevision: Long = 0,
    variables: List<LiveprogVariable> = emptyList()
) {
    val variables: List<LiveprogVariable> = java.util.Collections.unmodifiableList(ArrayList(variables))
}
class LiveprogControlResult(
    val requestId: Long, val operation: LiveprogControlOperation, val status: LiveprogControlStatus,
    val runtimeCode: Int? = null, val parameterCode: Int = 0, val generation: Long = 0,
    variables: List<LiveprogVariable> = emptyList(), val failure: String? = null,
    val runtimeRevision: Long? = null
) {
    val variables: List<LiveprogVariable> = java.util.Collections.unmodifiableList(ArrayList(variables))
}
data class LiveprogOutputStatus(val dropped: Long = 0, val failure: String? = null, val generation: Long = 0)

/** Owned metadata only; no script bytes cross the UI message boundary. */
data class LiveprogSubmission(
    val requestId: Long, val generation: Long, val path: String,
    val sourceHash: String, val documentToken: String?
) : java.io.Serializable
data class LiveprogCompletion(
    val submission: LiveprogSubmission, val terminal: LiveprogTerminal,
    val diagnostic: LiveprogDiagnostic, val failure: String?
) : java.io.Serializable

/** Candidate-time scalar seed; source assignments still win. */
data class LiveprogInitialParameter(val name: String, val value: Float)
