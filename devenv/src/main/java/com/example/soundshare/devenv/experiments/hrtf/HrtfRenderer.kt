package com.example.soundshare.devenv.experiments.hrtf

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * Renders a mono source at a direction to two ears (binaural, for headphones). Stateful:
 * consecutive [render] calls continue one signal, so filters and delay lines carry over.
 *
 * Swap [SimpleBinauralRenderer] for a real HRTF (e.g. measured HRIR convolution from a SOFA
 * file) by implementing this interface; [HrtfSandbox] only talks to it.
 */
interface HrtfRenderer {
    val sampleRate: Int

    /**
     * Renders [mono] into [outLeft] / [outRight] (same length as [mono]).
     * @param azimuthDeg -180..180, 0 = front, +90 = right, -90 = left.
     * @param elevationDeg -90..90, 0 = ear level.
     */
    fun render(
        mono: FloatArray,
        azimuthDeg: Float,
        elevationDeg: Float,
        outLeft: FloatArray,
        outRight: FloatArray,
    )

    /** Clears any state (call between unrelated signals). */
    fun reset()
}

/**
 * A placeholder spherical-head model, not a measured HRTF: interaural time difference
 * (Woodworth) as a fractional delay on the far ear, and a level difference up to [maxIldDb].
 * Front/back and elevation are only ambiguous lateral cues here; a real HRTF fixes that.
 */
class SimpleBinauralRenderer(
    override val sampleRate: Int = 48_000,
    private val maxIldDb: Float = 10f,
) : HrtfRenderer {
    private val maxDelay = ceil(MAX_ITD_S * sampleRate).toInt() + 2
    /** The last [maxDelay] input samples of earlier blocks (oldest first). */
    private val history = FloatArray(maxDelay)

    override fun render(
        mono: FloatArray,
        azimuthDeg: Float,
        elevationDeg: Float,
        outLeft: FloatArray,
        outRight: FloatArray,
    ) {
        require(outLeft.size >= mono.size && outRight.size >= mono.size) { "output too short" }
        val az = azimuthDeg * PI / 180.0
        val el = elevationDeg.coerceIn(-90f, 90f) * PI / 180.0
        // How far to the side the source is: -1 (left) .. +1 (right).
        val lateral = (sin(az) * cos(el)).coerceIn(-1.0, 1.0)
        val lat = abs(lateral)
        val itdS = HEAD_RADIUS_M / SPEED_OF_SOUND_MS * (asin(lat) + lat)
        val delay = (itdS * sampleRate).coerceIn(0.0, (maxDelay - 1).toDouble())
        val farGain = 10.0.pow(-(maxIldDb * lat) / 20.0).toFloat()
        val rightIsNear = lateral >= 0

        for (i in mono.indices) {
            val near = mono[i]
            val far = sampleAt(mono, i - delay) * farGain
            if (rightIsNear) {
                outRight[i] = near
                outLeft[i] = far
            } else {
                outLeft[i] = near
                outRight[i] = far
            }
        }
        // Keep the newest maxDelay input samples for the next block.
        if (mono.size >= maxDelay) {
            mono.copyInto(history, 0, mono.size - maxDelay, mono.size)
        } else {
            history.copyInto(history, 0, mono.size, maxDelay)
            mono.copyInto(history, maxDelay - mono.size)
        }
    }

    /** Input at fractional index [pos] (may reach back into [history]), linear interpolation. */
    private fun sampleAt(mono: FloatArray, pos: Double): Float {
        val i0 = floor(pos).toInt()
        val frac = (pos - i0).toFloat()
        return at(mono, i0) * (1f - frac) + at(mono, i0 + 1) * frac
    }

    private fun at(mono: FloatArray, i: Int): Float = when {
        i >= 0 -> mono.getOrElse(i) { 0f }
        else -> history.getOrElse(maxDelay + i) { 0f }
    }

    override fun reset() {
        history.fill(0f)
    }

    companion object {
        const val HEAD_RADIUS_M = 0.0875
        const val SPEED_OF_SOUND_MS = 343.0
        /** Woodworth ITD at 90°, about 0.66 ms. */
        val MAX_ITD_S = HEAD_RADIUS_M / SPEED_OF_SOUND_MS * (PI / 2 + 1)
    }
}
