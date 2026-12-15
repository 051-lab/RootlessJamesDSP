package me.timschneeberger.rootlessjamesdsp.interop

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class OnDeviceParityTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private fun source(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    private fun runEngine(test: (Long) -> Unit) {
        val callbacks = object : JamesDspWrapper.JamesDspCallbacks {
            override fun onLiveprogOutput(message: String) = Unit
            override fun onLiveprogExec(id: String) = Unit
            override fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?) = Unit
            override fun onVdcParseError() = Unit
            override fun onConvolverParseError(errorCode: ProcessorMessage.ConvolverErrorCode) = Unit
        }
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)
        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            assertTrue("Configure the native frame capacity", JamesDspWrapper.setBlockSize(handle, 512))
            JamesDspWrapper.setSamplingRate(handle, 48000f, false)
            test(handle)
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    private fun process(handle: Long, input: FloatArray, blocks: Int = 1): FloatArray =
        FloatArray(input.size).also { output ->
            repeat(blocks) { JamesDspWrapper.processFloat(handle, input, output) }
        }

    @Test
    fun appliesFourSectionsAndLiveTrim() = runEngine { handle ->
        assertTrue("Four-section gain fixture did not load", JamesDspWrapper.setLiveprog(handle, true, "gain-parity", source("gain-parity.eel")))
        val input = FloatArray(128) { if (it % 2 == 0) .25f else -.125f }
        assertArrayEquals(input, process(handle, input), .00001f)
        assertTrue("Trim update rejected", JamesDspWrapper.manipulateEelVariable(handle, "trim", -12f))
        val expected = FloatArray(input.size) { input[it] * 10f.pow(-.6f) }
        assertArrayEquals(expected, process(handle, input), .00001f)
        assertFalse(JamesDspWrapper.setLiveprog(handle, true, "bad-reload", "@sample\nspl0=;"))
        assertArrayEquals(expected, process(handle, input), .00001f)
    }

    @Test
    fun propagatesSamplingRateToActiveScript() = runEngine { handle ->
        assertTrue(JamesDspWrapper.setLiveprog(handle, true, "rate-parity", "@sample\nspl0=srate/100000; spl1=spl0;"))
        val input = FloatArray(128)
        assertEquals(.48f, process(handle, input)[0], .00001f)
        JamesDspWrapper.setSamplingRate(handle, 44100f, false)
        assertEquals("Active script srate after changing to 44.1 kHz", .441f, process(handle, input)[0], .00001f)
    }

    @Test
    fun mixReferenceSwitchesFromFlatToMonoAndBack() = runEngine { handle ->
        assertTrue("Mix Reference did not load", JamesDspWrapper.setLiveprog(handle, true, "mix-reference", source("mix-reference.eel")))
        val input = FloatArray(1024) { if (it % 2 == 0) .25f else -.25f }
        assertArrayEquals(input, process(handle, input), .00001f)
        assertTrue("Small Speaker update rejected", JamesDspWrapper.manipulateEelVariable(handle, "monitorMode", 2f))
        assertTrue("Small Speaker left residual anti-phase signal", process(handle, input, 24).all { abs(it) < .00001f })
        assertTrue(JamesDspWrapper.manipulateEelVariable(handle, "monitorMode", 0f))
        assertArrayEquals(input, process(handle, input, 24), .00001f)
    }
}
