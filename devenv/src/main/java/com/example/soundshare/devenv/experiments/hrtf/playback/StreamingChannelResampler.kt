package com.example.soundshare.devenv.experiments.hrtf.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Allocation-free, continuous stateful polyphase Blackman-windowed sinc resampler
 * converting arbitrary [sourceSampleRate] (e.g. `32,000 Hz`, `44,100 Hz`, `96,000 Hz`)
 * to [targetSampleRate] (default `48,000 Hz`) across [channels] (`8`) channels with zero
 * block-boundary clicks.
 *
 * Uses exact rational output-frame indexing to prevent phase drift across long songs, and
 * performs a zero-overhead passthrough when `sourceSampleRate == targetSampleRate`.
 */
class StreamingChannelResampler(
    sourceSampleRate: Int,
    val targetSampleRate: Int = TARGET_SAMPLE_RATE,
    val channels: Int = NUM_71_CHANNELS,
) {
    var sourceSampleRate: Int = sourceSampleRate.coerceAtLeast(1)
        private set

    private var ratio: Double = this.sourceSampleRate.toDouble() / targetSampleRate.coerceAtLeast(1).toDouble()
    private val ring = Array(channels) { FloatArray(RING_SIZE) }
    private var totalFramesPushed = 0L
    private var outputFrameCount = 0L

    private var polyphaseTable: FloatArray = if (this.sourceSampleRate == targetSampleRate) {
        EMPTY_TABLE
    } else {
        buildPolyphaseTable(ratio)
    }

    val isPassthrough: Boolean
        get() = sourceSampleRate == targetSampleRate

    fun reconfigure(newSourceSampleRate: Int) {
        val clamped = newSourceSampleRate.coerceAtLeast(1)
        if (clamped == sourceSampleRate) return
        sourceSampleRate = clamped
        ratio = sourceSampleRate.toDouble() / targetSampleRate.coerceAtLeast(1).toDouble()
        polyphaseTable = if (isPassthrough) EMPTY_TABLE else buildPolyphaseTable(ratio)
        reset()
    }

    fun reset() {
        for (ch in 0 until channels) {
            ring[ch].fill(0f)
        }
        totalFramesPushed = 0L
        outputFrameCount = 0L
    }

    fun pushInputFrame(planarFrame: FloatArray) {
        val writeIdx = (totalFramesPushed and RING_MASK).toInt()
        val count = minOf(channels, planarFrame.size)
        for (ch in 0 until count) {
            ring[ch][writeIdx] = sanitizeSample(planarFrame[ch])
        }
        for (ch in count until channels) {
            ring[ch][writeIdx] = 0f
        }
        totalFramesPushed++
    }

    fun canProduceOutput(): Boolean {
        if (isPassthrough) {
            return totalFramesPushed > outputFrameCount
        }
        val readPos = (outputFrameCount.toDouble() * sourceSampleRate.toDouble()) / targetSampleRate.toDouble()
        val neededFrame = floor(readPos).toLong() + HALF_TAPS
        return totalFramesPushed > neededFrame
    }

    fun popOutputFrame(outputs: Array<FloatArray>, frameIdx: Int) {
        if (isPassthrough) {
            val idx = (outputFrameCount and RING_MASK).toInt()
            for (ch in 0 until channels) {
                outputs[ch][frameIdx] = ring[ch][idx]
            }
            outputFrameCount++
            return
        }

        val readPos = (outputFrameCount.toDouble() * sourceSampleRate.toDouble()) / targetSampleRate.toDouble()
        val center = floor(readPos)
        val frac = (readPos - center).coerceIn(0.0, 0.999999)
        val phase = ((frac * PHASE_STEPS).toInt()).coerceIn(0, PHASE_STEPS - 1)
        val baseOffset = phase * TAPS
        val centerLong = center.toLong()

        for (ch in 0 until channels) {
            outputs[ch][frameIdx] = convolveChannel(ring[ch], centerLong, baseOffset)
        }
        outputFrameCount++
    }

    fun popOutputFrame(outFrame: FloatArray) {
        if (isPassthrough) {
            val idx = (outputFrameCount and RING_MASK).toInt()
            for (ch in 0 until channels) {
                outFrame[ch] = ring[ch][idx]
            }
            outputFrameCount++
            return
        }

        val readPos = (outputFrameCount.toDouble() * sourceSampleRate.toDouble()) / targetSampleRate.toDouble()
        val center = floor(readPos)
        val frac = (readPos - center).coerceIn(0.0, 0.999999)
        val phase = ((frac * PHASE_STEPS).toInt()).coerceIn(0, PHASE_STEPS - 1)
        val baseOffset = phase * TAPS
        val centerLong = center.toLong()

        for (ch in 0 until channels) {
            outFrame[ch] = convolveChannel(ring[ch], centerLong, baseOffset)
        }
        outputFrameCount++
    }

    private fun convolveChannel(chRing: FloatArray, centerLong: Long, baseOffset: Int): Float {
        var acc = 0f
        for (k in 0 until TAPS) {
            val sampleIndex = centerLong + (k - (HALF_TAPS - 1))
            val sample = if (sampleIndex >= 0L) {
                chRing[(sampleIndex and RING_MASK).toInt()]
            } else {
                0f
            }
            acc += sample * polyphaseTable[baseOffset + k]
        }
        return sanitizeSample(acc)
    }

    private companion object {
        const val TAPS = 32
        const val HALF_TAPS = TAPS / 2
        const val RING_SIZE = 2048
        const val RING_MASK = (RING_SIZE - 1).toLong()
        const val PHASE_STEPS = 512
        val EMPTY_TABLE = FloatArray(0)

        fun buildPolyphaseTable(ratio: Double): FloatArray {
            val table = FloatArray(PHASE_STEPS * TAPS)
            val fc = if (ratio > 1.0) (0.45 / ratio).coerceIn(0.04, 0.45) else 0.45
            val twoFc = 2.0 * fc

            for (phase in 0 until PHASE_STEPS) {
                val frac = phase.toDouble() / PHASE_STEPS.toDouble()
                var sum = 0.0
                val rowOffset = phase * TAPS
                for (k in 0 until TAPS) {
                    val x = (k - (HALF_TAPS - 1)).toDouble() - frac
                    val sinc = if (abs(x) < 1e-8) {
                        twoFc
                    } else {
                        val arg = PI * twoFc * x
                        twoFc * (sin(arg) / arg)
                    }
                    val winPos = (0.5 + x / TAPS.toDouble()).coerceIn(0.0, 1.0)
                    val window = 0.42 - 0.5 * cos(2.0 * PI * winPos) + 0.08 * cos(4.0 * PI * winPos)
                    val weight = sinc * window
                    table[rowOffset + k] = weight.toFloat()
                    sum += weight
                }
                if (sum > 1e-9) {
                    val inv = (1.0 / sum).toFloat()
                    for (k in 0 until TAPS) {
                        table[rowOffset + k] *= inv
                    }
                }
            }
            return table
        }
    }
}
