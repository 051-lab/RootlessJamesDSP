package me.timschneeberger.rootlessjamesdsp.interop.liveprog

/** Transport arrays are copied into immutable snapshots by the worker adapter. */
class LiveprogNativeControl(val runtimeCode: Int, val parameterCode: Int, val runtimeRevision: Long,
    val names: Array<String>, val values: FloatArray)
