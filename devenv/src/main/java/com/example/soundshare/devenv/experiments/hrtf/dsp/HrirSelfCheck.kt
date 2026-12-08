package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckReport
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckRunner
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Fast offline diagnostic verification helper for any [HrirPack] (bundled or user-imported).
 *
 * Runs deterministic broadband noise bursts through a temporary [Binaural71Engine] on
 * `FL`, `FR`, `FC`, and `BL`, verifying:
 * - `FL` skews Left (`flLeftIldDb > 0.5 dB`)
 * - `FR` skews Right (`frRightIldDb > 0.5 dB`, catches swapped HeSuVi right-side channels)
 * - `FL` produces measurable Right-ear crossfeed (`crossfeedPresent`)
 * - `FL` and `BL` produce distinct binaural responses (`frontRearDistinct`)
 * - `FC` stays balanced between ears (`centerDiffDb <= 2.5 dB`)
 */
class HrirSelfCheck : HrirSelfCheckRunner {

    override fun run(pack: HrirPack): HrirSelfCheckReport {
        val sampleRate = pack.sampleRate.takeIf { it > 0 } ?: 48_000
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = BLOCK_SIZE)
        engine.setPack(pack)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
            ),
        )

        val tailBlocks = ((pack.impulseLength + BLOCK_SIZE - 1) / BLOCK_SIZE).coerceIn(1, 8)
        val totalBlocks = BURST_BLOCKS + tailBlocks
        val totalSamples = totalBlocks * BLOCK_SIZE
        val burst = generateBroadbandBurst(BURST_BLOCKS * BLOCK_SIZE)

        val flOut = renderSpeaker(engine, Speaker71.FL, burst, totalBlocks)
        val frOut = renderSpeaker(engine, Speaker71.FR, burst, totalBlocks)
        val fcOut = renderSpeaker(engine, Speaker71.FC, burst, totalBlocks)
        val blOut = renderSpeaker(engine, Speaker71.BL, burst, totalBlocks)

        val flLeftRms = rms(flOut.left, totalSamples)
        val flRightRms = rms(flOut.right, totalSamples)
        val flLeftIldDb = linearToDb(flLeftRms) - linearToDb(flRightRms)

        val frLeftRms = rms(frOut.left, totalSamples)
        val frRightRms = rms(frOut.right, totalSamples)
        val frRightIldDb = linearToDb(frRightRms) - linearToDb(frLeftRms)

        val fcLeftRms = rms(fcOut.left, totalSamples)
        val fcRightRms = rms(fcOut.right, totalSamples)
        val centerDiffDb = abs(linearToDb(fcLeftRms) - linearToDb(fcRightRms))

        val crossfeedPresent = flRightRms > 1e-5f
        val frontRearDistinct = computeNormalizedDelta(flOut, blOut, totalSamples) > FRONT_REAR_DELTA_THRESHOLD

        val flOk = flLeftIldDb > MIN_LATERAL_ILD_DB
        val frOk = frRightIldDb > MIN_LATERAL_ILD_DB
        val centerOk = centerDiffDb <= MAX_CENTER_DIFF_DB
        val passed = flOk && frOk && crossfeedPresent && frontRearDistinct && centerOk

        val summary = buildString {
            append("FL->L ").append(if (flOk) "✓" else "✗")
            append(" | FR->R ").append(if (frOk) "✓" else "✗")
            append(" | Crossfeed ").append(if (crossfeedPresent) "✓" else "✗")
            append(" | Front≠Rear ").append(if (frontRearDistinct) "✓" else "✗")
            append(" | Center ").append(if (centerOk) "✓" else "✗")
        }

        return HrirSelfCheckReport(
            passed = passed,
            flLeftIldDb = flLeftIldDb,
            frRightIldDb = frRightIldDb,
            centerDiffDb = centerDiffDb,
            crossfeedPresent = crossfeedPresent,
            frontRearDistinct = frontRearDistinct,
            summary = summary,
        )
    }

    private class EarCapture(val left: FloatArray, val right: FloatArray)

    private fun renderSpeaker(
        engine: Binaural71Engine,
        speaker: Speaker71,
        burst: FloatArray,
        totalBlocks: Int,
    ): EarCapture {
        engine.reset()
        val totalSamples = totalBlocks * BLOCK_SIZE
        val outLeft = FloatArray(totalSamples)
        val outRight = FloatArray(totalSamples)
        val inputs = Array(8) { FloatArray(BLOCK_SIZE) }
        val blockL = FloatArray(BLOCK_SIZE)
        val blockR = FloatArray(BLOCK_SIZE)

        val targetCh = inputs[speaker.channelIndex]
        for (b in 0 until totalBlocks) {
            val offset = b * BLOCK_SIZE
            if (offset < burst.size) {
                val copyLen = minOf(BLOCK_SIZE, burst.size - offset)
                burst.copyInto(targetCh, 0, offset, offset + copyLen)
                if (copyLen < BLOCK_SIZE) targetCh.fill(0f, copyLen, BLOCK_SIZE)
            } else {
                targetCh.fill(0f)
            }

            engine.processBlock(
                inputs = inputs,
                inputChannels = 8,
                outLeft = blockL,
                outRight = blockR,
                frameCount = BLOCK_SIZE,
                activeSpeakerMask = speaker.maskBit,
            )
            blockL.copyInto(outLeft, offset)
            blockR.copyInto(outRight, offset)
        }
        return EarCapture(outLeft, outRight)
    }

    private fun generateBroadbandBurst(length: Int): FloatArray {
        val rng = Random(42)
        // Voss-like pink shaping followed by a ~120 Hz 1st-order DC/sub-bass high-pass filter
        // so low-frequency DC drift never masks acoustic head-shadowing ILD cues.
        var b0 = 0f
        var b1 = 0f
        var b2 = 0f
        var hpPrevX = 0f
        var hpPrevY = 0f
        val hpAlpha = 0.984f
        return FloatArray(length) {
            val white = rng.nextFloat() * 2f - 1f
            b0 = 0.997f * b0 + white * 0.099f
            b1 = 0.985f * b1 + white * 0.20f
            b2 = 0.950f * b2 + white * 0.30f
            val pink = (b0 + b1 + b2 + white * 0.45f) * 0.12f
            val hp = (pink - hpPrevX) + hpAlpha * hpPrevY
            hpPrevX = pink
            hpPrevY = hp
            hp
        }
    }

    private fun computeNormalizedDelta(
        a: EarCapture,
        b: EarCapture,
        length: Int,
    ): Float {
        val rmsA = max(1e-9f, sqrt(0.5f * (meanSq(a.left, length) + meanSq(a.right, length))))
        val rmsB = max(1e-9f, sqrt(0.5f * (meanSq(b.left, length) + meanSq(b.right, length))))
        val invA = 1f / rmsA
        val invB = 1f / rmsB

        var diffSq = 0.0
        for (i in 0 until length) {
            val dl = a.left[i] * invA - b.left[i] * invB
            val dr = a.right[i] * invA - b.right[i] * invB
            diffSq += dl.toDouble() * dl.toDouble() + dr.toDouble() * dr.toDouble()
        }
        return sqrt(diffSq / (2.0 * length)).toFloat()
    }

    private fun meanSq(data: FloatArray, length: Int): Float {
        var sum = 0.0
        for (i in 0 until length) {
            val v = data[i].toDouble()
            sum += v * v
        }
        return (sum / max(1, length)).toFloat()
    }

    private fun rms(data: FloatArray, length: Int): Float = sqrt(meanSq(data, length))

    private fun linearToDb(value: Float): Float {
        if (value <= 1e-7f) return -140f
        return (20.0 * log10(value.toDouble())).toFloat()
    }

    companion object {
        private const val BLOCK_SIZE = 256
        private const val BURST_BLOCKS = 4
        private const val MIN_LATERAL_ILD_DB = 0.5f
        private const val MAX_CENTER_DIFF_DB = 2.5f
        private const val FRONT_REAR_DELTA_THRESHOLD = 0.05f
    }
}
