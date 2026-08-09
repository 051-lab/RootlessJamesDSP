package me.timschneeberger.rootlessjamesdsp.dsp

import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/**
 * Canonical parity input vectors shared by the Kotlin fixture dumper
 * (DarwinOversamplingParityDumpTest), the Kotlin parity assertion
 * (DarwinOversamplingParityTest) and the Python runtime port
 * (tools/darwin_airwindows_pack/tests/test_runtime_parity.py).
 *
 * Each vector is deterministic and reproduces bit-identically on the Python
 * side after Float32 rounding. The two packaged v0.2 filters (Clarity Brick
 * = PrimeFIR A=0.9 B=1.0, Smooth Tilt = SmoothEQ treble 0.8 D 0.87 E 0.88) are
 * mirrored verbatim from darwin_pack/designs.py.
 */
object ParityVectors {
    private val cases: List<Pair<String, () -> FloatArray>> = listOf(
        "identity" to { identity256() },
        "two_tap" to { twoTap() },
        "ten_tap_average" to { tenTapAverage() },
        "tone_slant_100" to { toneSlant100() },
        "nontrivial_256" to { nontrivial256() },
        "clarity_brick" to { clarityBrick() },
        "smooth_tilt" to { smoothTilt() },
    )

    fun names(): List<String> = cases.map { it.first }

    fun forName(name: String): FloatArray =
        cases.first { it.first == name }.second.invoke()

    /** DC-exact identity: An impulse with everything else zero. */
    fun identity256(): FloatArray = FloatArray(256).apply { this[0] = 1f }

    /** Two-tap average (A=1/9, B=0.25 fixed dry/wet blend). */
    fun twoTap(): FloatArray {
        val h = FloatArray(256)
        h[0] = 0.875f
        h[1] = 0.125f
        return h
    }

    /** Ten-tap uniform average with unitary DC. */
    fun tenTapAverage(): FloatArray =
        FloatArray(256) { if (it < 10) 0.1f else 0f }

    /** ToneSlant (A=1.0, B=0.25) reference: N=floor(A*99+1)=100, applySlant=B*2-1=-0.50. */
    fun toneSlant100(): FloatArray {
        val n = 100.0
        val slant = 0.25 * 2.0 - 1.0
        val f = DoubleArray(n.toInt() + 1) { (1.0 - it / n) / n }
        val h = DoubleArray(256)
        h[0] = (1.0 + slant) - 2.0 * slant * (1.0 / n)
        for (k in 1..n.toInt()) {
            h[k] = -2.0 * slant * f[k]
        }
        return FloatArray(256) { h[it].toFloat() }
    }

    /** Non-trivial causal warped impulse, non-integer delay, DC-safe. */
    fun nontrivial256(): FloatArray =
        FloatArray(256) { i ->
            (exp(-i / 45.0) * (0.55 + 0.3 * sin(i * 1.35))).toFloat()
        }

    private fun sinc(value: Double): Double =
        if (kotlin.math.abs(value) < 1e-12) 1.0 else sin(value) / value

    /**
     * Clarity Brick = Airwindows PrimeFIR, A=0.9, B=1.0, non-prime mode,
     * 44100 Hz canonical host (overallscale 1.0), window 256 -> middle 122.
     * Mirrors darwin_pack/designs.py::render_prime_fir.
     */
    fun clarityBrick(): FloatArray {
        val overallScale = 1.0
        var freq = 0.9 * 0.9 * kotlin.math.PI / 2.0
        if (freq < 0.0001) freq = 0.0001
        val positionMiddle = sin(freq) * 0.5
        val freqSr = freq / overallScale
        val window = (1.0 * 256.0 * overallScale).toInt()
        val middle = (window * positionMiddle).toInt()
        val fir = DoubleArray(window)
        for (fip in 0 until middle) {
            fir[fip] = sinc((fip - middle) * freqSr) * sin(fip.toDouble() / window * kotlin.math.PI)
        }
        fir[middle] = 1.0
        for (fip in middle + 1 until window) {
            fir[fip] = sinc((fip - middle) * freqSr) * sin(fip.toDouble() / window * kotlin.math.PI)
        }
        return FloatArray(256) { if (it < window) fir[it].toFloat() else 0f }
    }

    private class BesselBank(freqHint: Double, reso: Double) {
        private var s1 = 0.0
        private var s2 = 0.0
        private val a0: Double
        private val a1: Double
        private val a2: Double
        private val b1: Double
        private val b2: Double

        init {
            var freq = freqHint
            if (freq < 0.00025) freq = 0.00025
            if (freq > 0.4999) freq = 0.4999
            val k = tan(kotlin.math.PI * freq)
            val norm = 1.0 / (1.0 + k / reso + k * k)
            a0 = k * k * norm
            a1 = 2.0 * k * k * norm
            a2 = k * k * norm
            b1 = 2.0 * (k * k - 1.0) * norm
            b2 = (1.0 - k / reso + k * k) * norm
        }

        fun step(value: Double): Double {
            val out = value * a0 + s1
            s1 = value * a1 - out * b1 + s2
            s2 = value * a2 - out * b2
            return out
        }
    }

    /**
     * Smooth Tilt = SmoothEQ treble=0.8, mid=1.0, bass=1.0, D=0.87, E=0.88.
     * Mirrors darwin_pack/designs.py::render_smooth_eq (three Bessel bank
     * cascades, identical merge order) at 44100 Hz (overallscale 1.0).
     */
    fun smoothTilt(): FloatArray {
        val stt = 0.25
        val d2 = 0.87 * 0.87
        val e4 = 0.88 * 0.88 * 0.88 * 0.88
        val bankA = BesselBank(d2 * stt * 1.9047076123, 1.02331395383)
        val bankB = BesselBank(d2 * stt * 1.68916826762, 0.611194546878)
        val bankC = BesselBank(d2 * stt * 1.60391912877, 0.510317824749)
        val bankD = BesselBank(e4 * stt * 1.904707620937, 1.02331395383)
        val bankE = BesselBank(e4 * stt * 1.68916826762, 0.611194546878)
        val bankF = BesselBank(e4 * stt * 1.60391912877, 0.510317824749)
        val treble = 0.8
        val mid = 1.0
        val bass = 1.0
        val result = DoubleArray(256)
        for (index in 0 until 256) {
            val sample = if (index == 0) 1.0 else 0.0
            var trebleSample = sample
            var midSample = bankA.step(trebleSample)
            trebleSample -= midSample
            var bassSample = bankD.step(midSample)
            midSample -= bassSample
            trebleSample = bassSample * bass + midSample * mid + trebleSample * treble
            midSample = bankB.step(trebleSample)
            trebleSample -= midSample
            bassSample = bankE.step(midSample)
            midSample -= bassSample
            trebleSample = bassSample * bass + midSample * mid + trebleSample * treble
            midSample = bankC.step(trebleSample)
            trebleSample -= midSample
            bassSample = bankF.step(midSample)
            midSample -= bassSample
            result[index] = bassSample * bass + midSample * mid + trebleSample * treble
        }
        return FloatArray(256) { result[it].toFloat() }
    }
}