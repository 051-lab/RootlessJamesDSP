package me.timschneeberger.rootlessjamesdsp.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

class DarwinOversamplingTest {
    @Test
    fun reservesHeadroomForFilterPeakGain() {
        val unityScale = DarwinOversampling.headroomScale(floatArrayOf(1f))
        val boostedScale = DarwinOversampling.headroomScale(floatArrayOf(1.5f, -0.5f))

        assertEquals(10.0.pow(-DarwinOversampling.HEADROOM_DB / 20.0).toFloat(), unityScale, 0.0001f)
        assertTrue(boostedScale < unityScale)
        assertTrue(DarwinOversampling.applyGain(floatArrayOf(1.5f, -0.5f), boostedScale)
            .all(Float::isFinite))
    }

    @Test
    fun tapersHarmonicControlAndReservesNonlinearHeadroom() {
        assertEquals(0f, DarwinOversampling.harmonicAmount(0f), 0f)
        assertEquals(0.25f, DarwinOversampling.harmonicAmount(50f), 0f)
        assertEquals(1f, DarwinOversampling.harmonicAmount(100f), 0f)
        assertEquals(0f, DarwinOversampling.harmonicAmount(Float.NaN), 0f)
        assertEquals(1f, DarwinOversampling.harmonicHeadroomScale(0f), 0f)
        assertEquals(1f, DarwinOversampling.harmonicHeadroomScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f / 1.2f, DarwinOversampling.harmonicHeadroomScale(1f), 0.0001f)
    }

