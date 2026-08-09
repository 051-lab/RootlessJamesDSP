package me.timschneeberger.rootlessjamesdsp.dsp

import com.google.gson.Gson
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File

/**
 * Deterministic fixture dumper matching [DarwinOversampling] against the Python
 * runtime in tools/darwin_airwindows_pack/darwin_pack/runtime.py.
 *
 * Idle by default; when run with -Dparity.dump=true it writes a JSON fixture per
 * input vector into -Dparity.outDir (GradleTestOptions in app/build.gradle.kts
 * forwards both properties). The committed fixtures live under
 * src/test/resources/darwin-parity/ and are asserted by DarwinOversamplingParityTest.
 */
@RunWith(JUnit4::class)
class DarwinOversamplingParityDumpTest {

    companion object {
        private val gson = Gson()

        private val cases = listOf(
            "identity" to ParityVectors::identity256,
            "two_tap" to ParityVectors::twoTap,
            "ten_tap_average" to ParityVectors::tenTapAverage,
            "tone_slant_100" to ParityVectors::toneSlant100,
            "nontrivial_256" to ParityVectors::nontrivial256,
            "clarity_brick" to ParityVectors::clarityBrick,
            "smooth_tilt" to ParityVectors::smoothTilt,
        )
    }

    private fun dump(name: String, samples: FloatArray): Map<String, Any> {
        val target = DarwinOversampling.prepareImpulse(samples)
        val harmonic = DarwinOversampling.harmonicAmount(50f)
        return linkedMapOf(
            "name" to name,
            "legacy_direct" to false,
            "tap_count" to target.samples.size,
            "samples" to target.samples.map { it.toDouble() },
            "added_delay_samples" to target.addedDelaySamples,
            "dc_group_delay_samples" to target.dcGroupDelaySamples,
            "headroom_scale" to DarwinOversampling.headroomScale(target.samples).toDouble(),
            "harmonics" to mapOf(
                "amount_50" to harmonic.toDouble(),
                "headroom_scale_50" to DarwinOversampling.harmonicHeadroomScale(harmonic).toDouble(),
            ),
        )
    }

    @Test
    fun dumpFixtures() {
        if (System.getProperty("parity.dump", "false") != "true") {
            return
        }
        val outDir = File(System.getProperty("parity.outDir", "build/parity-fixtures"))
        outDir.mkdirs()
        for ((name, factory) in cases) {
            val fixture = dump(name, factory.invoke())
            File(outDir, "$name.json").writeText(gson.toJson(fixture))
            System.err.println("[PARITY-DUMP] $name -> ${outDir.absolutePath}")
        }
    }

    /** Ensures the fixture generator itself is deterministic across JVMs. */
    @Test
    fun fixtureInputsAreCanonical() {
        org.junit.Assert.assertEquals(256, ParityVectors.nontrivial256().size)
        org.junit.Assert.assertEquals(0.875f, ParityVectors.twoTap()[0])
        org.junit.Assert.assertEquals(1f, ParityVectors.identity256()[0])
    }
}