package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Converts stereo (L/R) audio into 7.1 planar buffers (`FL, FR, FC, LFE, BL, BR, SL, SR`)
 * with unity directional energy preservation:
 * - Direct L/R -> `FL` / `FR`
 * - Mid `0.5 * (L + R)` -> `FC`
 * - Low-passed mono -> `LFE` (via 140 Hz LR4 [LfeLowPassFilter])
 * - All-pass decorrelated Side `0.5 * (L - R)` with 10–14 ms Haas delay -> `SL / SR / BL / BR`
 *
 * Algebraic energy identity for ANY stereo correlation:
 * `gFront^2 * (L^2 + R^2) + gCenter^2 * ((L+R)/2)^2 + 4 * gSurround^2 * ((L-R)/2)^2 == L^2 + R^2`
 * whenever `gCenter = 2 * gSurround` and `gFront^2 + 2 * gSurround^2 = 1`.
 */
class StereoUpmixer(
    val sampleRate: Int = 48_000,
) {
    private val gFront: Float = sqrt(0.60).toFloat()
    private val gSurround: Float = sqrt(0.20).toFloat()
    private val gCenter: Float = sqrt(0.80).toFloat() // 2 * gSurround

    private val lfeFilter = LfeLowPassFilter(sampleRate = sampleRate, cutoffHz = 140.0)

    // Cascaded Schroeder all-pass decorrelators for side and rear surrounds (unit magnitude)
    private val sideAp1 = AllPassFilter(maxOf(1, (sampleRate * 23) / 48_000), 0.55f)
    private val sideAp2 = AllPassFilter(maxOf(1, (sampleRate * 37) / 48_000), 0.55f)
    private val backAp1 = AllPassFilter(maxOf(1, (sampleRate * 29) / 48_000), 0.55f)
    private val backAp2 = AllPassFilter(maxOf(1, (sampleRate * 43) / 48_000), 0.55f)

    // 10–14 ms Haas precedence delays for surrounds
    private val delaySl = DelayLine((sampleRate * 0.010f).roundToInt().coerceAtLeast(1))
    private val delaySr = DelayLine((sampleRate * 0.011f).roundToInt().coerceAtLeast(1))
    private val delayBl = DelayLine((sampleRate * 0.013f).roundToInt().coerceAtLeast(1))
    private val delayBr = DelayLine((sampleRate * 0.014f).roundToInt().coerceAtLeast(1))

    /**
     * Upmixes [frameCount] samples of stereo ([inLeft], [inRight]) into 8 planar [outputs]
     * indexed by [Speaker71.channelIndex]. Performs zero heap allocations.
     */
    fun processBlock(
        inLeft: FloatArray,
        inRight: FloatArray,
        outputs: Array<FloatArray>,
        frameCount: Int,
    ) {
        val outFl = outputs[Speaker71.FL.channelIndex]
        val outFr = outputs[Speaker71.FR.channelIndex]
        val outFc = outputs[Speaker71.FC.channelIndex]
        val outLfe = outputs[Speaker71.LFE.channelIndex]
        val outBl = outputs[Speaker71.BL.channelIndex]
        val outBr = outputs[Speaker71.BR.channelIndex]
        val outSl = outputs[Speaker71.SL.channelIndex]
        val outSr = outputs[Speaker71.SR.channelIndex]

        for (i in 0 until frameCount) {
            val l = inLeft[i]
            val r = inRight[i]
            val mid = 0.5f * (l + r)
            val side = 0.5f * (l - r)

            outFl[i] = gFront * l
            outFr[i] = gFront * r
            outFc[i] = gCenter * mid
            outLfe[i] = lfeFilter.processSample(mid)

            val sideDecorrelated = sideAp2.process(sideAp1.process(side))
            val backDecorrelated = backAp2.process(backAp1.process(side))

            outSl[i] = gSurround * delaySl.process(sideDecorrelated)
            outSr[i] = -gSurround * delaySr.process(sideDecorrelated)
            outBl[i] = gSurround * delayBl.process(backDecorrelated)
            outBr[i] = -gSurround * delayBr.process(backDecorrelated)
        }
    }

    fun reset() {
        lfeFilter.reset()
        sideAp1.reset()
        sideAp2.reset()
        backAp1.reset()
        backAp2.reset()
        delaySl.reset()
        delaySr.reset()
        delayBl.reset()
        delayBr.reset()
    }

    private class AllPassFilter(delaySamples: Int, private val g: Float) {
        private val buffer = FloatArray(delaySamples)
        private var pos = 0

        fun process(input: Float): Float {
            val delayed = buffer[pos]
            val v = input + g * delayed
            val y = delayed - g * v
            buffer[pos] = v
            pos = if (pos + 1 >= buffer.size) 0 else pos + 1
            return y
        }

        fun reset() {
            buffer.fill(0f)
            pos = 0
        }
    }

    private class DelayLine(delaySamples: Int) {
        private val buffer = FloatArray(delaySamples)
        private var pos = 0

        fun process(input: Float): Float {
            val out = buffer[pos]
            buffer[pos] = input
            pos = if (pos + 1 >= buffer.size) 0 else pos + 1
            return out
        }

        fun reset() {
            buffer.fill(0f)
            pos = 0
        }
    }
}
