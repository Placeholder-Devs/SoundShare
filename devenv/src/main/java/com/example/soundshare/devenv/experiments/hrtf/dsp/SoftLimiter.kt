package com.example.soundshare.devenv.experiments.hrtf.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Stereo-linked zero-latency ceiling limiter targeting -1.0 dBFS (~0.89125) with a
 * smooth soft-knee ceiling so peak output never exceeds -0.9 dBFS (~0.90157).
 *
 * Audio strictly below the -1.0 dBFS threshold passes bit-identically when the
 * release envelope has recovered.
 */
class SoftLimiter(
    sampleRate: Int = 48_000,
    releaseMs: Float = 50f,
) {
    /** -1.0 dBFS target threshold (~0.89125094). */
    val thresholdLinear: Float = 10f.pow(-1.0f / 20f)

    /** Soft-knee ceiling strictly below -0.9 dBFS (~0.90157115). */
    private val ceilingLinear: Float = 10f.pow(-0.92f / 20f)

    private val releaseAlpha: Float = 1f - exp(-1.0 / ((releaseMs / 1000.0) * sampleRate)).toFloat()

    private var envGain: Float = 1f

    /** True if gain reduction or soft-knee ceiling was active during the last [processBlock]. */
    var limiterActive: Boolean = false
        private set

    /**
     * Limits [left] and [right] in-place over `0 until frameCount`.
     * Updates [limiterActive] without allocating.
     */
    fun processBlock(left: FloatArray, right: FloatArray, frameCount: Int) {
        var active = false
        val threshold = thresholdLinear
        val ceiling = ceilingLinear
        val kneeHeadroom = ceiling - threshold

        for (i in 0 until frameCount) {
            val l = left[i]
            val r = right[i]
            val peak = max(abs(l), abs(r))

            val targetGain = if (peak > threshold) threshold / peak else 1f
            if (targetGain < envGain) {
                // Instant peak catch so transients cannot punch through
                envGain = targetGain
            } else {
                envGain += (targetGain - envGain) * releaseAlpha
            }

            if (envGain < 0.9999f) {
                active = true
            }

            var outL = l * envGain
            var outR = r * envGain

            // Soft-knee safety ceiling just in case of numerical overshoot
            if (abs(outL) > threshold) {
                active = true
                outL = softClipSample(outL, threshold, kneeHeadroom)
            }
            if (abs(outR) > threshold) {
                active = true
                outR = softClipSample(outR, threshold, kneeHeadroom)
            }

            left[i] = outL
            right[i] = outR
        }

        limiterActive = active
    }

    private fun softClipSample(x: Float, threshold: Float, headroom: Float): Float {
        val sign = if (x >= 0f) 1f else -1f
        val excess = (abs(x) - threshold) / headroom
        return sign * (threshold + headroom * tanh(excess.toDouble()).toFloat())
    }

    fun reset() {
        envGain = 1f
        limiterActive = false
    }
}
