package me.timschneeberger.rootlessjamesdsp.dsp

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspStateProbe
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Regression tests for JamesDSPSetSampleRate's early-return contract and the
 * forceRefresh path that follow it.
 *
 * Every case drives the raw JNI wrapper directly (JamesDspWrapper) so that the
 * forceRefresh flag and resulting engine state are exactly observable. The
 * engine state is read through JamesDspStateProbe, a test-only native probe
 * returning {trueSampleRate, fs, enableASRC, directSampleRate}.
 *
 * The early-return in JamesDSPSetSampleRate happens BEFORE jdsp_lock is taken.
 * A regression that makes it unconditional (or one that clears enableASRC
 * without a full refresh) would show up here as a state mismatch, a timing
 * blowout, or a limiter reset that the no-refresh path must not perform.
 */
@RunWith(AndroidJUnit4::class)
class SamplingRateStateTransitionInstrumentedTest {
    private var handle: Long = 0L

    @After
    fun tearDown() {
        if (handle != 0L) {
            JamesDspWrapper.free(handle)
            handle = 0L
        }
    }

    private fun allocate(): Long {
        handle = JamesDspWrapper.alloc(NoOpCallbacks)
        assertTrue("engine allocation failed", handle != 0L)
        return handle
    }

    private fun state(): FloatArray = JamesDspStateProbe.getSamplingState(handle)

    private data class SamplingState(
        val trueSampleRate: Float,
        val fs: Float,
        val enableASRC: Float,
        val directSampleRate: Float,
    )

    private fun assertState(expectedTrue: Int, expectedFs: Int, expectedAsrc: Int, expectedDirect: Int, message: String = "") {
        val raw = state()
        val expected = SamplingState(
            expectedTrue.toFloat(),
            expectedFs.toFloat(),
            expectedAsrc.toFloat(),
            expectedDirect.toFloat(),
        )
        val actual = SamplingState(raw[0], raw[1], raw[2], raw[3])
        assertEquals("$message: trueSampleRate", expected.trueSampleRate, actual.trueSampleRate, STATE_TOLERANCE)
        assertEquals("$message: fs", expected.fs, actual.fs, STATE_TOLERANCE)
        assertEquals("$message: enableASRC", expected.enableASRC, actual.enableASRC, STATE_TOLERANCE)
        assertEquals("$message: directSampleRate", expected.directSampleRate, actual.directSampleRate, STATE_TOLERANCE)
    }

    private fun processLoudSine(seconds: Int = 1, sampleRate: Int = SAMPLE_RATE): Float {
        val block = FloatArray(BLOCK_FRAMES * 2)
        val out = FloatArray(BLOCK_FRAMES * 2)
        var frameOffset = 0
        val totalFrames = SAMPLE_RATE * seconds
        while (frameOffset < totalFrames) {
            val frames = minOf(BLOCK_FRAMES, totalFrames - frameOffset)
            for (frame in 0 until frames) {
                val sample = sin(2.0 * PI * 12_000.0 * (frameOffset + frame) / sampleRate).toFloat()
                block[frame * 2] = sample
                block[frame * 2 + 1] = sample
            }
            JamesDspWrapper.processFloat(handle, block, out, 0, frames * 2)
            frameOffset += frames
        }
        return JamesDspWrapper.getLimiterGainReduction(handle)
    }

