package me.timschneeberger.rootlessjamesdsp.dsp

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspLocalEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

/**
 * Device benchmark. Results are emitted as DARWIN_BENCH CSV log lines so they
 * can be captured with logcat without adding a benchmark dependency.
 */
@RunWith(AndroidJUnit4::class)
class DarwinPerformanceInstrumentedTest {
    @Test
    fun benchmarkLegacyAndCorrectedDarwinAtSupportedRouteRates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val legacy = FloatArray(256).apply {
            this[0] = 0.25f
            this[1] = 0.5f
            this[2] = 0.25f
        }
        val corrected = DarwinOversampling.prepareImpulse(legacy).samples

        Log.i(
            TAG,
            "DARWIN_BENCH mode,rate_hz,frames,harmonic,taps,avg_us,max_us," +
                "deadline_pct_avg,deadline_pct_max,thread_allocations," +
                "native_heap_delta_bytes,coefficient_copy_bytes",
        )
        for ((mode, impulse) in arrayOf("legacy" to legacy, "corrected" to corrected)) {
            for (sampleRate in SAMPLE_RATES) {
                for (frames in BLOCK_FRAMES) {
                    for (harmonic in booleanArrayOf(false, true)) {
                        val nativeHeapBefore = Debug.getNativeHeapAllocatedSize()
                        JamesDspLocalEngine(context, reportSampleRate = false).use { engine ->
                            engine.setDirectSamplingRate(sampleRate.toFloat())
                            assertTrue(engine.reserveProcessingFrames(frames))
                            assertTrue(engine.setOutputControl(-0.1f, 60f, 0f))
                            assertTrue(engine.setOutputLimiterEnabled(true))
                            assertTrue(engine.setVacuumTube(harmonic, 0f))
                            assertTrue(engine.setVacuumTubeHarmonicGain(if (harmonic) 0.25f else 0f))
                            assertTrue(engine.setConvolverCoefficients(impulse, impulse.size))
                            val nativeHeapDelta =
                                Debug.getNativeHeapAllocatedSize() - nativeHeapBefore

                            val input = FloatArray(frames * 2) { index ->
                                (0.2 * sin(2.0 * PI * 997.0 * (index / 2) / sampleRate)).toFloat()
                            }
                            val output = FloatArray(input.size)
                            repeat(WARMUP_BLOCKS) { engine.processFloat(input, output) }

                            runCatching { Debug.startAllocCounting() }
                            val allocationsBefore = runCatching {
                                Debug.getThreadAllocCount()
                            }.getOrDefault(-1)
                            var totalNanos = 0L
                            var maxNanos = 0L
                            repeat(MEASURED_BLOCKS) {
                                val start = System.nanoTime()
                                engine.processFloat(input, output)
                                val elapsed = System.nanoTime() - start
                                totalNanos += elapsed
                                if (elapsed > maxNanos)
                                    maxNanos = elapsed
                            }
                            val allocationsAfter = runCatching {
                                Debug.getThreadAllocCount()
                            }.getOrDefault(-1)
                            runCatching { Debug.stopAllocCounting() }

                            assertTrue(output.all(Float::isFinite))
                            val averageNanos = totalNanos.toDouble() / MEASURED_BLOCKS
                            val deadlineNanos = frames * 1_000_000_000.0 / sampleRate
                            val allocationDelta = if (
                                allocationsBefore >= 0 && allocationsAfter >= allocationsBefore
                            ) allocationsAfter - allocationsBefore else -1
                            Log.i(
                                TAG,
                                "DARWIN_BENCH $mode,$sampleRate,$frames,$harmonic," +
                                    "${impulse.size},${averageNanos / 1_000.0}," +
                                    "${maxNanos / 1_000.0}," +
                                    "${averageNanos * 100.0 / deadlineNanos}," +
                                    "${maxNanos * 100.0 / deadlineNanos}," +
                                    "$allocationDelta,$nativeHeapDelta," +
                                    "${impulse.size * Float.SIZE_BYTES * 2}",
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "DarwinPerformance"
        private const val WARMUP_BLOCKS = 32
        private const val MEASURED_BLOCKS = 200
        private val SAMPLE_RATES = intArrayOf(44_100, 48_000, 88_200, 96_000)
        private val BLOCK_FRAMES = intArrayOf(128, 256, 512, 1_024, 4_096)
    }
}
