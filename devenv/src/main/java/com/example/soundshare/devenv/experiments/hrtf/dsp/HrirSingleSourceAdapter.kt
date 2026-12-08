package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrtfRenderer
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Adapts [Binaural71Engine] behind the legacy single-source [HrtfRenderer] interface.
 *
 * Maps `(azimuthDeg, elevationDeg)` using 2D Vector Base Amplitude Panning (VBAP) across the
 * 7 horizontal 7.1 speakers (`FC, FR, SR, BR, BL, SL, FL`), and bridges arbitrary chunk sizes
 * into the engine's fixed 256-sample UPOLA blocks via a zero-allocation ring buffer
 * (fixed 256-sample / 5.33 ms lookahead latency for seamless streaming across any chunk size).
 */
class HrirSingleSourceAdapter(
    initialPack: HrirPack? = null,
    override val sampleRate: Int = 48_000,
) : HrtfRenderer {

    private val engine = Binaural71Engine(
        sampleRate = sampleRate,
        blockSize = PartitionedConvolver.DEFAULT_BLOCK_SIZE,
    )
    private val blockSize = engine.blockSize

    private val engineInputs = Array(8) { FloatArray(blockSize) }
    private val blockOutLeft = FloatArray(blockSize)
    private val blockOutRight = FloatArray(blockSize)

    // Pre-allocated input accumulator and stereo output FIFO (capacity = 2 * blockSize)
    private val inAccumulator = FloatArray(blockSize)
    private var inCount = 0

    private val fifoCapacity = blockSize * 4
    private val outFifoLeft = FloatArray(fifoCapacity)
    private val outFifoRight = FloatArray(fifoCapacity)
    private var fifoRead = 0
    private var fifoWrite = 0
    private var fifoCount = 0

    private val speakerGains = FloatArray(8)

    init {
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
            ),
        )
        if (initialPack != null) {
            engine.setPack(initialPack)
        }
        seedOutputLatency()
    }

    fun setPack(pack: HrirPack) {
        engine.setPack(pack)
    }

    override fun render(
        mono: FloatArray,
        azimuthDeg: Float,
        elevationDeg: Float,
        outLeft: FloatArray,
        outRight: FloatArray,
    ) {
        require(outLeft.size >= mono.size && outRight.size >= mono.size) {
            "Output buffers too short for mono length=${mono.size}"
        }
        if (mono.isEmpty()) return

        computeVbapGains(azimuthDeg, elevationDeg, speakerGains)

        var srcPos = 0
        var dstPos = 0
        val total = mono.size

        while (dstPos < total) {
            // Feed input accumulator while there are input samples and FIFO has room for a block
            while (srcPos < total && fifoCount + blockSize <= fifoCapacity) {
                val space = blockSize - inCount
                val take = min(space, total - srcPos)
                mono.copyInto(inAccumulator, inCount, srcPos, srcPos + take)
                inCount += take
                srcPos += take

                if (inCount == blockSize) {
                    processAccumulatedBlock()
                    inCount = 0
                }
            }

            // Drain available samples from output FIFO
            val toDrain = min(fifoCount, total - dstPos)
            if (toDrain > 0) {
                for (i in 0 until toDrain) {
                    outLeft[dstPos + i] = outFifoLeft[fifoRead]
                    outRight[dstPos + i] = outFifoRight[fifoRead]
                    fifoRead = if (fifoRead + 1 >= fifoCapacity) 0 else fifoRead + 1
                }
                fifoCount -= toDrain
                dstPos += toDrain
            } else {
                // Safety fallback if mono chunk exceeds normal capacity
                outLeft[dstPos] = 0f
                outRight[dstPos] = 0f
                dstPos++
            }
        }
    }

    override fun reset() {
        engine.reset()
        inAccumulator.fill(0f)
        inCount = 0
        fifoRead = 0
        fifoWrite = 0
        fifoCount = 0
        seedOutputLatency()
    }

    private fun seedOutputLatency() {
        outFifoLeft.fill(0f)
        outFifoRight.fill(0f)
        fifoRead = 0
        fifoWrite = blockSize
        fifoCount = blockSize
    }

    private fun processAccumulatedBlock() {
        var mask = 0
        for (sp in Speaker71.DIRECTIONAL) {
            val ch = sp.channelIndex
            val g = speakerGains[ch]
            val dst = engineInputs[ch]
            if (g > 1e-6f) {
                mask = mask or sp.maskBit
                for (i in 0 until blockSize) {
                    dst[i] = inAccumulator[i] * g
                }
            } else {
                dst.fill(0f)
            }
        }
        engineInputs[Speaker71.LFE.channelIndex].fill(0f)

        engine.processBlock(
            inputs = engineInputs,
            inputChannels = 8,
            outLeft = blockOutLeft,
            outRight = blockOutRight,
            frameCount = blockSize,
            activeSpeakerMask = mask,
        )

        for (i in 0 until blockSize) {
            outFifoLeft[fifoWrite] = blockOutLeft[i]
            outFifoRight[fifoWrite] = blockOutRight[i]
            fifoWrite = if (fifoWrite + 1 >= fifoCapacity) 0 else fifoWrite + 1
        }
        fifoCount += blockSize
    }

    companion object {
        // Horizontal 7.1 speaker angles in [0, 360) clockwise from front
        private val RING_SPEAKERS = arrayOf(
            Speaker71.FC, // 0°
            Speaker71.FR, // 30°
            Speaker71.SR, // 90°
            Speaker71.BR, // 135°
            Speaker71.BL, // 225°
            Speaker71.SL, // 270°
            Speaker71.FL, // 330°
        )
        private val RING_ANGLES = floatArrayOf(0f, 30f, 90f, 135f, 225f, 270f, 330f)

        /**
         * Populates [gains] (length 8, indexed by [Speaker71.channelIndex]) using 2D constant-power
         * VBAP across the 7 horizontal speakers. At high elevation, lateral spread smoothly narrows
         * slightly toward [Speaker71.FC] while preserving constant total energy.
         */
        internal fun computeVbapGains(
            azimuthDeg: Float,
            elevationDeg: Float,
            gains: FloatArray,
        ) {
            gains.fill(0f)

            // Elevation cosine compression on lateral offset: 0° -> full azimuth, ±90° -> overhead/center
            val elRad = (elevationDeg.coerceIn(-90f, 90f) * PI / 180.0)
            val cosEl = cos(elRad).toFloat().coerceIn(0f, 1f)
            val signedAz = normalizeSignedDeg(azimuthDeg)
            val effectiveSignedAz = signedAz * cosEl
            val az = ((effectiveSignedAz % 360f) + 360f) % 360f

            var seg = RING_ANGLES.size - 1
            for (i in 0 until RING_ANGLES.size - 1) {
                if (az >= RING_ANGLES[i] && az < RING_ANGLES[i + 1]) {
                    seg = i
                    break
                }
            }

            val nextSeg = (seg + 1) % RING_ANGLES.size
            val a0 = RING_ANGLES[seg]
            val a1 = if (nextSeg == 0) 360f else RING_ANGLES[nextSeg]

            val g0Raw = sin((a1 - az) * PI / 180.0).toFloat().coerceAtLeast(0f)
            val g1Raw = sin((az - a0) * PI / 180.0).toFloat().coerceAtLeast(0f)
            val norm = hypot(g0Raw.toDouble(), g1Raw.toDouble()).toFloat()

            if (norm <= 1e-6f) {
                gains[RING_SPEAKERS[seg].channelIndex] = 1f
            } else {
                gains[RING_SPEAKERS[seg].channelIndex] = g0Raw / norm
                gains[RING_SPEAKERS[nextSeg].channelIndex] = g1Raw / norm
            }
        }

        private fun normalizeSignedDeg(deg: Float): Float {
            var d = ((deg + 180f) % 360f + 360f) % 360f - 180f
            if (abs(d + 180f) < 1e-4f && deg > 0f) d = 180f
            return d
        }
    }
}
