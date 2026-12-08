package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.AcousticRoomSnapshot
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.BinauralProcessor
import com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry
import com.example.soundshare.devenv.experiments.hrtf.ChannelMixerState
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time 7.1-to-binaural DSP engine implementing [BinauralProcessor].
 *
 * Features:
 * - UPOLA 7.1 binaural convolution ([PartitionedConvolver], 256-sample block / 512-point FFT)
 * - 140 Hz LR4 LFE low-pass filter ([LfeLowPassFilter]) summed equally to L/R
 * - Stereo-to-7.1 upmixer ([StereoUpmixer]) with unity directional energy preservation
 * - Zipper-free 15 ms per-channel gain smoothing (mute/solo/trim)
 * - Real-time 8-channel post-mixer RMS metering & 2D centroid tracking ([SpatialCentroidTracker])
 * - Dual-convolver 30 ms equal-power crossfade on pack or mode transitions
 * - -1.0 dBFS soft-knee ceiling limiter ([SoftLimiter])
 * - Zero heap allocations inside [processBlock]
 */
class Binaural71Engine(
    override val sampleRate: Int = 48_000,
    override val blockSize: Int = PartitionedConvolver.DEFAULT_BLOCK_SIZE,
) : BinauralProcessor {

    private val lock = Any()
    private val packPrepLock = Any()

    private val convolverA = PartitionedConvolver(blockSize = blockSize)
    private val convolverB = PartitionedConvolver(blockSize = blockSize)
    @Volatile
    private var loadingConvolver: PartitionedConvolver? = null
    private var activeConvolver: PartitionedConvolver = convolverA
    private var prevConvolver: PartitionedConvolver = convolverA
    private var packA: HrirPack? = null
    private var packB: HrirPack? = null
    private var currentPack: HrirPack? = null

    private val lfeFilter = LfeLowPassFilter(sampleRate = sampleRate, cutoffHz = 140.0)
    private val stereoUpmixer = StereoUpmixer(sampleRate = sampleRate)
    private val softLimiter = SoftLimiter(sampleRate = sampleRate)
    private val centroidTracker = SpatialCentroidTracker(sampleRate = sampleRate)
    private val multiBandObjectTracker = MultiBandObjectTracker(
        sampleRate = sampleRate,
        blockSize = blockSize,
    )

    private var currentParams = BinauralParams()
    private var currentMode = currentParams.mode
    private var prevMode = currentParams.mode

    private val crossfadeTotalSamples: Int = ((sampleRate * 30L) / 1000L).toInt().coerceAtLeast(1)
    private var crossfadeSamplesRemaining: Int = 0

    // Precomputed linear parameters updated in setParams()
    private var headroomLinear: Float = dbToLinear(currentParams.headroomDb)
    private var lfeLinear: Float = dbToLinear(currentParams.lfeGainDb)
    private val currentLinearGains = FloatArray(8) { 1f }
    private val targetLinearGains = FloatArray(8) { 1f }
    private val rampStepPerSample = FloatArray(8)
    private val rampSamplesRemaining = IntArray(8)
    private val gainRampSamples: Int = ((sampleRate * 15L) / 1000L).toInt().coerceAtLeast(1)
    private var hasProcessedBlock: Boolean = false
    private var unmutedMask: Int = ALL_SPEAKERS_MASK

    // Pre-allocated scratch buffers (never allocated in processBlock)
    private val gainCurve = Array(8) { FloatArray(blockSize) }
    private val smoothedInputs = Array(8) { FloatArray(blockSize) }
    private val upmixSmoothed = Array(8) { FloatArray(blockSize) }
    private val lfeScratch = FloatArray(blockSize)
    private val downmixLeft = FloatArray(blockSize)
    private val downmixRight = FloatArray(blockSize)
    private val silentBlock = FloatArray(blockSize)
    private val virtualInputs = Array(8) { silentBlock }
    private val upmixBuffers = Array(8) { FloatArray(blockSize) }
    private val fadeOldLeft = FloatArray(blockSize)
    private val fadeOldRight = FloatArray(blockSize)

    private val blockBudgetMicros: Long = (blockSize * 1_000_000L) / sampleRate

    init {
        refreshSpeakerGains(currentParams, snapCurrentGains = true)
    }

    override fun setPack(pack: HrirPack) {
        synchronized(packPrepLock) {
            val isFirstPack: Boolean
            val standby: PartitionedConvolver
            synchronized(lock) {
                isFirstPack = currentPack == null
                if (isFirstPack) {
                    convolverA.loadPack(pack)
                    convolverB.copyFiltersFrom(convolverA)
                    packA = pack
                    packB = pack
                    currentPack = pack
                    activeConvolver = convolverA
                    prevConvolver = convolverA
                    crossfadeSamplesRemaining = 0
                    return
                }
                // Snap any in-progress fade so standby is unused by processBlock()
                crossfadeSamplesRemaining = 0
                standby = if (activeConvolver === convolverA) convolverB else convolverA
            }

            // Heavy FFT filter partitioning runs outside the audio lock
            loadingConvolver = standby
            try {
                standby.loadPack(pack)
            } finally {
                loadingConvolver = null
            }

            synchronized(lock) {
                if (standby === convolverA) packA = pack else packB = pack
                prevConvolver = activeConvolver
                activeConvolver = standby
                prevMode = currentMode
                currentPack = pack
                crossfadeSamplesRemaining = crossfadeTotalSamples
            }
        }
    }

    override fun setParams(params: BinauralParams) {
        synchronized(lock) {
            val modeChanged = params.mode != currentMode
            val oldMode = currentMode
            currentParams = params
            headroomLinear = dbToLinear(params.headroomDb)
            lfeLinear = dbToLinear(params.lfeGainDb)
            refreshSpeakerGains(params, snapCurrentGains = !hasProcessedBlock)

            if (modeChanged) {
                val oldUsesConvolver = oldMode != SpatialMode.BYPASS
                val newUsesConvolver = params.mode != SpatialMode.BYPASS

                if (oldUsesConvolver && newUsesConvolver && currentPack != null) {
                    val standby = if (activeConvolver === convolverA) convolverB else convolverA
                    val standbyPack = if (standby === convolverA) packA else packB
                    if (standbyPack !== currentPack) {
                        standby.copyFiltersFrom(activeConvolver)
                        if (standby === convolverA) packA = currentPack else packB = currentPack
                    } else {
                        standby.resetState()
                    }
                    prevConvolver = activeConvolver
                    activeConvolver = standby
                } else {
                    if (!oldUsesConvolver && newUsesConvolver) {
                        activeConvolver.resetState()
                    }
                    prevConvolver = activeConvolver
                }

                if (params.mode == SpatialMode.UPMIX_71_BINAURAL && oldMode != SpatialMode.UPMIX_71_BINAURAL) {
                    stereoUpmixer.reset()
                }

                prevMode = oldMode
                currentMode = params.mode
                crossfadeSamplesRemaining = crossfadeTotalSamples
            }
        }
    }

    override fun processBlock(
        inputs: Array<FloatArray>,
        inputChannels: Int,
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int,
        activeSpeakerMask: Int,
    ): BinauralTelemetry {
        require(frameCount in 0..blockSize) {
            "frameCount ($frameCount) must be in 0..$blockSize"
        }
        require(outLeft.size >= frameCount && outRight.size >= frameCount) {
            "Output buffers too small for frameCount=$frameCount"
        }

        if (frameCount == 0) {
            return BinauralTelemetry(
                blockBudgetMicros = 0L,
                channelRmsDb = centroidTracker.channelRmsDb,
                trackedObject = centroidTracker.currentPoint,
            )
        }

        val startNs = System.nanoTime()

        synchronized(lock) {
            // For stereo/mono (<= 2), keep exact input count; for multichannel (> 2), inputs uses 8-ch Speaker71 planar indices (SL=6, SR=7).
            val chCount = if (inputChannels <= 2) {
                min(inputChannels, inputs.size).coerceAtLeast(0)
            } else {
                min(8, inputs.size)
            }

            // Advance per-sample 15 ms gain curves once per block (zero allocations)
            advanceGainCurves(frameCount)

            val needUpmix = currentMode == SpatialMode.UPMIX_71_BINAURAL ||
                (crossfadeSamplesRemaining > 0 && prevMode == SpatialMode.UPMIX_71_BINAURAL)
            val needDirect = currentMode != SpatialMode.UPMIX_71_BINAURAL ||
                (crossfadeSamplesRemaining > 0 && prevMode != SpatialMode.UPMIX_71_BINAURAL)

            if (needDirect) {
                prepareSmoothedInputs(inputs, chCount, frameCount)
                val lfeCh = Speaker71.LFE.channelIndex
                if (chCount > lfeCh) {
                    lfeFilter.processBlock(smoothedInputs[lfeCh], lfeScratch, frameCount)
                } else {
                    lfeScratch.fill(0f, 0, frameCount)
                }
            } else {
                lfeScratch.fill(0f, 0, frameCount)
            }

            if (needUpmix) {
                prepareRawStereoInputs(inputs, chCount, frameCount)
                stereoUpmixer.processBlock(downmixLeft, downmixRight, upmixBuffers, frameCount)
                applyGainCurves(upmixBuffers, upmixSmoothed, frameCount)
            }

            if (crossfadeSamplesRemaining > 0) {
                renderMode(
                    mode = prevMode,
                    convolver = prevConvolver,
                    inputChannels = chCount,
                    outL = fadeOldLeft,
                    outR = fadeOldRight,
                    frameCount = frameCount,
                )
                renderMode(
                    mode = currentMode,
                    convolver = activeConvolver,
                    inputChannels = chCount,
                    outL = outLeft,
                    outR = outRight,
                    frameCount = frameCount,
                )

                val total = crossfadeTotalSamples.toFloat()
                var remaining = crossfadeSamplesRemaining
                val halfPi = (PI * 0.5)
                for (i in 0 until frameCount) {
                    if (remaining > 0) {
                        val t = (crossfadeTotalSamples - remaining) / total
                        val angle = t * halfPi
                        val gOld = cos(angle).toFloat()
                        val gNew = sin(angle).toFloat()
                        outLeft[i] = fadeOldLeft[i] * gOld + outLeft[i] * gNew
                        outRight[i] = fadeOldRight[i] * gOld + outRight[i] * gNew
                        remaining--
                    }
                }
                crossfadeSamplesRemaining = remaining
            } else {
                renderMode(
                    mode = currentMode,
                    convolver = activeConvolver,
                    inputChannels = chCount,
                    outL = outLeft,
                    outR = outRight,
                    frameCount = frameCount,
                )
            }

            // Apply headroom trim uniformly across all modes
            val headroom = headroomLinear
            if (headroom != 1f) {
                for (i in 0 until frameCount) {
                    outLeft[i] *= headroom
                    outRight[i] *= headroom
                }
            }

            // -1.0 dBFS soft-knee ceiling limiter
            softLimiter.processBlock(outLeft, outRight, frameCount)

            // Compute telemetry with zero heap allocations
            var peak = 0f
            var sumSqL = 0.0
            var sumSqR = 0.0
            for (i in 0 until frameCount) {
                val l = outLeft[i]
                val r = outRight[i]
                val al = abs(l)
                val ar = abs(r)
                if (al > peak) peak = al
                if (ar > peak) peak = ar
                sumSqL += l.toDouble() * l.toDouble()
                sumSqR += r.toDouble() * r.toDouble()
            }

            val invN = 1.0 / frameCount
            val rmsL = sqrt(sumSqL * invN).toFloat()
            val rmsR = sqrt(sumSqR * invN).toFloat()
            val leftDb = linearToDbFs(rmsL)
            val rightDb = linearToDbFs(rmsR)
            val peakDb = linearToDbFs(peak)

            val analysisChannels = when (currentMode) {
                SpatialMode.UPMIX_71_BINAURAL -> upmixSmoothed
                SpatialMode.VIRTUAL_STEREO -> virtualInputs
                SpatialMode.BYPASS, SpatialMode.NATIVE_71_BINAURAL -> smoothedInputs
            }
            val trackedPoint = centroidTracker.analyze(analysisChannels, frameCount)
            val lfeRmsDb = centroidTracker.channelRmsDb[Speaker71.LFE.channelIndex]
            if (currentMode == SpatialMode.BYPASS) {
                multiBandObjectTracker.analyzeSilence(lfeRmsDb = lfeRmsDb, frameCount = frameCount)
            } else {
                multiBandObjectTracker.analyzeBlock(
                    bandEnergyMatrix = activeConvolver.bandEnergyMatrix,
                    lfeRmsDb = lfeRmsDb,
                    surroundFocus = currentParams.surroundFocus,
                    frameCount = frameCount,
                    fftSize = activeConvolver.fftSize,
                )
            }
            val effectiveMask = resolveActiveSpeakerMask(
                passedMask = activeSpeakerMask,
                analysisChannels = analysisChannels,
                frameCount = frameCount,
            )
            hasProcessedBlock = true

            val elapsedMicros = (System.nanoTime() - startNs) / 1000L
            return BinauralTelemetry(
                blockComputeMicros = elapsedMicros,
                blockBudgetMicros = (frameCount * 1_000_000L) / sampleRate,
                peakDbFs = peakDb,
                leftRmsDb = leftDb,
                rightRmsDb = rightDb,
                ildDb = leftDb - rightDb,
                limiterActive = softLimiter.limiterActive,
                activeSpeakerMask = effectiveMask,
                channelRmsDb = centroidTracker.channelRmsDb,
                trackedObject = trackedPoint,
                roomSnapshot = EMPTY_ROOM_SNAPSHOT,
            )
        }
    }

    /**
     * Captures the latest 5-band [AcousticRoomSnapshot] from [multiBandObjectTracker].
     * Intended to be invoked at telemetry rate (~15 Hz), outside the real-time DSP loop.
     */
    override fun captureRoomSnapshot(): AcousticRoomSnapshot =
        synchronized(lock) {
            multiBandObjectTracker.captureSnapshot()
        }

    override fun reset() = resetState()

    override fun resetState() {
        synchronized(lock) {
            if (loadingConvolver !== convolverA) convolverA.resetState()
            if (loadingConvolver !== convolverB) convolverB.resetState()
            lfeFilter.resetState()
            stereoUpmixer.reset()
            softLimiter.reset()
            centroidTracker.reset()
            multiBandObjectTracker.reset()
            hasProcessedBlock = false
            crossfadeSamplesRemaining = 0
            prevMode = currentMode
            prevConvolver = activeConvolver
            lfeScratch.fill(0f)
            downmixLeft.fill(0f)
            downmixRight.fill(0f)
            fadeOldLeft.fill(0f)
            fadeOldRight.fill(0f)
            for (ch in 0 until 8) {
                currentLinearGains[ch] = targetLinearGains[ch]
                rampStepPerSample[ch] = 0f
                rampSamplesRemaining[ch] = 0
                gainCurve[ch].fill(targetLinearGains[ch])
                smoothedInputs[ch].fill(0f)
                upmixSmoothed[ch].fill(0f)
                upmixBuffers[ch].fill(0f)
            }
            virtualInputs.fill(silentBlock)
        }
    }

    private fun renderMode(
        mode: SpatialMode,
        convolver: PartitionedConvolver,
        inputChannels: Int,
        outL: FloatArray,
        outR: FloatArray,
        frameCount: Int,
    ) {
        when (mode) {
            SpatialMode.BYPASS -> renderBypass(inputChannels, outL, outR, frameCount)
            SpatialMode.VIRTUAL_STEREO -> renderVirtualStereo(convolver, inputChannels, outL, outR, frameCount)
            SpatialMode.UPMIX_71_BINAURAL -> renderUpmix71(convolver, outL, outR, frameCount)
            SpatialMode.NATIVE_71_BINAURAL -> renderNative71(convolver, inputChannels, outL, outR, frameCount)
        }
    }

    private fun renderBypass(
        chCount: Int,
        outL: FloatArray,
        outR: FloatArray,
        frameCount: Int,
    ) {
        if (chCount <= 0) {
            outL.fill(0f, 0, frameCount)
            outR.fill(0f, 0, frameCount)
            return
        }

        if (chCount == 1) {
            val src = smoothedInputs[0]
            src.copyInto(outL, 0, 0, frameCount)
            src.copyInto(outR, 0, 0, frameCount)
            return
        }

        if (chCount == 2) {
            smoothedInputs[0].copyInto(outL, 0, 0, frameCount)
            smoothedInputs[1].copyInto(outR, 0, 0, frameCount)
            return
        }

        // Standard ITU/SMPTE multichannel-to-stereo downmix on smoothed post-mixer channels
        val chFl = smoothedInputs[Speaker71.FL.channelIndex]
        val chFr = smoothedInputs[Speaker71.FR.channelIndex]
        val chFc = smoothedInputs[Speaker71.FC.channelIndex]
        val chSl = smoothedInputs[Speaker71.SL.channelIndex]
        val chSr = smoothedInputs[Speaker71.SR.channelIndex]
        val chBl = smoothedInputs[Speaker71.BL.channelIndex]
        val chBr = smoothedInputs[Speaker71.BR.channelIndex]
        val gLfe = lfeLinear

        for (i in 0 until frameCount) {
            val lfe = lfeScratch[i] * gLfe
            val center = chFc[i] * INV_SQRT2
            outL[i] = chFl[i] + center + (chSl[i] + chBl[i]) * INV_SQRT2 + lfe
            outR[i] = chFr[i] + center + (chSr[i] + chBr[i]) * INV_SQRT2 + lfe
        }
    }

    private fun renderVirtualStereo(
        convolver: PartitionedConvolver,
        inputChannels: Int,
        outL: FloatArray,
        outR: FloatArray,
        frameCount: Int,
    ) {
        if (inputChannels <= 0) {
            virtualInputs.fill(silentBlock)
            outL.fill(0f, 0, frameCount)
            outR.fill(0f, 0, frameCount)
            return
        }

        if (inputChannels <= 2) {
            virtualInputs[Speaker71.FL.channelIndex] = smoothedInputs[0]
            virtualInputs[Speaker71.FR.channelIndex] =
                if (inputChannels >= 2) smoothedInputs[1] else smoothedInputs[0]
        } else {
            downmixSmoothedToStereo(smoothedInputs, frameCount)
            virtualInputs[Speaker71.FL.channelIndex] = downmixLeft
            virtualInputs[Speaker71.FR.channelIndex] = downmixRight
        }
        virtualInputs[Speaker71.FC.channelIndex] = silentBlock
        virtualInputs[Speaker71.LFE.channelIndex] = silentBlock
        virtualInputs[Speaker71.BL.channelIndex] = silentBlock
        virtualInputs[Speaker71.BR.channelIndex] = silentBlock
        virtualInputs[Speaker71.SL.channelIndex] = silentBlock
        virtualInputs[Speaker71.SR.channelIndex] = silentBlock

        convolver.processBlock(virtualInputs, outL, outR, frameCount)

        if (inputChannels > Speaker71.LFE.channelIndex) {
            val gLfe = lfeLinear
            if (gLfe != 0f) {
                for (i in 0 until frameCount) {
                    val lfe = lfeScratch[i] * gLfe
                    outL[i] += lfe
                    outR[i] += lfe
                }
            }
        }
    }

    private fun renderUpmix71(
        convolver: PartitionedConvolver,
        outL: FloatArray,
        outR: FloatArray,
        frameCount: Int,
    ) {
        convolver.processBlock(upmixSmoothed, outL, outR, frameCount)

        val gLfe = lfeLinear
        if (gLfe != 0f) {
            val upmixLfe = upmixSmoothed[Speaker71.LFE.channelIndex]
            for (i in 0 until frameCount) {
                val lfe = upmixLfe[i] * gLfe
                outL[i] += lfe
                outR[i] += lfe
            }
        }
    }

    private fun renderNative71(
        convolver: PartitionedConvolver,
        inputChannels: Int,
        outL: FloatArray,
        outR: FloatArray,
        frameCount: Int,
    ) {
        convolver.processBlock(smoothedInputs, outL, outR, frameCount)

        if (inputChannels > Speaker71.LFE.channelIndex) {
            val gLfe = lfeLinear
            if (gLfe != 0f) {
                for (i in 0 until frameCount) {
                    val lfe = lfeScratch[i] * gLfe
                    outL[i] += lfe
                    outR[i] += lfe
                }
            }
        }
    }

    private fun advanceGainCurves(frameCount: Int) {
        for (ch in 0 until 8) {
            val curve = gainCurve[ch]
            var rem = rampSamplesRemaining[ch]
            if (rem <= 0) {
                curve.fill(currentLinearGains[ch], 0, frameCount)
            } else {
                var g = currentLinearGains[ch]
                val step = rampStepPerSample[ch]
                val target = targetLinearGains[ch]
                for (i in 0 until frameCount) {
                    if (rem > 0) {
                        rem--
                        if (rem == 0) {
                            g = target
                        } else {
                            g += step
                        }
                    }
                    curve[i] = g
                }
                currentLinearGains[ch] = g
                rampSamplesRemaining[ch] = rem
                if (rem == 0) {
                    rampStepPerSample[ch] = 0f
                }
            }
        }
    }

    private fun prepareSmoothedInputs(
        inputs: Array<FloatArray>,
        chCount: Int,
        frameCount: Int,
    ) {
        for (ch in 0 until 8) {
            val dst = smoothedInputs[ch]
            if (ch < chCount) {
                val src = inputs[ch]
                val curve = gainCurve[ch]
                val limit = min(frameCount, src.size)
                for (i in 0 until limit) {
                    dst[i] = src[i] * curve[i]
                }
                if (limit < frameCount) {
                    dst.fill(0f, limit, frameCount)
                }
            } else {
                dst.fill(0f, 0, frameCount)
            }
        }
    }

    private fun applyGainCurves(
        src: Array<FloatArray>,
        dst: Array<FloatArray>,
        frameCount: Int,
    ) {
        for (ch in 0 until 8) {
            val inBuf = src[ch]
            val outBuf = dst[ch]
            val curve = gainCurve[ch]
            for (i in 0 until frameCount) {
                outBuf[i] = inBuf[i] * curve[i]
            }
        }
    }

    private fun prepareRawStereoInputs(
        inputs: Array<FloatArray>,
        inputChannels: Int,
        frameCount: Int,
    ) {
        if (inputChannels <= 0) {
            downmixLeft.fill(0f, 0, frameCount)
            downmixRight.fill(0f, 0, frameCount)
            return
        }
        if (inputChannels == 1) {
            inputs[0].copyInto(downmixLeft, 0, 0, frameCount)
            inputs[0].copyInto(downmixRight, 0, 0, frameCount)
            return
        }
        if (inputChannels == 2) {
            inputs[0].copyInto(downmixLeft, 0, 0, frameCount)
            inputs[1].copyInto(downmixRight, 0, 0, frameCount)
            return
        }

        val chFl = channelOrSilent(inputs, inputChannels, Speaker71.FL.channelIndex)
        val chFr = channelOrSilent(inputs, inputChannels, Speaker71.FR.channelIndex)
        val chFc = channelOrSilent(inputs, inputChannels, Speaker71.FC.channelIndex)
        val chSl = channelOrSilent(inputs, inputChannels, Speaker71.SL.channelIndex)
        val chSr = channelOrSilent(inputs, inputChannels, Speaker71.SR.channelIndex)
        val chBl = channelOrSilent(inputs, inputChannels, Speaker71.BL.channelIndex)
        val chBr = channelOrSilent(inputs, inputChannels, Speaker71.BR.channelIndex)

        for (i in 0 until frameCount) {
            val center = chFc[i] * INV_SQRT2
            downmixLeft[i] = chFl[i] + center + (chSl[i] + chBl[i]) * INV_SQRT2
            downmixRight[i] = chFr[i] + center + (chSr[i] + chBr[i]) * INV_SQRT2
        }
    }

    private fun downmixSmoothedToStereo(
        smoothed: Array<FloatArray>,
        frameCount: Int,
    ) {
        val chFl = smoothed[Speaker71.FL.channelIndex]
        val chFr = smoothed[Speaker71.FR.channelIndex]
        val chFc = smoothed[Speaker71.FC.channelIndex]
        val chSl = smoothed[Speaker71.SL.channelIndex]
        val chSr = smoothed[Speaker71.SR.channelIndex]
        val chBl = smoothed[Speaker71.BL.channelIndex]
        val chBr = smoothed[Speaker71.BR.channelIndex]

        for (i in 0 until frameCount) {
            val center = chFc[i] * INV_SQRT2
            downmixLeft[i] = chFl[i] + center + (chSl[i] + chBl[i]) * INV_SQRT2
            downmixRight[i] = chFr[i] + center + (chSr[i] + chBr[i]) * INV_SQRT2
        }
    }

    private fun channelOrSilent(
        inputs: Array<FloatArray>,
        inputChannels: Int,
        index: Int,
    ): FloatArray = if (index < inputChannels) inputs[index] else silentBlock

    private fun refreshSpeakerGains(
        params: BinauralParams,
        snapCurrentGains: Boolean = false,
    ) {
        val solo = params.soloSpeaker
        var mask = 0
        for (sp in Speaker71.entries) {
            val ch = sp.channelIndex
            val active = if (solo != null) {
                sp == solo
            } else {
                !params.mutedSpeakers.contains(sp)
            }
            val target = if (active) {
                val gainDb = (params.channelGainsDb[sp] ?: 0f).coerceIn(
                    ChannelMixerState.MIN_GAIN_DB,
                    ChannelMixerState.MAX_GAIN_DB,
                )
                dbToLinear(gainDb)
            } else {
                0f
            }
            if (active) {
                mask = mask or sp.maskBit
            }

            if (snapCurrentGains) {
                targetLinearGains[ch] = target
                currentLinearGains[ch] = target
                rampStepPerSample[ch] = 0f
                rampSamplesRemaining[ch] = 0
            } else if (target != targetLinearGains[ch]) {
                targetLinearGains[ch] = target
                rampStepPerSample[ch] = (target - currentLinearGains[ch]) / gainRampSamples.toFloat()
                rampSamplesRemaining[ch] = gainRampSamples
            }
        }
        unmutedMask = mask
    }

    private fun resolveActiveSpeakerMask(
        passedMask: Int,
        analysisChannels: Array<FloatArray>,
        frameCount: Int,
    ): Int {
        if (passedMask != 0) {
            return passedMask and unmutedMask
        }

        var mask = 0
        for (ch in 0 until 8) {
            if ((unmutedMask and (1 shl ch)) != 0 && hasSignal(analysisChannels[ch], frameCount)) {
                mask = mask or (1 shl ch)
            }
        }
        return mask
    }

    private fun hasSignal(buf: FloatArray, frameCount: Int): Boolean {
        val limit = min(frameCount, buf.size)
        for (i in 0 until limit) {
            if (abs(buf[i]) > 1e-6f) return true
        }
        return false
    }

    companion object {
        private const val INV_SQRT2 = 0.70710677f
        private const val ALL_SPEAKERS_MASK = 0xFF
        private val EMPTY_ROOM_SNAPSHOT = AcousticRoomSnapshot()

        private fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

        private fun linearToDbFs(linear: Float): Float {
            if (linear <= 1e-6f) return -120f
            return (20.0 * log10(linear.toDouble())).toFloat().coerceAtLeast(-120f)
        }
    }
}
