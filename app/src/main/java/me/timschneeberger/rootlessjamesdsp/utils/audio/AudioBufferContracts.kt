package me.timschneeberger.rootlessjamesdsp.utils.audio

data class StereoAudioSlice(val offset: Int, val length: Int)

object AudioBufferContracts {
    fun usableStereoSampleCount(readCount: Int): Int {
        return if (readCount > 0) readCount and -2 else 0
    }

    fun validateStereoSlice(
        inputSize: Int,
        outputSize: Int,
        offset: Int = -1,
        length: Int = -1
    ): StereoAudioSlice {
        val normalizedOffset = if (offset == -1) 0 else offset
        require(normalizedOffset >= 0) { "Audio input offset must be -1 or non-negative" }
        require(normalizedOffset <= inputSize) { "Audio input offset is outside the input buffer" }
        require(normalizedOffset % CHANNEL_COUNT == 0) { "Audio input offset must align to a stereo frame" }

        val normalizedLength = if (length == -1) inputSize - normalizedOffset else length
        require(normalizedLength >= 0) { "Audio sample length must be -1 or non-negative" }
        require(normalizedLength % CHANNEL_COUNT == 0) { "Audio sample length must contain complete stereo frames" }
        require(normalizedLength <= inputSize - normalizedOffset) { "Audio sample range is outside the input buffer" }
        require(normalizedLength <= outputSize) { "Audio output buffer is too small" }

        return StereoAudioSlice(normalizedOffset, normalizedLength)
    }

    private const val CHANNEL_COUNT = 2
}