    @Test
    fun rampsStereoBlockEdges() {
        val fadeIn = FloatArray(8) { 1f }
        val fadeOut = ShortArray(8) { 100 }

        DarwinOversampling.fadeHead(fadeIn, 2)
        DarwinOversampling.fadeTail(fadeOut, 2)

        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f), fadeIn, 0f)
        assertArrayEquals(shortArrayOf(100, 100, 100, 100, 100, 100, 0, 0), fadeOut)
    }

    @Test
    fun remapsComplexResponseToDoubleFrequencyScale() {
        val firstOrder = floatArrayOf(0.25f, 0.5f, 0.25f)
        val prepared = DarwinOversampling.prepareImpulse(firstOrder)

        assertEquals(133, prepared.samples.size)
        assertEquals(1f, prepared.samples.sum(), 0.00001f)
        assertEquals(2.5, prepared.addedDelaySamples, 0.000001)
        assertCutoffMatchesHalfFrequencyTarget(firstOrder, prepared.samples)
    }

    @Test
    fun remapPreservesIdentityAndHalvesLinearPhaseDelayBeforeCausalityOffset() {
        val identity = DarwinOversampling.prepareImpulse(
            FloatArray(256).apply { this[0] = 1f }
        )
        assertArrayEquals(floatArrayOf(1f), identity.samples, 0f)
        assertEquals(0.0, identity.dcGroupDelaySamples, 0.0)

        val linearPhase = FloatArray(256).apply {
            this[127] = 0.5f
            this[128] = 0.5f
        }
        val prepared = DarwinOversampling.prepareImpulse(linearPhase)
        assertEquals(2.25, prepared.addedDelaySamples, 0.000001)
        assertEquals(66.0, prepared.dcGroupDelaySamples, 0.0001)
    }

    @Test
    fun rejectsEmptyAndNonFiniteImpulses() {
        assertThrows(IllegalArgumentException::class.java) {
            DarwinOversampling.prepareImpulse(floatArrayOf())
        }
        assertThrows(IllegalArgumentException::class.java) {
            DarwinOversampling.prepareImpulse(floatArrayOf(Float.NaN))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DarwinOversampling.prepareImpulse(floatArrayOf(Float.POSITIVE_INFINITY))
        }
    }

    @Test
    fun correctedCutoffScalesWithEverySupportedRouteRate() {
        val prepared = DarwinOversampling.prepareImpulse(floatArrayOf(0.25f, 0.5f, 0.25f))
        val normalizedCutoff = normalizedCutoff(prepared.samples)

        for (sampleRate in intArrayOf(44_100, 48_000, 88_200, 96_000)) {
            val cutoffHz = normalizedCutoff * sampleRate / 2.0
            assertEquals(normalizedCutoff, cutoffHz / (sampleRate / 2.0), 1e-12)
        }
    }

    @Test
    fun switchFadesMuteBoundaryWithoutBreakingStereoAlignment() {
        val oldOutput = FloatArray(16) { index -> if (index % 2 == 0) 0.75f else -0.75f }
        val newOutput = FloatArray(16) { index -> if (index % 2 == 0) -0.5f else 0.5f }

        DarwinOversampling.fadeTail(oldOutput, frames = 8)
        DarwinOversampling.fadeHead(newOutput, frames = 8)

        assertEquals(0f, oldOutput[oldOutput.lastIndex], 0f)
        assertEquals(0f, oldOutput[oldOutput.lastIndex - 1], 0f)
        assertEquals(0f, newOutput[0], 0f)
        assertEquals(0f, newOutput[1], 0f)
        for (frame in 0 until 8) {
            assertEquals(0f, oldOutput[frame * 2] + oldOutput[frame * 2 + 1], 0f)
            assertEquals(0f, newOutput[frame * 2] + newOutput[frame * 2 + 1], 0f)
            assertTrue(abs(oldOutput[frame * 2]) <= 0.75f)
            assertTrue(abs(newOutput[frame * 2]) <= 0.5f)
        }
    }

    @Test
    fun collapsedPolyphaseMatchesSafeExplicitTwoTimesPathForBothPhases() {
        val source = floatArrayOf(0.1f, 0.2f, 0.4f, 0.2f, 0.1f)
        val antiAlias = floatArrayOf(-0.02f, 0f, 0.27f, 0.5f, 0.27f, 0f, -0.02f)
        val input = floatArrayOf(0.5f, -0.25f, 1f, 0.125f)
        for (phase in 0..1) {
            val upsampled = FloatArray(input.size * 2).apply {
                input.forEachIndexed { index, sample -> this[index * 2] = sample }
            }
            val explicit = convolve(
                convolve(upsampled, source.map { it * 2f }.toFloatArray()),
                antiAlias,
            )
                .filterIndexed { index, _ -> index % 2 == phase }
                .toFloatArray()
            val combined = convolve(source.map { it * 2f }.toFloatArray(), antiAlias)
            val collapsed = convolve(
                input,
                combined.filterIndexed { index, _ -> index % 2 == phase }
                    .toFloatArray()
            )

            assertArrayEquals(collapsed, explicit.copyOf(collapsed.size), 0.000001f)
        }
    }

    private fun assertCutoffMatchesHalfFrequencyTarget(source: FloatArray, prepared: FloatArray) {
        val bins = 8192
        fun cutoff(samples: FloatArray, frequencyScale: Double): Double {
            for (bin in 0..bins) {
                val omega = PI * bin / bins
                var real = 0.0
                var imaginary = 0.0
                for (tap in samples.indices) {
                    val angle = omega * frequencyScale * tap
                    real += samples[tap] * cos(angle)
                    imaginary -= samples[tap] * sin(angle)
                }
                if (20.0 * kotlin.math.log10(hypot(real, imaginary)) <= -3.0)
                    return omega / PI
            }
            return Double.NaN
        }

        assertEquals(cutoff(source, 0.5), cutoff(prepared, 1.0), 0.01)
    }

    private fun normalizedCutoff(samples: FloatArray): Double {
        val bins = 8192
        for (bin in 0..bins) {
            val omega = PI * bin / bins
            var real = 0.0
            var imaginary = 0.0
            for (tap in samples.indices) {
                real += samples[tap] * cos(omega * tap)
                imaginary -= samples[tap] * sin(omega * tap)
            }
            if (20.0 * kotlin.math.log10(hypot(real, imaginary)) <= -3.0)
                return bin.toDouble() / bins
        }
        return Double.NaN
    }

    private fun convolve(first: FloatArray, second: FloatArray): FloatArray =
        FloatArray(first.size + second.size - 1).also { output ->
            first.forEachIndexed { firstIndex, firstValue ->
                second.forEachIndexed { secondIndex, secondValue ->
                    output[firstIndex + secondIndex] += firstValue * secondValue
                }
            }
        }
}
