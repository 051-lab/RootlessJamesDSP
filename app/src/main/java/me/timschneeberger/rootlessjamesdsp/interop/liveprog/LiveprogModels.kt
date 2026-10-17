package me.timschneeberger.rootlessjamesdsp.interop.liveprog

enum class LiveprogTerminal { PUBLISHED, FAILED, SUPERSEDED, CANCELLED }
enum class LiveprogPublish { PUBLISHED, BUSY, FAILED }
data class LiveprogPrepared(val candidate: Long, val generation: Long)

class LiveprogResult(
    val requestId: Long,
    val generation: Long,
    val path: String,
    source: ByteArray,
    val terminal: LiveprogTerminal
) {
    private val bytes = source.copyOf()
    val source: ByteArray get() = bytes.copyOf()
}

/** Implementations own candidates until publication succeeds or discard returns. */
interface LiveprogNative {
    fun prepare(source: ByteArray): LiveprogPrepared
    fun publish(candidate: Long, enabled: Boolean): LiveprogPublish
    fun discard(candidate: Long)
    fun close()
}
