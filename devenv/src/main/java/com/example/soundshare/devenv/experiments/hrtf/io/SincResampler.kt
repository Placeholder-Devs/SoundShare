package com.example.soundshare.devenv.experiments.hrtf.io

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Blackman-windowed sinc resampler converting HRIRs (e.g., 44.1 kHz, 88.2 kHz, 96 kHz)
 * to the fixed 48,000 Hz internal engine sample rate.
 */
object SincResampler {
    const val TARGET_SAMPLE_RATE: Int = 48_000
    const val DEFAULT_ZERO_CROSSINGS: Int = 32

    fun resample(
        channels: Array<FloatArray>,
        srcRate: Int,
        dstRate: Int = TARGET_SAMPLE_RATE,
        zeroCrossings: Int = DEFAULT_ZERO_CROSSINGS,
    ): Array<FloatArray> {
        require(srcRate > 0 && dstRate > 0) { "Sample rates must be positive (src=$srcRate, dst=$dstRate)" }
        return Array(channels.size) { ch ->
            resample(channels[ch], srcRate, dstRate, zeroCrossings)
        }
    }

    fun resample(
        input: FloatArray,
        srcRate: Int,
        dstRate: Int = TARGET_SAMPLE_RATE,
        zeroCrossings: Int = DEFAULT_ZERO_CROSSINGS,
    ): FloatArray {
        require(srcRate > 0 && dstRate > 0) { "Sample rates must be positive (src=$srcRate, dst=$dstRate)" }
        require(zeroCrossings > 0) { "zeroCrossings must be positive" }
        if (input.isEmpty()) return FloatArray(0)
        if (srcRate == dstRate) return input.copyOf()

        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLength = (input.size.toDouble() * ratio).roundToInt().coerceAtLeast(1)
        val step = srcRate.toDouble() / dstRate.toDouble()

        // Scale cutoff below Nyquist when downsampling to prevent aliasing.
        val cutoff = if (dstRate < srcRate) 0.95 * ratio else 1.0
        val halfWidth = ceil(zeroCrossings.toDouble() / cutoff).toInt()
        val invHalfWidth = 1.0 / halfWidth.toDouble()

        val output = FloatArray(outLength)
        for (m in 0 until outLength) {
            val srcPos = m.toDouble() * step
            val center = floor(srcPos).toInt()
            val start = center - halfWidth
            val end = center + halfWidth

            var sampleSum = 0.0
            var weightSum = 0.0
            for (k in start..end) {
                val dx = srcPos - k.toDouble()
                val windowPos = abs(dx) * invHalfWidth
                if (windowPos < 1.0) {
                    val weight = cutoff * sinc(cutoff * dx) * blackman(windowPos)
                    weightSum += weight
                    if (k in input.indices) {
                        sampleSum += input[k].toDouble() * weight
                    }
                }
            }
            output[m] = if (abs(weightSum) > 1e-12) {
                (sampleSum / weightSum).toFloat()
            } else {
                0f
            }
        }
        return output
    }

    private fun sinc(x: Double): Double {
        val ax = abs(x)
        if (ax < 1e-12) return 1.0
        val pix = PI * x
        return sin(pix) / pix
    }

    /** Symmetric Blackman window for normalized offset u = |dx| / halfWidth in [0, 1). */
    private fun blackman(u: Double): Double {
        val a = PI * u
        return 0.42 + 0.50 * cos(a) + 0.08 * cos(2.0 * a)
    }
}
