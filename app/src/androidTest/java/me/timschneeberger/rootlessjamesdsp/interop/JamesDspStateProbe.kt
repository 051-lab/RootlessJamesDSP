package me.timschneeberger.rootlessjamesdsp.interop

/**
 * Test-only native state probe for the sample-rate regression tests.
 *
 * The native implementation lives in JamesDspWrapper.cpp and is only ever
 * reachable from this class, which exists exclusively in the androidTest
 * source set. It reads the engine's sample-rate state fields directly
 * (trueSampleRate, fs, enableASRC, directSampleRate) without any locking,
 * which is safe because the instrumented tests drive the engine from a
 * single thread.
 *
 * @return [trueSampleRate, fs, enableASRC, directSampleRate]
 */
object JamesDspStateProbe {
    external fun getSamplingState(self: JamesDspHandle): FloatArray
}