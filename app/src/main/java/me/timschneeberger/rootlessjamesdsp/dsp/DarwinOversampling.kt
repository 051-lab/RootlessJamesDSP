package me.timschneeberger.rootlessjamesdsp.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

object DarwinOversampling {
    const val HEADROOM_DB = 1f

    data class PreparedImpulse(
        val samples: FloatArray,
        val addedDelaySamples: Double,
        val dcGroupDelaySamples: Double,
    )

    /**
     * Compresses the source impulse's time axis so the base-rate response follows
     * H_target(exp(jw)) = H_source(exp(jw/2)). This runs only while preparing a
     * replacement engine, never in the audio callback.
     */
    fun prepareImpulse(samples: FloatArray, legacyDirect: Boolean = false): PreparedImpulse {
        require(samples.isNotEmpty() && samples.all(Float::isFinite))
        if (legacyDirect)
            return PreparedImpulse(samples, 0.0, dcGroupDelay(samples))
        if (isIdentity(samples))
            return PreparedImpulse(floatArrayOf(1f), 0.0, 0.0)

        var endpointReal = 0.0
        var endpointImaginary = 0.0
        for (tap in samples.indices) {
            val angle = PI * tap / 2.0
            endpointReal += samples[tap] * cos(angle)
            endpointImaginary -= samples[tap] * sin(angle)
        }
        val endpointMagnitude = hypot(endpointReal, endpointImaginary)
        var fractionalDelay = if (endpointMagnitude < MIN_ENDPOINT_MAGNITUDE) 0.0 else
            atan2(endpointImaginary, endpointReal) / PI
        fractionalDelay -= floor(fractionalDelay + 0.5)
        if (fractionalDelay <= -0.5 + DELAY_EPSILON)
            fractionalDelay = 0.5
        val addedDelay = REMAP_BASE_DELAY + fractionalDelay

        val remapped = DoubleArray(REMAP_TAPS)
        for (output in remapped.indices) {
            var sum = 0.0
            var compensation = 0.0
            for (tap in samples.indices) {
                val distance = output - addedDelay - tap / 2.0
                val value = samples[tap] * sinc(distance)
                val corrected = value - compensation
                val next = sum + corrected
                compensation = (next - sum) - corrected
                sum = next
            }
            remapped[output] = sum
        }

        val dc = compensatedSum(remapped)
        require(dc.isFinite() && abs(dc) >= MIN_REMAP_DC)
        val prepared = FloatArray(remapped.size) { (remapped[it] / dc).toFloat() }
        require(prepared.all(Float::isFinite))
        return PreparedImpulse(prepared, addedDelay, dcGroupDelay(prepared))
    }

    fun preparedCrc(sourceCrc: Int, legacyDirect: Boolean): Int =
        if (legacyDirect) sourceCrc else sourceCrc xor CORRECTED_RATE_CRC_TAG

    fun harmonicAmount(percent: Float): Float =
        ((percent.takeIf(Float::isFinite) ?: 0f).coerceIn(0f, 100f) / 100f).let { it * it }

    fun harmonicHeadroomScale(amount: Float): Float =
        1f / (1f + MAX_HARMONIC_ADDITION *
            (amount.takeIf(Float::isFinite) ?: 0f).coerceIn(0f, 1f))

    fun applyGain(samples: FloatArray, gain: Float): FloatArray =
        samples.copyOf().apply { for (index in indices) this[index] *= gain }

    fun headroomScale(samples: FloatArray): Float {
        require(samples.isNotEmpty() && samples.all(Float::isFinite))
        var peak = 0.0
        for (bin in 0..RESPONSE_BINS) {
            val omega = PI * bin / RESPONSE_BINS
            var real = 0.0
            var imaginary = 0.0
            for (tap in samples.indices) {
                real += samples[tap] * cos(omega * tap)
                imaginary -= samples[tap] * sin(omega * tap)
            }
            peak = maxOf(peak, hypot(real, imaginary))
        }
        require(peak.isFinite() && peak > 0.0)
        return min(1.0, 10.0.pow(-HEADROOM_DB / 20.0) / peak).toFloat()
    }

    fun fadeHead(samples: FloatArray, frames: Int, sampleCount: Int = samples.size) =
        applyFade(samples, 0, min(frames, sampleCount / 2), true)

    fun fadeTail(samples: FloatArray, frames: Int, sampleCount: Int = samples.size) {
        val fadeFrames = min(frames, sampleCount / 2)
        applyFade(samples, sampleCount / 2 - fadeFrames, fadeFrames, false)
    }

    fun fadeHead(samples: ShortArray, frames: Int, sampleCount: Int = samples.size) =
        applyFade(samples, 0, min(frames, sampleCount / 2), true)

    fun fadeTail(samples: ShortArray, frames: Int, sampleCount: Int = samples.size) {
        val fadeFrames = min(frames, sampleCount / 2)
        applyFade(samples, sampleCount / 2 - fadeFrames, fadeFrames, false)
    }

    private fun applyFade(samples: FloatArray, startFrame: Int, frames: Int, fadeIn: Boolean) {
        if (frames <= 0) return
        for (offset in 0 until frames) {
            val gain = if (frames == 1) 0f else {
                val position = offset.toFloat() / (frames - 1)
                if (fadeIn) position else 1f - position
            }
            val frame = startFrame + offset
            samples[frame * 2] *= gain
            samples[frame * 2 + 1] *= gain
        }
    }

    private fun applyFade(samples: ShortArray, startFrame: Int, frames: Int, fadeIn: Boolean) {
        if (frames <= 0) return
        for (offset in 0 until frames) {
            val gain = if (frames == 1) 0f else {
                val position = offset.toFloat() / (frames - 1)
                if (fadeIn) position else 1f - position
            }
            val frame = startFrame + offset
            samples[frame * 2] = (samples[frame * 2] * gain).roundToInt().toShort()
            samples[frame * 2 + 1] = (samples[frame * 2 + 1] * gain).roundToInt().toShort()
        }
    }

    private fun isIdentity(samples: FloatArray): Boolean {
        if (abs(samples[0] - 1f) > IDENTITY_EPSILON)
            return false
        for (index in 1 until samples.size)
            if (abs(samples[index]) > IDENTITY_EPSILON)
                return false
        return true
    }

    private fun sinc(value: Double): Double =
        if (abs(value) < SINC_EPSILON) 1.0 else sin(PI * value) / (PI * value)

    private fun compensatedSum(samples: DoubleArray): Double {
        var sum = 0.0
        var compensation = 0.0
        for (value in samples) {
            val corrected = value - compensation
            val next = sum + corrected
            compensation = (next - sum) - corrected
            sum = next
        }
        return sum
    }

    private fun dcGroupDelay(samples: FloatArray): Double {
        var sum = 0.0
        var weighted = 0.0
        for (index in samples.indices) {
            sum += samples[index]
            weighted += index * samples[index]
        }
        return if (abs(sum) < MIN_REMAP_DC) Double.NaN else weighted / sum
    }

    private const val RESPONSE_BINS = 2048
    private const val MAX_HARMONIC_ADDITION = 0.2f
    private const val REMAP_TAPS = 133
    private const val REMAP_BASE_DELAY = 2.0
    private const val MIN_ENDPOINT_MAGNITUDE = 1e-6
    private const val MIN_REMAP_DC = 1e-12
    private const val SINC_EPSILON = 1e-12
    private const val DELAY_EPSILON = 1e-12
    private const val IDENTITY_EPSILON = 1e-7f
    private const val CORRECTED_RATE_CRC_TAG = 0x44325231 // "D2R1"
}
