package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

internal const val TARGET_SAMPLE_RATE = 48_000
internal const val NUM_71_CHANNELS = 8
internal const val FADE_SAMPLES = 240 // 5 ms at 48,000 Hz
internal const val PING_DURATION_SAMPLES = 28_800 // 600 ms at 48,000 Hz
internal const val LFE_PING_FREQ_HZ = 55.0

/**
 * Paul Kellet's refined 7-stage pink noise generator.
 * Deterministic when given a fixed [seed] and allocation-free per sample.
 */
internal class PinkNoiseGenerator(private val seed: Long = 0x50494E4BL) {
    private var rng = Random(seed)
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var b3 = 0f
    private var b4 = 0f
    private var b5 = 0f
    private var b6 = 0f

    fun nextSample(): Float {
        val white = rng.nextFloat() * 2f - 1f
        b0 = 0.99886f * b0 + white * 0.0555179f
        b1 = 0.99332f * b1 + white * 0.0750759f
        b2 = 0.96900f * b2 + white * 0.1538520f
        b3 = 0.86650f * b3 + white * 0.3104856f
        b4 = 0.55000f * b4 + white * 0.5329522f
        b5 = -0.7616f * b5 - white * 0.0168980f
        val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f) * 0.11f
        b6 = white * 0.115926f
        return sanitizeSample(pink).coerceIn(-0.95f, 0.95f)
    }

    fun reset() {
        rng = Random(seed)
        b0 = 0f
        b1 = 0f
        b2 = 0f
        b3 = 0f
        b4 = 0f
        b5 = 0f
        b6 = 0f
    }
}

/**
 * Thread-safe, lock-free 600 ms speaker verification burst generator.
 * Emits broadband pink noise for directional speakers or a 55 Hz sine pulse for [Speaker71.LFE],
 * shaped with smooth 5 ms raised-cosine fade-in/out ramps.
 */
internal class SpeakerPingOverlay(seed: Long = 0x50494E47L) {
    private val pendingSpeaker = AtomicReference<Speaker71?>(null)
    private val pink = PinkNoiseGenerator(seed)

    @Volatile
    var activeSpeaker: Speaker71? = null
        private set

    private var samplePos = 0

    val isActive: Boolean
        get() = activeSpeaker != null || pendingSpeaker.get() != null

    fun trigger(speaker: Speaker71) {
        pendingSpeaker.set(speaker)
    }

    fun consumePending() {
        val next = pendingSpeaker.getAndSet(null)
        if (next != null) {
            activeSpeaker = next
            samplePos = 0
        }
    }

    fun nextSample(speakerOut: Array<Speaker71?>): Float {
        val speaker = activeSpeaker
        if (speaker == null) {
            speakerOut[0] = null
            return 0f
        }
        val pos = samplePos
        if (pos >= PING_DURATION_SAMPLES) {
            activeSpeaker = null
            speakerOut[0] = null
            return 0f
        }
        val env = raisedCosineEnvelope(pos, PING_DURATION_SAMPLES, FADE_SAMPLES)
        val raw = if (speaker == Speaker71.LFE) {
            0.35f * sin(2.0 * PI * LFE_PING_FREQ_HZ * pos / TARGET_SAMPLE_RATE).toFloat()
        } else {
            pink.nextSample()
        }
        speakerOut[0] = speaker
        samplePos = pos + 1
        if (samplePos >= PING_DURATION_SAMPLES) {
            activeSpeaker = null
        }
        return sanitizeSample(raw * env)
    }

    fun reset() {
        pendingSpeaker.set(null)
        activeSpeaker = null
        samplePos = 0
        pink.reset()
    }
}

/**
 * Smooth raised-cosine envelope in [0f, 1f] with [fadeSamples] attack and release ramps.
 */
internal fun raisedCosineEnvelope(pos: Int, totalLength: Int, fadeSamples: Int): Float {
    if (pos < 0 || pos >= totalLength) return 0f
    val ramp = fadeSamples.coerceAtMost(totalLength / 2)
    if (ramp <= 0) return 1f
    return when {
        pos < ramp -> 0.5f * (1f - cos(PI * pos / ramp).toFloat())
        pos >= totalLength - ramp -> {
            val rem = totalLength - 1 - pos
            0.5f * (1f - cos(PI * rem / ramp).toFloat())
        }
        else -> 1f
    }
}

internal fun sanitizeSample(value: Float): Float = if (value.isFinite()) value else 0f

internal const val SPEAKER_ACTIVITY_THRESHOLD = 1e-5f

/**
 * Computes the bitmask of [Speaker71] channels whose peak magnitude in `[0, frameCount)` exceeds
 * [SPEAKER_ACTIVITY_THRESHOLD], then overlays any active [SpeakerPingOverlay] burst cleanly.
 * Zero heap allocations.
 */
