package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Deterministic, real-time-safe synthetic 7.1 & stereo test source at 48,000 Hz.
 * Zero heap allocations occur inside [readBlock].
 */
class Synthetic71TestSource(
    initialPattern: TestSourcePattern = TestSourcePattern.WALK_71,
    private val orbitPeriodSeconds: Float = 6.0f,
    seed: Long = 0x50494E4BL,
) : MultichannelAudioSource {

    override val sampleRate: Int = TARGET_SAMPLE_RATE

    @Volatile
    private var activePattern: TestSourcePattern = initialPattern

    private val pendingPattern = AtomicReference<TestSourcePattern?>(null)
    private val pingOverlay = SpeakerPingOverlay(seed xor 0x13572468L)
    private val pink = PinkNoiseGenerator(seed)

    @Volatile
    private var _activeSpeakerMask: Int = 0

    override val activeSpeakerMask: Int
        get() = _activeSpeakerMask

    override val channelCount: Int
        get() = if (activePattern == TestSourcePattern.STEREO_CHORD && !pingOverlay.isActive) 2 else NUM_71_CHANNELS

    override val displayName: String
        get() = when (currentPattern) {
            TestSourcePattern.WALK_71 -> "7.1 Channel Walk"
            TestSourcePattern.ORBIT_360 -> "360° Orbit Sweep"
            TestSourcePattern.STEREO_CHORD -> "Stereo Chord (A/B)"
            TestSourcePattern.PING_ONLY -> "Tap-to-Ping"
            TestSourcePattern.MOVING_OBJECT -> "Moving Object"
        }

    val currentPattern: TestSourcePattern
        get() = pendingPattern.get() ?: activePattern

    // Pattern counters
    private var walkSamplePos = 0L
    private var orbitSamplePos = 0L
    private var chordSamplePos = 0L

    // 1st-order ~80 Hz high-pass state for clean broadband pink bursts (removes DC/sub rumble)
    private var hpPrevX = 0f
    private var hpPrevY = 0f

    // Pre-allocated scratch buffers (zero allocations in readBlock)
    private val pingSpeakerScratch = arrayOfNulls<Speaker71>(1)
    private val vbapGainsScratch = FloatArray(NUM_71_CHANNELS)

    private val orbitPeriodSamples: Long =
        (orbitPeriodSeconds.coerceAtLeast(0.1f) * TARGET_SAMPLE_RATE).toLong().coerceAtLeast(1L)

    fun setPattern(pattern: TestSourcePattern) {
        pendingPattern.set(pattern)
    }

    override fun triggerSpeakerPing(speaker: Speaker71) {
        pingOverlay.trigger(speaker)
    }

    override fun reset() {
        pendingPattern.set(null)
        walkSamplePos = 0L
        orbitSamplePos = 0L
        chordSamplePos = 0L
        hpPrevX = 0f
        hpPrevY = 0f
        pink.reset()
        pingOverlay.reset()
        _activeSpeakerMask = 0
    }

    override fun readBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        require(outputs.size >= NUM_71_CHANNELS) { "outputs must have 8 channels" }
        if (frameCount <= 0) return 0

        for (ch in 0 until NUM_71_CHANNELS) {
            outputs[ch].fill(0f, 0, frameCount)
        }

        val nextPattern = pendingPattern.getAndSet(null)
        if (nextPattern != null && nextPattern != activePattern) {
            activePattern = nextPattern
            walkSamplePos = 0L
            orbitSamplePos = 0L
            chordSamplePos = 0L
            hpPrevX = 0f
            hpPrevY = 0f
        }

        pingOverlay.consumePending()
        if (pingOverlay.isActive) {
            val mask = renderPingBlock(outputs, frameCount)
            _activeSpeakerMask = mask
            return mask
        }

        val mask = when (activePattern) {
            TestSourcePattern.WALK_71 -> renderWalkBlock(outputs, frameCount)
            TestSourcePattern.ORBIT_360 -> renderOrbitBlock(outputs, frameCount)
            TestSourcePattern.STEREO_CHORD -> renderStereoChordBlock(outputs, frameCount)
            TestSourcePattern.PING_ONLY -> 0
            TestSourcePattern.MOVING_OBJECT -> renderOrbitBlock(outputs, frameCount)
        }
        _activeSpeakerMask = mask
        return mask
    }

    private fun renderPingBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        var mask = 0
        for (i in 0 until frameCount) {
            val sample = pingOverlay.nextSample(pingSpeakerScratch)
            val speaker = pingSpeakerScratch[0] ?: break
            outputs[speaker.channelIndex][i] = sample
            mask = mask or speaker.maskBit
        }
        return mask
    }

    private fun renderWalkBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        var mask = 0
        for (i in 0 until frameCount) {
            val cyclePos = (walkSamplePos % FULL_WALK_SAMPLES).toInt()
            val speakerIdx = cyclePos / WALK_STEP_SAMPLES
            val stepPos = cyclePos % WALK_STEP_SAMPLES

            if (stepPos < WALK_BURST_SAMPLES) {
                val speaker = WALK_ORDER[speakerIdx]
                val env = raisedCosineEnvelope(stepPos, WALK_BURST_SAMPLES, FADE_SAMPLES)
                val sample = if (speaker == Speaker71.LFE) {
                    0.35f * sin(2.0 * PI * LFE_PING_FREQ_HZ * stepPos / TARGET_SAMPLE_RATE).toFloat() * env
                } else {
                    filteredPinkSample() * env
                }
                outputs[speaker.channelIndex][i] = sanitizeSample(sample)
                mask = mask or speaker.maskBit
            }
            walkSamplePos++
        }
        return mask
    }

    private fun renderOrbitBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        var mask = 0
        for (i in 0 until frameCount) {
            val angleDeg = ((orbitSamplePos % orbitPeriodSamples).toDouble() /
                orbitPeriodSamples.toDouble() * 360.0).toFloat()
            computeVbapGains(angleDeg, vbapGainsScratch)

            val fadeIn = if (orbitSamplePos < FADE_SAMPLES) {
                0.5f * (1f - cos(PI * orbitSamplePos / FADE_SAMPLES).toFloat())
            } else {
                1f
            }
            val source = pink.nextSample() * fadeIn

            for (sIdx in HORIZONTAL_ORBIT_SPEAKERS.indices) {
                val speaker = HORIZONTAL_ORBIT_SPEAKERS[sIdx]
                val g = vbapGainsScratch[speaker.channelIndex]
                if (g > 1e-4f) {
                    outputs[speaker.channelIndex][i] = sanitizeSample(source * g)
                    mask = mask or speaker.maskBit
                }
            }
            orbitSamplePos++
        }
        return mask
    }

    private fun renderStereoChordBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        val fl = outputs[Speaker71.FL.channelIndex]
        val fr = outputs[Speaker71.FR.channelIndex]
        for (i in 0 until frameCount) {
            val t = chordSamplePos.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            val fadeIn = if (chordSamplePos < FADE_SAMPLES) {
                0.5f * (1f - cos(PI * chordSamplePos / FADE_SAMPLES).toFloat())
            } else {
                1f
            }

            // Warm Cmaj9 stereo pad + subtle breathing LFO
            val lfo = 0.85 + 0.15 * sin(2.0 * PI * 0.25 * t)
            val padL = (
                0.35 * sin(2.0 * PI * 130.81 * t) +
                    0.28 * sin(2.0 * PI * 196.00 * t) +
                    0.22 * sin(2.0 * PI * 329.63 * t) +
                    0.15 * sin(2.0 * PI * 587.33 * t)
                ) * lfo

            val padR = (
                0.35 * sin(2.0 * PI * 130.81 * t) +
                    0.28 * sin(2.0 * PI * 246.94 * t) +
                    0.22 * sin(2.0 * PI * 392.00 * t) +
                    0.15 * sin(2.0 * PI * 659.25 * t)
                ) * lfo

            // Gentle rhythmic pluck transient every 0.5 s alternating L/R emphasis
            val stepSamples = TARGET_SAMPLE_RATE / 2
            val stepIndex = (chordSamplePos / stepSamples).toInt()
            val stepPos = (chordSamplePos % stepSamples).toInt()
            val noteTime = stepPos.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            val attack = if (stepPos < FADE_SAMPLES) {
                0.5 * (1.0 - cos(PI * stepPos / FADE_SAMPLES))
            } else {
                1.0
            }
            val pluckEnv = attack * exp(-noteTime * 7.5)
            val melodyFreq = MELODY_FREQS[stepIndex % MELODY_FREQS.size]
            val pluck = (sin(2.0 * PI * melodyFreq * t) + 0.35 * sin(4.0 * PI * melodyFreq * t)) *
                pluckEnv * 0.35
            val leftTransient = if (stepIndex % 2 == 0) pluck * 0.85 else pluck * 0.35
            val rightTransient = if (stepIndex % 2 == 1) pluck * 0.85 else pluck * 0.35

            fl[i] = sanitizeSample(((padL * 0.24 + leftTransient) * fadeIn).toFloat())
            fr[i] = sanitizeSample(((padR * 0.24 + rightTransient) * fadeIn).toFloat())
            chordSamplePos++
        }
        return Speaker71.FL.maskBit or Speaker71.FR.maskBit
    }

    private fun filteredPinkSample(): Float {
        val x = pink.nextSample()
        // 1st-order 80 Hz high-pass: alpha = 0.9896 at 48 kHz
        val y = 0.9896f * (hpPrevY + x - hpPrevX)
        hpPrevX = x
        hpPrevY = y
        return sanitizeSample(y).coerceIn(-0.95f, 0.95f)
    }

    internal companion object {
        const val WALK_BURST_SAMPLES = 43_200 // 0.9 s at 48 kHz
        const val WALK_GAP_SAMPLES = 12_000   // 0.25 s at 48 kHz
        const val WALK_STEP_SAMPLES = WALK_BURST_SAMPLES + WALK_GAP_SAMPLES
        const val FULL_WALK_SAMPLES = WALK_STEP_SAMPLES * 8

        val WALK_ORDER: List<Speaker71> = listOf(
            Speaker71.FL,
            Speaker71.FC,
            Speaker71.FR,
            Speaker71.SR,
            Speaker71.BR,
            Speaker71.BL,
            Speaker71.SL,
            Speaker71.LFE,
        )

        private val HORIZONTAL_ORBIT_SPEAKERS: List<Speaker71> = Speaker71.HORIZONTAL_CLOCKWISE
        private val HORIZONTAL_ANGLES_DEG = floatArrayOf(0f, 30f, 90f, 135f, 225f, 270f, 330f, 360f)
        private val MELODY_FREQS = doubleArrayOf(329.63, 392.00, 493.88, 587.33)

        /**
         * Constant-power pairwise VBAP gains around the 7 horizontal speakers.
         * Guarantees `sum(gains^2) == 1.0f` for every angle in [0, 360).
         */
        internal fun computeVbapGains(angleDeg: Float, gainsOut: FloatArray) {
            gainsOut.fill(0f)
            var wrapped = angleDeg % 360f
            if (wrapped < 0f) wrapped += 360f

            var segIdx = 0
            while (segIdx < HORIZONTAL_ORBIT_SPEAKERS.size - 1 &&
                wrapped >= HORIZONTAL_ANGLES_DEG[segIdx + 1]
            ) {
                segIdx++
            }
            val startAngle = HORIZONTAL_ANGLES_DEG[segIdx]
            val endAngle = HORIZONTAL_ANGLES_DEG[segIdx + 1]
            val span = (endAngle - startAngle).coerceAtLeast(1e-4f)
            val t = ((wrapped - startAngle) / span).coerceIn(0f, 1f)
            val theta = t * (PI * 0.5)

            val speakerA = HORIZONTAL_ORBIT_SPEAKERS[segIdx]
            val speakerB = HORIZONTAL_ORBIT_SPEAKERS[(segIdx + 1) % HORIZONTAL_ORBIT_SPEAKERS.size]
            gainsOut[speakerA.channelIndex] = cos(theta).toFloat()
            gainsOut[speakerB.channelIndex] = sin(theta).toFloat()
        }
    }
}
