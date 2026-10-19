package me.timschneeberger.rootlessjamesdsp.interop.liveprog

/** Owned JNI payload. Generation is the runtime revision captured before preparation. */
class LiveprogNativePrepared(
    val candidate: Long,
    val generation: Long,
    val runtimeCode: Int,
    val loadCode: Int,
    val diagnosticKind: Int,
    val section: Int,
    val sourceLine: Long,
    val sectionLine: Long,
    val message: String
)