internal fun applyPingAndComputeSpeakerMask(
    outputs: Array<FloatArray>,
    frameCount: Int,
    pingOverlay: SpeakerPingOverlay,
    pingSpeakerScratch: Array<Speaker71?>,
): Int {
    var mask = 0
    for (ch in 0 until NUM_71_CHANNELS) {
        val buf = outputs[ch]
        for (i in 0 until frameCount) {
            if (kotlin.math.abs(buf[i]) > SPEAKER_ACTIVITY_THRESHOLD) {
                mask = mask or (1 shl ch)
                break
            }
        }
    }

    pingOverlay.consumePending()
    if (pingOverlay.isActive) {
        for (i in 0 until frameCount) {
            val sample = pingOverlay.nextSample(pingSpeakerScratch)
            val speaker = pingSpeakerScratch[0] ?: break
            val ch = speaker.channelIndex
            outputs[ch][i] = sanitizeSample(outputs[ch][i] + sample).coerceIn(-1f, 1f)
            mask = mask or speaker.maskBit
        }
    }
    return mask
}

/**
 * Maps source channel indices to [Speaker71.channelIndex] (`0..7`).
 * Honors `WAVE_FORMAT_EXTENSIBLE` channel masks when provided, otherwise uses standard SMPTE order.
 */
internal object SpeakerChannelMapper {
    // Standard WAVE_FORMAT_EXTENSIBLE speaker bit flags
    private const val SPEAKER_FRONT_LEFT = 0x1
    private const val SPEAKER_FRONT_RIGHT = 0x2
    private const val SPEAKER_FRONT_CENTER = 0x4
    private const val SPEAKER_LOW_FREQUENCY = 0x8
    private const val SPEAKER_BACK_LEFT = 0x10
    private const val SPEAKER_BACK_RIGHT = 0x20
    private const val SPEAKER_SIDE_LEFT = 0x200
    private const val SPEAKER_SIDE_RIGHT = 0x400

    private val WAVE_MASK_ORDER = intArrayOf(
        SPEAKER_FRONT_LEFT,
        SPEAKER_FRONT_RIGHT,
        SPEAKER_FRONT_CENTER,
        SPEAKER_LOW_FREQUENCY,
        SPEAKER_BACK_LEFT,
        SPEAKER_BACK_RIGHT,
        0x40, // FRONT_LEFT_OF_CENTER
        0x80, // FRONT_RIGHT_OF_CENTER
        0x100, // BACK_CENTER
        SPEAKER_SIDE_LEFT,
        SPEAKER_SIDE_RIGHT,
    )

    fun buildChannelMap(sourceChannels: Int, waveChannelMask: Int = 0): IntArray {
        if (sourceChannels <= 0) return IntArray(0)
        if (waveChannelMask != 0) {
            val mapped = IntArray(sourceChannels) { -1 }
            var ch = 0
            for (bit in WAVE_MASK_ORDER) {
                if ((waveChannelMask and bit) != 0 && ch < sourceChannels) {
                    mapped[ch] = when (bit) {
                        SPEAKER_FRONT_LEFT -> Speaker71.FL.channelIndex
                        SPEAKER_FRONT_RIGHT -> Speaker71.FR.channelIndex
                        SPEAKER_FRONT_CENTER -> Speaker71.FC.channelIndex
                        SPEAKER_LOW_FREQUENCY -> Speaker71.LFE.channelIndex
                        SPEAKER_BACK_LEFT -> Speaker71.BL.channelIndex
                        SPEAKER_BACK_RIGHT -> Speaker71.BR.channelIndex
                        SPEAKER_SIDE_LEFT -> Speaker71.SL.channelIndex
                        SPEAKER_SIDE_RIGHT -> Speaker71.SR.channelIndex
                        else -> -1
                    }
                    ch++
                }
            }
            if (mapped.any { it >= 0 }) return mapped
        }

        return when (sourceChannels) {
            1 -> intArrayOf(Speaker71.FC.channelIndex)
            2 -> intArrayOf(Speaker71.FL.channelIndex, Speaker71.FR.channelIndex)
            3 -> intArrayOf(
                Speaker71.FL.channelIndex,
                Speaker71.FR.channelIndex,
                Speaker71.FC.channelIndex,
            )
            4 -> intArrayOf(
                Speaker71.FL.channelIndex,
                Speaker71.FR.channelIndex,
                Speaker71.BL.channelIndex,
                Speaker71.BR.channelIndex,
            )
            5 -> intArrayOf(
                Speaker71.FL.channelIndex,
                Speaker71.FR.channelIndex,
                Speaker71.FC.channelIndex,
                Speaker71.BL.channelIndex,
                Speaker71.BR.channelIndex,
            )
            6 -> intArrayOf(
                Speaker71.FL.channelIndex,
                Speaker71.FR.channelIndex,
                Speaker71.FC.channelIndex,
                Speaker71.LFE.channelIndex,
                Speaker71.BL.channelIndex,
                Speaker71.BR.channelIndex,
            )
            7 -> intArrayOf(
                Speaker71.FL.channelIndex,
                Speaker71.FR.channelIndex,
                Speaker71.FC.channelIndex,
                Speaker71.LFE.channelIndex,
                Speaker71.BL.channelIndex,
                Speaker71.BR.channelIndex,
                Speaker71.SL.channelIndex,
            )
            else -> IntArray(sourceChannels) { idx ->
                if (idx < NUM_71_CHANNELS) idx else -1
            }
        }
    }
}