    @Test
    fun selectingTheAlreadyDirectRateIsANoOpThatPreservesEngineState() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)

        val start = System.nanoTime()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)
        val elapsedMillis = (System.nanoTime() - start) / 1_000_000

        // Early-return contract: state must be untouched for the no-op call.
        assertState(SAMPLE_RATE, SAMPLE_RATE, 0, 1, "same-rate direct no-op")

        logElapsed("Case A: same-rate direct no-op", elapsedMillis)
        assertTrue(
            "Case A took ${elapsedMillis}ms which exceeds the CI-safe hard cap",
            elapsedMillis < CASE_A_HARD_CAP_MILLIS,
        )
    }

    @Test
    fun switchingFromDirect48kToDirect96kPerformsFullRefresh() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)

        val start = System.nanoTime()
        JamesDspWrapper.setDirectSamplingRate(handle, 96_000f, false)
        val elapsedMillis = (System.nanoTime() - start) / 1_000_000

        assertState(96_000, 96_000, 0, 1, "direct 48k -> direct 96k")

        logElapsed("Case B: direct 48k -> direct 96k", elapsedMillis)
        assertTrue(
            "Case B took ${elapsedMillis}ms which exceeds the CI-safe hard cap",
            elapsedMillis < MEANINGFUL_TRANSITION_HARD_CAP_MILLIS,
        )

        // The engine must still process correctly at the new route rate.
        assertTrue(JamesDspWrapper.isHandleValid(handle))
    }

    @Test
    fun switchingFromDirect96kBackToDirect48kRestoresBaseState() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, 96_000f, false)
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)

        assertState(SAMPLE_RATE, SAMPLE_RATE, 0, 1, "direct 96k -> direct 48k")
    }

    @Test
    fun switchingToNormal96kEngagesAsrcAtFixedFs() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)

        JamesDspWrapper.setSamplingRate(handle, 96_000f, false)

        // ASRC must be engaged: engine frame rate falls back to 48k while the
        // true input rate is 96k. directSampleRate must return to 0.
        assertState(96_000, 48_000, 1, 0, "normal 96k ASRC")
    }

    @Test
    fun switchingFromNormal96kToDirect96kDisengagesAsrc() {
        allocate()
        JamesDspWrapper.setSamplingRate(handle, 96_000f, false)
        assertState(96_000, 48_000, 1, 0, "initial normal 96k ASRC")

        JamesDspWrapper.setDirectSamplingRate(handle, 96_000f, false)

        assertState(96_000, 96_000, 0, 1, "normal 96k -> direct 96k")
    }

    @Test
    fun forceRefreshAtSameRateResetsLimiterButKeepsState() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)
        assertTrue(JamesDspWrapper.setLimiter(handle, -1f, 60f))

        val reductionBefore = processLoudSine()
        assertTrue(
            "limiter should engage during loud sine, got reduction=$reductionBefore",
            reductionBefore > MIN_TRUE_PEAK_REDUCTION_DB,
        )

        val start = System.nanoTime()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), true)
        val elapsedMillis = (System.nanoTime() - start) / 1_000_000

        // forceRefresh bypasses the early-return and runs the full refresh
        // path. JLimiterRefreshSampleRate must have reset the limiter state.
        val reductionAfterReset = JamesDspWrapper.getLimiterGainReduction(handle)
        assertEquals(
            "force refresh must reset the limiter (JLimiterResetState)",
            0f,
            reductionAfterReset,
            0f,
        )

        // ...while the sampling state itself must be unchanged.
        assertState(SAMPLE_RATE, SAMPLE_RATE, 0, 1, "force refresh at same rate")

        logElapsed("Case F: forced same-rate refresh", elapsedMillis)
        assertTrue(
            "Case F took ${elapsedMillis}ms which exceeds the CI-safe hard cap",
            elapsedMillis < MEANINGFUL_TRANSITION_HARD_CAP_MILLIS,
        )

        // The engine must still function after the forced refresh.
        val reductionAfter = processLoudSine()
        assertTrue(
            "limiter should re-engage after forced refresh, got reduction=$reductionAfter",
            reductionAfter > MIN_TRUE_PEAK_REDUCTION_DB,
        )
    }

    @Test
    fun sameRateNoOpMustNotResetLimiterState() {
        allocate()
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)
        assertTrue(JamesDspWrapper.setLimiter(handle, -1f, 60f))

        val reductionBefore = processLoudSine()
        assertTrue(
            "limiter should engage during loud sine, got reduction=$reductionBefore",
            reductionBefore > MIN_TRUE_PEAK_REDUCTION_DB,
        )

        // The no-op path must be a true no-op: the limiter's running state is
        // preserved because JLimiterRefreshSampleRate is only reached on the
        // full refresh path.
        JamesDspWrapper.setDirectSamplingRate(handle, SAMPLE_RATE.toFloat(), false)
        val reductionAfterNoOp = JamesDspWrapper.getLimiterGainReduction(handle)

        assertTrue(
            "same-rate no-op must not reset the limiter: $reductionBefore -> $reductionAfterNoOp",
            abs(reductionAfterNoOp - reductionBefore) < LIMITER_STATE_TOLERANCE_DB,
        )
    }

    @Test
    fun allSupportedRatesEndInAConsistentState() {
        allocate()
        // Route rates supported at the engine level: 44.1k, 48k, 88.2k, 96k.
        for (sampleRate in SUPPORTED_SAMPLE_RATES) {
            JamesDspWrapper.setDirectSamplingRate(handle, sampleRate.toFloat(), false)
            assertState(
                sampleRate,
                sampleRate,
                0,
                1,
                "direct route rate $sampleRate",
            )
            assertTrue("handle invalid after direct rate $sampleRate", JamesDspWrapper.isHandleValid(handle))
        }
        // Non-direct (ASRC) route at the same rates. ASRC engages only above
        // 48k; its internal fs anchors at 44.1k for 88.2k and 48k for 96k.
        val expectedFs = mapOf(
            44_100 to 44_100,
            48_000 to 48_000,
            88_200 to 44_100,
            96_000 to 48_000,
        )
        for (sampleRate in SUPPORTED_SAMPLE_RATES) {
            JamesDspWrapper.setSamplingRate(handle, sampleRate.toFloat(), false)
            val asrc = if (sampleRate > 48_000) 1 else 0
            assertState(sampleRate, expectedFs.getValue(sampleRate), asrc, 0, "normal route rate $sampleRate")
            assertTrue("handle invalid after normal rate $sampleRate", JamesDspWrapper.isHandleValid(handle))
        }
    }

    private fun logElapsed(case: String, elapsedMillis: Long) {
        if (elapsedMillis > SOFT_DIAGNOSTIC_BUDGET_MILLIS) {
            Log.w(TAG, "$case took ${elapsedMillis}ms (diagnostic budget ${SOFT_DIAGNOSTIC_BUDGET_MILLIS}ms exceeded)")
        } else {
            Log.i(TAG, "$case took ${elapsedMillis}ms")
        }
    }

    private object NoOpCallbacks : JamesDspWrapper.JamesDspCallbacks {
        override fun onLiveprogOutput(message: String) {}
        override fun onLiveprogExec(id: String) {}
        override fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?) {}
        override fun onVdcParseError() {}
        override fun onConvolverParseError(errorCode: me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage.ConvolverErrorCode) {}
    }

    companion object {
        private const val TAG = "SamplingRateStateTest"
        private const val SAMPLE_RATE = 48_000
        private const val BLOCK_FRAMES = 1_024
        private const val STATE_TOLERANCE = 0.001f
        private const val MIN_TRUE_PEAK_REDUCTION_DB = 0.5f
        private const val LIMITER_STATE_TOLERANCE_DB = 0.01f

        // Phase 5: the hard cap must stay generous enough to never flake on
        // noisy admins/CI, while the soft diagnostic budget is a warning-only
        // threshold that points at regressions without failing good devices.
        private const val CASE_A_HARD_CAP_MILLIS = 2_000L
        private const val MEANINGFUL_TRANSITION_HARD_CAP_MILLIS = 5_000L
        private const val SOFT_DIAGNOSTIC_BUDGET_MILLIS = 150L

        private val SUPPORTED_SAMPLE_RATES = intArrayOf(44_100, 48_000, 88_200, 96_000)
    }
}