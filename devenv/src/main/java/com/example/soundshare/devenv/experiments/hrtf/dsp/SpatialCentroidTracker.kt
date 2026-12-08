package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-allocation real-time 8-channel post-mixer RMS meter and 2D energy-vector
 * acoustic centroid tracker.
 *
 * Coordinate frame:
 * - `x = +1` is Right (`+90°`), `x = -1` is Left (`-90°`)
 * - `y = +1` is Front (`0°`), `y = -1` is Back (`±180°`)
 */
class SpatialCentroidTracker(
    private val sampleRate: Int = 48_000,
    private val smoothingTimeSec: Float = DEFAULT_SMOOTHING_TIME_SEC,
) {
    /** Pre-allocated 8-channel post-mixer RMS levels in dBFS (clamped >= -96 dBFS). */
    val channelRmsDb: FloatArray = FloatArray(CHANNEL_COUNT) { MIN_DB }

    private val channelMeanSq: DoubleArray = DoubleArray(CHANNEL_COUNT)

    var currentPoint: SpatialPoint = SpatialPoint(0f, 0f, active = false)
        private set

    private var smoothedX: Float = 0f
    private var smoothedY: Float = 0f
    private var hasActiveHistory: Boolean = false

    /**
     * Analyzes [frameCount] samples across up to 8 planar [channels] (indexed by
     * [Speaker71.channelIndex]), updates [channelRmsDb] in place, and returns the
     * smoothed [SpatialPoint] centroid. Performs zero array allocations.
     */
    fun analyze(
        channels: Array<FloatArray>,
        frameCount: Int,
        activeChannelCount: Int = CHANNEL_COUNT,
    ): SpatialPoint {
        val chLimit = min(activeChannelCount, min(CHANNEL_COUNT, channels.size)).coerceAtLeast(0)

        for (ch in 0 until CHANNEL_COUNT) {
            if (ch < chLimit && frameCount > 0) {
                val buf = channels[ch]
                val n = min(frameCount, buf.size)
                if (n > 0) {
                    var sumSq = 0.0
                    for (i in 0 until n) {
                        val s = buf[i].toDouble()
                        sumSq += s * s
                    }
                    val meanSq = sumSq / n.toDouble()
                    channelMeanSq[ch] = meanSq
                    channelRmsDb[ch] = if (meanSq <= MIN_MEAN_SQ) {
                        MIN_DB
                    } else {
                        (10.0 * log10(meanSq)).toFloat().coerceAtLeast(MIN_DB)
                    }
                } else {
                    channelMeanSq[ch] = 0.0
                    channelRmsDb[ch] = MIN_DB
                }
            } else {
                channelMeanSq[ch] = 0.0
                channelRmsDb[ch] = MIN_DB
            }
        }

        var totalEnergy = 0.0
        var weightedX = 0.0
        var weightedY = 0.0
        for (d in 0 until DIRECTIONAL_COUNT) {
            val ch = DIRECTIONAL_INDICES[d]
            val energy = channelMeanSq[ch]
            totalEnergy += energy
            weightedX += energy * DIR_X[d]
            weightedY += energy * DIR_Y[d]
        }

        val totalDirectionalRms = sqrt(totalEnergy).toFloat()
        if (totalDirectionalRms >= ACTIVE_RMS_THRESHOLD && totalEnergy > 0.0) {
            val rawX = (weightedX / totalEnergy).toFloat().coerceIn(-1f, 1f)
            val rawY = (weightedY / totalEnergy).toFloat().coerceIn(-1f, 1f)
            if (!hasActiveHistory) {
                smoothedX = rawX
                smoothedY = rawY
                hasActiveHistory = true
            } else {
                val alpha = smoothingAlpha(frameCount)
                smoothedX += alpha * (rawX - smoothedX)
                smoothedY += alpha * (rawY - smoothedY)
            }
            currentPoint = SpatialPoint(x = smoothedX, y = smoothedY, active = true)
        } else {
            val decay = 1f - smoothingAlpha(frameCount)
            smoothedX *= decay
            smoothedY *= decay
            hasActiveHistory = false
            currentPoint = SpatialPoint(x = smoothedX, y = smoothedY, active = false)
        }

        return currentPoint
    }

    fun reset() {
        channelRmsDb.fill(MIN_DB)
        channelMeanSq.fill(0.0)
        smoothedX = 0f
        smoothedY = 0f
        hasActiveHistory = false
        currentPoint = SpatialPoint(0f, 0f, active = false)
    }

    private fun smoothingAlpha(frameCount: Int): Float {
        if (frameCount <= 0 || sampleRate <= 0 || smoothingTimeSec <= 0f) return 1f
        val dt = frameCount.toDouble() / sampleRate.toDouble()
        return (1.0 - exp(-dt / smoothingTimeSec.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_DB = -96f
        private const val CHANNEL_COUNT = 8
        private const val DIRECTIONAL_COUNT = 7
        private const val DEFAULT_SMOOTHING_TIME_SEC = 0.020f
        private val MIN_MEAN_SQ = 10.0.pow(MIN_DB / 10.0)
        private val ACTIVE_RMS_THRESHOLD = 10f.pow(-55f / 20f)

        private val DIRECTIONAL_INDICES = IntArray(DIRECTIONAL_COUNT) { idx ->
            Speaker71.DIRECTIONAL[idx].channelIndex
        }

        private val DIR_X = FloatArray(DIRECTIONAL_COUNT) { idx ->
            val rad = Math.toRadians(Speaker71.DIRECTIONAL[idx].azimuthDeg.toDouble())
            sin(rad).toFloat()
        }

        private val DIR_Y = FloatArray(DIRECTIONAL_COUNT) { idx ->
            val rad = Math.toRadians(Speaker71.DIRECTIONAL[idx].azimuthDeg.toDouble())
            cos(rad).toFloat()
        }
    }
}