/**
 * Allocation-free streaming polyphase Blackman-windowed sinc resampler.
 * Resamples [NUM_71_CHANNELS] planar channels from [sourceSampleRate] to [targetSampleRate].
 */
internal class StreamingWindowedSincResampler(
    sourceSampleRate: Int,
    private val targetSampleRate: Int = TARGET_SAMPLE_RATE,
) {
    private var sourceRate = sourceSampleRate.coerceAtLeast(1)
    private var ratio = sourceRate.toDouble() / targetSampleRate.toDouble()
    private val ring = Array(NUM_71_CHANNELS) { FloatArray(RING_SIZE) }
    private var totalFramesPushed = 0L
    private var readPos = 0.0

    private var polyphaseTable = buildPolyphaseTable(ratio)

    val isPassthrough: Boolean
        get() = sourceRate == targetSampleRate

    fun reconfigure(newSourceSampleRate: Int) {
        val clamped = newSourceSampleRate.coerceAtLeast(1)
        if (clamped == sourceRate) return
        sourceRate = clamped
        ratio = sourceRate.toDouble() / targetSampleRate.toDouble()
        polyphaseTable = buildPolyphaseTable(ratio)
        reset()
    }

    fun reset() {
        for (ch in 0 until NUM_71_CHANNELS) {
            ring[ch].fill(0f)
        }
        totalFramesPushed = 0L
        readPos = 0.0
    }

    fun pushInputFrame(planarFrame: FloatArray) {
        val writeIdx = (totalFramesPushed % RING_SIZE).toInt()
        for (ch in 0 until NUM_71_CHANNELS) {
            ring[ch][writeIdx] = sanitizeSample(planarFrame[ch])
        }
        totalFramesPushed++
    }

    fun canProduceOutput(): Boolean {
        if (isPassthrough) {
            return totalFramesPushed > readPos.toLong()
        }
        val neededFrame = floor(readPos).toLong() + HALF_TAPS
        return totalFramesPushed > neededFrame
    }

    fun popOutputFrame(outputs: Array<FloatArray>, frameIdx: Int) {
        if (isPassthrough) {
            val idx = (readPos.toLong() % RING_SIZE).toInt()
            for (ch in 0 until NUM_71_CHANNELS) {
                outputs[ch][frameIdx] = ring[ch][idx]
            }
            readPos += 1.0
            return
        }

        val center = floor(readPos)
        val frac = (readPos - center).coerceIn(0.0, 0.999999)
        val phase = ((frac * PHASE_STEPS).toInt()).coerceIn(0, PHASE_STEPS - 1)
        val baseOffset = phase * TAPS
        val centerLong = center.toLong()

        for (ch in 0 until NUM_71_CHANNELS) {
            var acc = 0f
            val chRing = ring[ch]
            for (k in 0 until TAPS) {
                val sampleIndex = centerLong + (k - (HALF_TAPS - 1))
                val sample = if (sampleIndex >= 0L) {
                    chRing[(sampleIndex % RING_SIZE).toInt()]
                } else {
                    0f
                }
                acc += sample * polyphaseTable[baseOffset + k]
            }
            outputs[ch][frameIdx] = sanitizeSample(acc)
        }
        readPos += ratio
    }

    private companion object {
        const val TAPS = 16
        const val HALF_TAPS = TAPS / 2
        const val RING_SIZE = 64
        const val PHASE_STEPS = 512

        fun buildPolyphaseTable(ratio: Double): FloatArray {
            val table = FloatArray(PHASE_STEPS * TAPS)
            val fc = if (ratio > 1.0) (0.45 / ratio).coerceIn(0.05, 0.45) else 0.45
            val twoFc = 2.0 * fc

            for (phase in 0 until PHASE_STEPS) {
                val frac = phase.toDouble() / PHASE_STEPS.toDouble()
                var sum = 0.0
                val rowOffset = phase * TAPS
                for (k in 0 until TAPS) {
                    val x = (k - (HALF_TAPS - 1)).toDouble() - frac
                    val sinc = if (kotlin.math.abs(x) < 1e-8) {
                        twoFc
                    } else {
                        val arg = PI * twoFc * x
                        twoFc * (sin(arg) / arg)
                    }
                    // Blackman window centered at x = 0 across [-TAPS/2, TAPS/2]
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
