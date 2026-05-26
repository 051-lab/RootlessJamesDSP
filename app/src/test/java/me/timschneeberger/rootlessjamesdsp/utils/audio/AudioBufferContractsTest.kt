package me.timschneeberger.rootlessjamesdsp.utils.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioBufferContractsTest {
    @Test
    fun usableStereoSampleCount_discardsIncompleteOrUnavailableFrames() {
        assertEquals(8, AudioBufferContracts.usableStereoSampleCount(8))
        assertEquals(8, AudioBufferContracts.usableStereoSampleCount(9))
        assertEquals(0, AudioBufferContracts.usableStereoSampleCount(0))
        assertEquals(0, AudioBufferContracts.usableStereoSampleCount(-6))
    }

    @Test
    fun validateStereoSlice_normalizesDefaultsAndAllowsValidSlice() {
        assertEquals(StereoAudioSlice(0, 8), AudioBufferContracts.validateStereoSlice(8, 8))
        assertEquals(StereoAudioSlice(2, 4), AudioBufferContracts.validateStereoSlice(8, 4, 2, 4))
        assertEquals(StereoAudioSlice(2, 6), AudioBufferContracts.validateStereoSlice(8, 6, 2, -1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateStereoSlice_rejectsOddLength() {
        AudioBufferContracts.validateStereoSlice(8, 8, 0, 3)
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateStereoSlice_rejectsMisalignedOffset() {
        AudioBufferContracts.validateStereoSlice(8, 8, 1, 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateStereoSlice_rejectsOutOfRangeInput() {
        AudioBufferContracts.validateStereoSlice(8, 8, 6, 4)
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateStereoSlice_rejectsSmallOutput() {
        AudioBufferContracts.validateStereoSlice(8, 2, 0, 4)
    }
}
