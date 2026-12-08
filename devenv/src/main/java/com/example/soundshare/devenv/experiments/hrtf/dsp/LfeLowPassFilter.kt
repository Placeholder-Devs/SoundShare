package com.example.soundshare.devenv.experiments.hrtf.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 140 Hz 4th-order Linkwitz-Riley (LR4) low-pass filter built from two cascaded
 * 2nd-order Butterworth biquads with `Double` (f64) internal state and `Float` (f32) I/O.
 *
 * Used to isolate sub-bass LFE energy without applying head-shadow HRIR coloration.
 */
class LfeLowPassFilter(
    sampleRate: Int = 48_000,
    cutoffHz: Double = 140.0,
) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double

    // Transposed Direct Form II state for two cascaded Butterworth stages
    private var z1a = 0.0
    private var z1b = 0.0
    private var z2a = 0.0
    private var z2b = 0.0

    init {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(cutoffHz > 0.0 && cutoffHz < sampleRate * 0.5) {
            "cutoffHz ($cutoffHz) must be in (0, sampleRate/2)"
        }

        val omega0 = 2.0 * PI * cutoffHz / sampleRate
        val cosOmega0 = cos(omega0)
        // 2nd-order Butterworth Q = 1 / sqrt(2)
        val alpha = sin(omega0) / sqrt(2.0)

        val rawB0 = (1.0 - cosOmega0) * 0.5
        val rawB1 = 1.0 - cosOmega0
        val rawB2 = rawB0
        val invA0 = 1.0 / (1.0 + alpha)

        b0 = rawB0 * invA0
        b1 = rawB1 * invA0
        b2 = rawB2 * invA0
        a1 = (-2.0 * cosOmega0) * invA0
        a2 = (1.0 - alpha) * invA0
    }

    /** Filters one sample in f64 state and returns f32 output. */
    fun processSample(input: Float): Float {
        val x = input.toDouble()

        val y1 = b0 * x + z1a
        z1a = b1 * x - a1 * y1 + z1b
        z1b = b2 * x - a2 * y1

        val y2 = b0 * y1 + z2a
        z2a = b1 * y1 - a1 * y2 + z2b
        z2b = b2 * y1 - a2 * y2

        return y2.toFloat()
    }

    /** Filters [frameCount] samples from [input] into [output] (safe for in-place processing). */
    fun processBlock(input: FloatArray, output: FloatArray, frameCount: Int) {
        for (i in 0 until frameCount) {
            output[i] = processSample(input[i])
        }
    }

    /** Clears all biquad filter state without allocations. */
    fun reset() = resetState()

    /** Clears all biquad filter state without allocations. */
    fun resetState() {
        z1a = 0.0
        z1b = 0.0
        z2a = 0.0
        z2b = 0.0
    }
}
