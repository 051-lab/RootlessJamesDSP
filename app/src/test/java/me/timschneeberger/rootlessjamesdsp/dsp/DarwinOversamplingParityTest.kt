package me.timschneeberger.rootlessjamesdsp.dsp

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Round-trip parity: asserts the Kotlin [DarwinOversampling] output equals the
 * committed fixtures in src/test/resources/darwin-parity/, which are dumped by
 * [DarwinOversamplingParityDumpTest] running on this same JVM and cross-checked
 * by the Python runtime in tools/darwin_airwindows_pack/tests/test_runtime_parity.py.
 *
 * Inputs are regenerated from [ParityVectors] (not read from the fixtures, which
 * store the descendant prepared output).
 *
 * Tolerances reflect float32 coefficient arithmetic (1e-6 relative) and double
 * group-delay math (1e-9 relative), as documented in
 * docs/darwin-airwindows-package-audit.md.
 */
@RunWith(JUnit4::class)
class DarwinOversamplingParityTest {

    private val gson = Gson()

    private fun load(name: String): Map<String, Any> {
        val stream = javaClass.getResourceAsStream("/darwin-parity/$name.json")
            ?: throw AssertionError("Missing fixture resource darwin-parity/$name.json")
        @Suppress("UNCHECKED_CAST")
        return gson.fromJson(stream.reader(), Map::class.java) as Map<String, Any>
    }

    @Test
    fun allVectorsMatchCommittedFixtures() {
        for (name in ParityVectors.names()) {
            val fixture = load(name)
            val prepared = DarwinOversampling.prepareImpulse(ParityVectors.forName(name))
            val samples = prepared.samples
            val expectedSamples = fixture["samples"] as List<Double>
            assertEquals("$name tap_count", (fixture["tap_count"] as Number).toInt(), samples.size)
            for (i in samples.indices) {
                val expected = expectedSamples[i]
                val actual = samples[i].toDouble()
                val tolerance = 1e-6 * maxOf(1.0, kotlin.math.abs(expected))
                assertEquals("$name samples[$i]", expected, actual, tolerance)
            }
            val delayTol = 1e-9 * maxOf(1.0, kotlin.math.abs((fixture["added_delay_samples"] as Number).toDouble()))
            assertEquals(
                "$name added_delay_samples",
                (fixture["added_delay_samples"] as Number).toDouble(),
                prepared.addedDelaySamples,
                delayTol,
            )
            val dcTol = 1e-9 * maxOf(1.0, kotlin.math.abs((fixture["dc_group_delay_samples"] as Number).toDouble()))
            assertEquals(
                "$name dc_group_delay_samples",
                (fixture["dc_group_delay_samples"] as Number).toDouble(),
                prepared.dcGroupDelaySamples,
                dcTol,
            )
            val headroomTol = 1e-6 * maxOf(1.0, kotlin.math.abs((fixture["headroom_scale"] as Number).toDouble()))
            assertEquals(
                "$name headroom_scale",
                (fixture["headroom_scale"] as Number).toDouble(),
                DarwinOversampling.headroomScale(samples).toDouble(),
                headroomTol,
            )
            val harmonics = fixture["harmonics"] as Map<String, Any>
            assertEquals("$name harmonics.amount_50", 0.25, (harmonics["amount_50"] as Number).toDouble(), 1e-7)
            assertEquals(
                "$name harmonics.headroom_scale_50",
                (harmonics["headroom_scale_50"] as Number).toDouble(),
                DarwinOversampling.harmonicHeadroomScale(0.25f).toDouble(),
                1e-7,
            )
        }
    }

    @Test
    fun identityShortCircuitsToSingleTap() {
        val fixture = load("identity")
        assertEquals(1, (fixture["tap_count"] as Number).toInt())
        val prepared = DarwinOversampling.prepareImpulse(ParityVectors.identity256())
        assertEquals(1, prepared.samples.size)
        assertEquals(1f, prepared.samples[0])
        assertEquals(0.0, prepared.addedDelaySamples, 0.0)
        assertEquals(0.0, prepared.dcGroupDelaySamples, 0.0)
    }

    @Test
    fun nontrivialVectorProducesFullRemap() {
        val fixture = load("nontrivial_256")
        assertEquals(133, (fixture["tap_count"] as Number).toInt())
        val prepared = DarwinOversampling.prepareImpulse(ParityVectors.nontrivial256())
        assertTrue(prepared.addedDelaySamples > 0.0)
        assertTrue(prepared.dcGroupDelaySamples >= 0.0)
    }
}