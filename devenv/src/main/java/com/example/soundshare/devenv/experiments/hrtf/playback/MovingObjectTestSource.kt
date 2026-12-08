package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

enum class MovingObjectTone {
    PINK_PULSE,
    CLICK_TRAIN,
    WARM_SYNTH,
}

/**
 * Real-time-safe 8-channel moving-object spatialization source at 48,000 Hz.
 *
 * Uses 7-speaker horizontal pairwise VBAP around `FL(-30°), FC(0°), FR(+30°), SR(+90°),
 * BR(+135°), BL(-135°), SL(-90°)` with smooth constant-power interior blending (`r < 0.45`)
 * and subtle LFE warmth near center. Zero heap allocations occur inside [readBlock].
 */
class MovingObjectTestSource(
    initialTrajectory: ObjectTrajectory = ObjectTrajectory.ORBIT_360,
    initialTone: MovingObjectTone = MovingObjectTone.PINK_PULSE,
    initialSpeed: Float = 1.0f,
    private val basePeriodSeconds: Float = 6.0f,
    seed: Long = 0x4D4F5645L,
) : MultichannelAudioSource {

    override val sampleRate: Int = TARGET_SAMPLE_RATE
    override val channelCount: Int = NUM_71_CHANNELS

    @Volatile
    private var activeTrajectory: ObjectTrajectory = initialTrajectory

    @Volatile
    private var activeTone: MovingObjectTone = initialTone

    @Volatile
    private var activeSpeed: Float = initialSpeed.coerceIn(MIN_SPEED, MAX_SPEED)

    private val pendingTrajectory = AtomicReference<ObjectTrajectory?>(null)
    private val pendingTone = AtomicReference<MovingObjectTone?>(null)
    private val manualTarget = AtomicReference(SpatialPoint(0f, 1f, active = true))
    private val pingOverlay = SpeakerPingOverlay(seed xor 0x24681357L)
    private val pink = PinkNoiseGenerator(seed)

    @Volatile
    private var _activeSpeakerMask: Int = 0

    override val activeSpeakerMask: Int
        get() = _activeSpeakerMask

    @Volatile
    private var _currentObjectPosition: SpatialPoint =
        evaluateTrajectoryPoint(initialTrajectory, 0.0, manualTarget.get())

    val currentObjectPosition: SpatialPoint
        get() = _currentObjectPosition

    val currentTrajectory: ObjectTrajectory
        get() = pendingTrajectory.get() ?: activeTrajectory

    val currentTone: MovingObjectTone
        get() = activeTone

    val currentSpeed: Float
        get() = activeSpeed

    override val displayName: String
        get() = when (currentTrajectory) {
            ObjectTrajectory.MANUAL_DRAG -> "Moving Object (Manual)"
            ObjectTrajectory.ORBIT_360 -> "Moving Object (360° Orbit)"
            ObjectTrajectory.FIGURE_8 -> "Moving Object (Figure-8)"
            ObjectTrajectory.FRONT_TO_BACK -> "Moving Object (Front ↔ Back)"
            ObjectTrajectory.DIAGONAL_SWEEP -> "Moving Object (Diagonal)"
        }

    // Trajectory & synthesis state (audio thread only)
    private var trajectoryPhase = 0.0
    private var toneSamplePos = 0L
    private var currentX = _currentObjectPosition.x
    private var currentY = _currentObjectPosition.y
    private var lastAzimuthDeg = 0f
    private var manualPositionInitialized = false

    // Filter states
    private var hpPrevX = 0f
    private var hpPrevY = 0f
    private var lfeLpState = 0f

    // Pre-allocated scratch buffers (zero allocations in readBlock)
    private val gainsScratch = FloatArray(NUM_71_CHANNELS)
    private val ringGainsScratch = FloatArray(NUM_71_CHANNELS)
    private val pingSpeakerScratch = arrayOfNulls<Speaker71>(1)

    private val safeBasePeriodSeconds = basePeriodSeconds.coerceAtLeast(0.5f)

    fun setTrajectory(trajectory: ObjectTrajectory) {
        pendingTrajectory.set(trajectory)
        if (trajectory == ObjectTrajectory.MANUAL_DRAG) {
            val target = manualTarget.get()
            _currentObjectPosition = SpatialPoint(target.x, target.y, active = true)
        }
    }

    fun setTone(tone: MovingObjectTone) {
        pendingTone.set(tone)
        activeTone = tone
    }

    fun setSpeed(speed: Float) {
        activeSpeed = if (speed.isFinite()) speed.coerceIn(MIN_SPEED, MAX_SPEED) else 1.0f
    }

    fun setManualPosition(x: Float, y: Float) {
        val clamped = clampToUnitDisk(x, y)
        manualTarget.set(clamped)
        if (currentTrajectory == ObjectTrajectory.MANUAL_DRAG && !manualPositionInitialized) {
            _currentObjectPosition = clamped
        }
    }

    override fun triggerSpeakerPing(speaker: Speaker71) {
        pingOverlay.trigger(speaker)
    }

    override fun reset() {
        pendingTrajectory.set(null)
        pendingTone.set(null)
        trajectoryPhase = 0.0
        toneSamplePos = 0L
        hpPrevX = 0f
        hpPrevY = 0f
        lfeLpState = 0f
        lastAzimuthDeg = 0f
        manualPositionInitialized = false
        pink.reset()
        pingOverlay.reset()
        val initialPt = evaluateTrajectoryPoint(activeTrajectory, 0.0, manualTarget.get())
        currentX = initialPt.x
        currentY = initialPt.y
        _currentObjectPosition = initialPt
        _activeSpeakerMask = 0
    }

    override fun close() {
        pingOverlay.reset()
        _activeSpeakerMask = 0
    }

    override fun readBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        require(outputs.size >= NUM_71_CHANNELS) { "outputs must have 8 channels" }
        if (frameCount <= 0) return 0

        for (ch in 0 until NUM_71_CHANNELS) {
            outputs[ch].fill(0f, 0, frameCount)
        }

        pendingTone.getAndSet(null)?.let { nextTone ->
            if (nextTone != activeTone) {
                activeTone = nextTone
            }
        }

        val nextTrajectory = pendingTrajectory.getAndSet(null)
        if (nextTrajectory != null && nextTrajectory != activeTrajectory) {
            activeTrajectory = nextTrajectory
            trajectoryPhase = 0.0
            manualPositionInitialized = false
        }

        pingOverlay.consumePending()
        if (pingOverlay.isActive) {
            var pingMask = 0
            for (i in 0 until frameCount) {
                val sample = pingOverlay.nextSample(pingSpeakerScratch)
                val speaker = pingSpeakerScratch[0] ?: break
                outputs[speaker.channelIndex][i] = sample
                pingMask = pingMask or speaker.maskBit
            }
            _activeSpeakerMask = pingMask
            return pingMask
        }

        val trajectory = activeTrajectory
        val tone = activeTone
        val speed = activeSpeed
        val phaseStep = speed.toDouble() / (safeBasePeriodSeconds.toDouble() * TARGET_SAMPLE_RATE.toDouble())

        val manualGoal = manualTarget.get()
        val snapManual = trajectory == ObjectTrajectory.MANUAL_DRAG && !manualPositionInitialized
        if (snapManual) {
            currentX = manualGoal.x
            currentY = manualGoal.y
            manualPositionInitialized = true
        }
        val manualStartX = currentX
        val manualStartY = currentY
        val rampSamples = minOf(frameCount, MANUAL_SMOOTH_SAMPLES).coerceAtLeast(1)

        var mask = 0
        for (i in 0 until frameCount) {
            val px: Float
            val py: Float
            if (trajectory == ObjectTrajectory.MANUAL_DRAG) {
                if (snapManual || (manualStartX == manualGoal.x && manualStartY == manualGoal.y)) {
                    px = manualGoal.x
                    py = manualGoal.y
                } else {
                    val alpha = if (i + 1 >= rampSamples) 1f else (i + 1).toFloat() / rampSamples.toFloat()
                    px = manualStartX + (manualGoal.x - manualStartX) * alpha
                    py = manualStartY + (manualGoal.y - manualStartY) * alpha
                }
                currentX = px
                currentY = py
            } else {
                px = evaluateTrajectoryX(trajectory, trajectoryPhase)
                py = evaluateTrajectoryY(trajectory, trajectoryPhase)
                currentX = px
                currentY = py
                trajectoryPhase += phaseStep
                if (trajectoryPhase >= 1.0) {
                    trajectoryPhase -= 1.0
                }
            }

            lastAzimuthDeg = computeSpatialGains(
                x = px,
                y = py,
                lastAzimuthDeg = lastAzimuthDeg,
                ringGainsScratch = ringGainsScratch,
                gainsOut = gainsScratch,
            )

            val fadeIn = if (toneSamplePos < FADE_SAMPLES) {
                0.5f * (1f - cos(PI * toneSamplePos / FADE_SAMPLES).toFloat())
            } else {
                1f
            }
            val mono = nextToneSample(tone, toneSamplePos) * fadeIn

            for (sIdx in HORIZONTAL_SPEAKERS.indices) {
                val speaker = HORIZONTAL_SPEAKERS[sIdx]
                val g = gainsScratch[speaker.channelIndex]
                if (g > GAIN_EPSILON) {
                    outputs[speaker.channelIndex][i] = sanitizeSample(mono * g)
                    mask = mask or speaker.maskBit
                }
            }

            val lfeGain = gainsScratch[Speaker71.LFE.channelIndex]
            lfeLpState += LFE_LP_ALPHA * (mono - lfeLpState)
            if (lfeGain > GAIN_EPSILON) {
                outputs[Speaker71.LFE.channelIndex][i] = sanitizeSample(lfeLpState * lfeGain)
                mask = mask or Speaker71.LFE.maskBit
            }

            toneSamplePos++
        }

        _currentObjectPosition = SpatialPoint(x = currentX, y = currentY, active = mask != 0)
        _activeSpeakerMask = mask
        return mask
    }

    private fun nextToneSample(tone: MovingObjectTone, sampleIndex: Long): Float = when (tone) {
        MovingObjectTone.PINK_PULSE -> {
            val raw = pink.nextSample()
            val hp = 0.9896f * (hpPrevY + raw - hpPrevX)
            hpPrevX = raw
            hpPrevY = hp
            val t = sampleIndex.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            // Smooth 2 Hz broadband pulse staying >= 0.35 so tracking remains continuous
            val pulseEnv = 0.35f + 0.65f * (0.5f * (1f - cos(2.0 * PI * 2.0 * t).toFloat()))
            sanitizeSample(hp * pulseEnv).coerceIn(-0.95f, 0.95f)
        }

        MovingObjectTone.CLICK_TRAIN -> {
            val posInBeat = (sampleIndex % CLICK_PERIOD_SAMPLES).toInt()
            if (posInBeat < CLICK_BURST_SAMPLES) {
                val env = raisedCosineEnvelope(posInBeat, CLICK_BURST_SAMPLES, CLICK_FADE_SAMPLES)
                val t = posInBeat.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                val impulse = (
                    0.50 * sin(2.0 * PI * 1100.0 * t) +
                        0.30 * sin(2.0 * PI * 2650.0 * t) +
                        0.20 * pink.nextSample()
                    ).toFloat() * env * 0.85f
                sanitizeSample(impulse)
            } else {
                // Ultra-low-level continuity bed (-34 dBFS) keeps angle audible between clicks
                sanitizeSample(pink.nextSample() * 0.02f)
            }
        }

        MovingObjectTone.WARM_SYNTH -> {
            val t = sampleIndex.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            val vibrato = 1.0 + 0.004 * sin(2.0 * PI * 4.5 * t)
            val breath = 0.82 + 0.18 * sin(2.0 * PI * 0.35 * t)
            val synth = (
                0.42 * sin(2.0 * PI * 146.83 * vibrato * t) +
                    0.28 * sin(2.0 * PI * 220.00 * vibrato * t) +
                    0.18 * sin(2.0 * PI * 293.66 * vibrato * t) +
                    0.12 * sin(2.0 * PI * 440.00 * vibrato * t)
                ) * breath * 0.36
            sanitizeSample(synth.toFloat())
        }
    }

    internal companion object {
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 2.0f

        private const val INTERIOR_RADIUS = 0.45f
        private const val INTERIOR_UNIFORM_GAIN = 0.37796447f // 1 / sqrt(7)
        private const val LFE_CENTER_WARMTH_GAIN = 0.14f
        private const val LFE_LP_ALPHA = 0.015f // ~115 Hz 1-pole at 48 kHz
        private const val GAIN_EPSILON = 1e-4f
        private const val MANUAL_SMOOTH_SAMPLES = 128

        private const val CLICK_PERIOD_SAMPLES = 12_000 // 4 Hz at 48 kHz
        private const val CLICK_BURST_SAMPLES = 144     // 3 ms click burst
        private const val CLICK_FADE_SAMPLES = 24

        private val HORIZONTAL_SPEAKERS: List<Speaker71> = Speaker71.DIRECTIONAL

        fun clampToUnitDisk(x: Float, y: Float): SpatialPoint {
            val sx = if (x.isFinite()) x else 0f
            val sy = if (y.isFinite()) y else 0f
            val r = hypot(sx.toDouble(), sy.toDouble()).toFloat()
            return if (r > 1f) {
                SpatialPoint(x = sx / r, y = sy / r, active = true)
            } else {
                SpatialPoint(x = sx, y = sy, active = true)
            }
        }

        fun evaluateTrajectoryPoint(
            trajectory: ObjectTrajectory,
            phase: Double,
            manualPoint: SpatialPoint,
        ): SpatialPoint = when (trajectory) {
            ObjectTrajectory.MANUAL_DRAG -> manualPoint
            else -> SpatialPoint(
                x = evaluateTrajectoryX(trajectory, phase),
                y = evaluateTrajectoryY(trajectory, phase),
                active = true,
            )
        }

        private fun evaluateTrajectoryX(trajectory: ObjectTrajectory, phase: Double): Float {
            val theta = 2.0 * PI * phase
            return when (trajectory) {
                ObjectTrajectory.ORBIT_360 -> (0.95 * sin(theta)).toFloat()
                ObjectTrajectory.FIGURE_8 -> (0.90 * sin(2.0 * theta)).toFloat()
                ObjectTrajectory.FRONT_TO_BACK -> 0f
                ObjectTrajectory.DIAGONAL_SWEEP -> evaluateDiagonalX(phase)
                ObjectTrajectory.MANUAL_DRAG -> 0f
            }
        }

        private fun evaluateTrajectoryY(trajectory: ObjectTrajectory, phase: Double): Float {
            val theta = 2.0 * PI * phase
            return when (trajectory) {
                ObjectTrajectory.ORBIT_360 -> (0.95 * cos(theta)).toFloat()
                ObjectTrajectory.FIGURE_8 -> (0.90 * cos(theta)).toFloat()
                ObjectTrajectory.FRONT_TO_BACK -> cos(theta).toFloat()
                ObjectTrajectory.DIAGONAL_SWEEP -> evaluateDiagonalY(phase)
                ObjectTrajectory.MANUAL_DRAG -> 1f
            }
        }

        private fun evaluateDiagonalX(phase: Double): Float = when {
            phase < 0.35 -> {
                val s = smoothstep01(phase / 0.35)
                (-0.65 + (0.71 - (-0.65)) * s).toFloat()
            }
            phase < 0.50 -> {
                val s = smoothstep01((phase - 0.35) / 0.15)
                (0.71 + (0.65 - 0.71) * s).toFloat()
            }
            phase < 0.85 -> {
                val s = smoothstep01((phase - 0.50) / 0.35)
                (0.65 + (-0.71 - 0.65) * s).toFloat()
            }
            else -> {
                val s = smoothstep01((phase - 0.85) / 0.15)
                (-0.71 + (-0.65 - (-0.71)) * s).toFloat()
            }
        }

        private fun evaluateDiagonalY(phase: Double): Float = when {
            phase < 0.35 -> {
                val s = smoothstep01(phase / 0.35)
                (0.76 + (-0.71 - 0.76) * s).toFloat()
            }
            phase < 0.50 -> {
                val s = smoothstep01((phase - 0.35) / 0.15)
                (-0.71 + (0.76 - (-0.71)) * s).toFloat()
            }
            phase < 0.85 -> {
                val s = smoothstep01((phase - 0.50) / 0.35)
                (0.76 + (-0.71 - 0.76) * s).toFloat()
            }
            else -> {
                val s = smoothstep01((phase - 0.85) / 0.15)
                (-0.71 + (0.76 - (-0.71)) * s).toFloat()
            }
        }

        private fun smoothstep01(u: Double): Double {
            val t = u.coerceIn(0.0, 1.0)
            return t * t * (3.0 - 2.0 * t)
        }

        /**
         * Computes constant-power 7-speaker directional gains (`sum(gains[DIRECTIONAL]^2) == 1.0f`)
         * plus subtle LFE warmth for interior coordinates (`r < 0.45f`).
         * Returns the resolved azimuth in degrees for continuity across `(0, 0)`.
         */
        internal fun computeSpatialGains(
            x: Float,
            y: Float,
            lastAzimuthDeg: Float,
            ringGainsScratch: FloatArray,
            gainsOut: FloatArray,
        ): Float {
            gainsOut.fill(0f)
            val sx = if (x.isFinite()) x else 0f
            val sy = if (y.isFinite()) y else 0f
            val rawR = hypot(sx.toDouble(), sy.toDouble()).toFloat()
            val r = rawR.coerceIn(0f, 1f)

            val azimuthDeg = if (rawR > 1e-4f) {
                Math.toDegrees(atan2(sx.toDouble(), sy.toDouble())).toFloat()
            } else {
                lastAzimuthDeg
            }

            Synthetic71TestSource.computeVbapGains(azimuthDeg, ringGainsScratch)

            if (r >= INTERIOR_RADIUS) {
                for (i in HORIZONTAL_SPEAKERS.indices) {
                    val idx = HORIZONTAL_SPEAKERS[i].channelIndex
                    gainsOut[idx] = ringGainsScratch[idx]
                }
                gainsOut[Speaker71.LFE.channelIndex] = 0f
                return azimuthDeg
            }

            val t = (r / INTERIOR_RADIUS).coerceIn(0f, 1f)
            val ringBlend = t * t * (3f - 2f * t)
            var energySum = 0f
            for (i in HORIZONTAL_SPEAKERS.indices) {
                val idx = HORIZONTAL_SPEAKERS[i].channelIndex
                val blended = ringBlend * ringGainsScratch[idx] + (1f - ringBlend) * INTERIOR_UNIFORM_GAIN
                gainsOut[idx] = blended
                energySum += blended * blended
            }
            val invNorm = 1f / sqrt(energySum.coerceAtLeast(1e-12f))
            for (i in HORIZONTAL_SPEAKERS.indices) {
                val idx = HORIZONTAL_SPEAKERS[i].channelIndex
                gainsOut[idx] *= invNorm
            }
            gainsOut[Speaker71.LFE.channelIndex] = LFE_CENTER_WARMTH_GAIN * (1f - ringBlend)
            return azimuthDeg
        }
    }
}
