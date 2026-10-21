package me.timschneeberger.rootlessjamesdsp.interop.liveprog

/** Owned JNI payload. Runtime revision is captured before preparation; engine identity belongs to the adapter. */
class LiveprogNativePrepared(
    val candidate: Long,
    val runtimeRevision: Long,
    val runtimeCode: Int,
    val loadCode: Int,
    val diagnosticKind: Int,
    val section: Int,
    val sourceLine: Long,
    val sectionLine: Long,
    val message: String
)
