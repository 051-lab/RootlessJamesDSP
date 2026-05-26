package me.timschneeberger.rootlessjamesdsp.interop

import androidx.test.ext.junit.runners.AndroidJUnit4
import me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JamesDspWrapperInstrumentedTest {
    private var handle: JamesDspHandle = 0

    @Before
    fun setUp() {
        handle = JamesDspWrapper.alloc(NoOpCallbacks)
        assertTrue(JamesDspWrapper.isHandleValid(handle))
        JamesDspWrapper.setSamplingRate(handle, 48000f, true)
    }

    @After
    fun tearDown() {
        if (handle != 0L) {
            JamesDspWrapper.free(handle)
            handle = 0
        }
    }

    @Test
    fun processMethods_acceptCompleteStereoSlices() {
        JamesDspWrapper.processInt16(handle, ShortArray(8), ShortArray(4), offset = 2, length = 4)
        JamesDspWrapper.processFloat(handle, FloatArray(8), FloatArray(4), offset = 2, length = 4)
    }

    @Test
    fun processMethods_rejectInvalidStereoSlices() {
        assertIllegalArgument {
            JamesDspWrapper.processInt16(handle, ShortArray(8), ShortArray(8), offset = 1, length = 4)
        }
        assertIllegalArgument {
            JamesDspWrapper.processFloat(handle, FloatArray(8), FloatArray(8), offset = 0, length = 3)
        }
        assertIllegalArgument {
            JamesDspWrapper.processFloat(handle, FloatArray(8), FloatArray(2), offset = 0, length = 4)
        }
        assertIllegalArgument {
            JamesDspWrapper.processInt32(handle, IntArray(8), IntArray(8), offset = 6, length = 4)
        }
        assertIllegalArgument {
            JamesDspWrapper.processInt24Packed(handle, BooleanArray(2))
        }
    }

    @Test
    fun setters_rejectInvalidArrayContracts() {
        assertFalse(JamesDspWrapper.setMultiEqualizer(handle, true, 0, 0, DoubleArray(29)))
        assertFalse(JamesDspWrapper.setCompander(handle, true, 0.22f, 2, 0, DoubleArray(13)))
        assertFalse(JamesDspWrapper.setConvolver(handle, true, FloatArray(1), 2, 1))
        assertTrue(JamesDspWrapper.setConvolver(handle, false, FloatArray(0), 0, 0))
    }

    @Test
    fun validZeroSignalConfiguration_remainsSilent() {
        val output = FloatArray(256)
        assertTrue(JamesDspWrapper.setPostGain(handle, 3f))
        assertTrue(JamesDspWrapper.setMultiEqualizer(handle, true, 0, 0, defaultEqualizerBands()))
        assertTrue(JamesDspWrapper.setConvolver(handle, true, unitImpulse(128), 1, 128))

        JamesDspWrapper.processFloat(handle, FloatArray(256), output)

        assertArrayEquals(FloatArray(256), output, 0f)
    }

    private fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    private fun defaultEqualizerBands(): DoubleArray {
        return doubleArrayOf(
            25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0,
            1000.0, 1600.0, 2500.0, 4000.0, 6300.0, 10000.0, 16000.0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0
        )
    }

    private fun unitImpulse(frames: Int): FloatArray {
        return FloatArray(frames).also { it[0] = 1f }
    }

    private object NoOpCallbacks : JamesDspWrapper.JamesDspCallbacks {
        override fun onLiveprogOutput(message: String) = Unit
        override fun onLiveprogExec(id: String) = Unit
        override fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?) = Unit
        override fun onVdcParseError() = Unit
        override fun onConvolverParseError(errorCode: ProcessorMessage.ConvolverErrorCode) = Unit
    }
}
