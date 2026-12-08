package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.min

/**
 * Uniform Partitioned Overlap-Add (UPOLA) 7.1 binaural convolver.
 *
 * Convolves the 7 directional [Speaker71.DIRECTIONAL] channels (`FL, FR, FC, BL, BR, SL, SR`)
 * with their left-ear and right-ear HRIR filters by summing all 7×2 complex products in the
 * frequency domain into two shared spectra (`AccL`, `AccR`). Per block, this requires only
 * 7 forward FFTs and 2 inverse FFTs.
 *
 * Zero heap allocations occur inside [processBlock].
 */
class PartitionedConvolver(
    val blockSize: Int = DEFAULT_BLOCK_SIZE,
    initialMaxPartitions: Int = DEFAULT_MAX_PARTITIONS,
) {
    val fftSize: Int = blockSize * 2
    private val halfBins: Int = fftSize ushr 1
    private val fft = Radix2Fft(fftSize)

    private var capacity: Int = maxOf(1, initialMaxPartitions)
    var activePartitions: Int = 0
        private set

    // Pre-transformed HRIR partitions: [channel][partition * fftSize + bin]
    private var filterLeftReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
    private var filterLeftImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
    private var filterRightReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
    private var filterRightImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }

    // Frequency Delay Line (FDL) per directional channel: [channel][slot * fftSize + bin]
    private var fdlReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
    private var fdlImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
    private var fdlHead: Int = 0

    // Overlap buffers for Overlap-Add
    private val overlapLeft = FloatArray(blockSize)
    private val overlapRight = FloatArray(blockSize)

    // Pre-allocated FFT / accumulation scratch buffers
    private val scratchReal = FloatArray(fftSize)
    private val scratchImag = FloatArray(fftSize)
    private val accLeftReal = FloatArray(fftSize)
    private val accLeftImag = FloatArray(fftSize)
    private val accRightReal = FloatArray(fftSize)
    private val accRightImag = FloatArray(fftSize)

    /**
     * Pre-allocated `[speakerIdx * 4 + bandIdx]` spectral energy matrix accumulated directly from
     * the 7 forward FFTs in [processBlock] without any extra FFTs or heap allocations.
     * Bands per speaker (`0..3`): `LOW_MID` (bins 1..3), `VOCAL_MID` (4..26),
     * `PRESENCE` (27..69), `AIR_FX` (70..171).
     */
    val bandEnergyMatrix = FloatArray(DIRECTIONAL_COUNT * BAND_COUNT)

    /**
     * Loads and partitions all 14 directional HRIR filters from [pack].
     * Grows partition capacity if [pack] exceeds the current capacity; never called from [processBlock].
     */
    fun loadPack(pack: HrirPack) {
        val speakers = Speaker71.DIRECTIONAL
        var maxLen = 0
        for (i in 0 until DIRECTIONAL_COUNT) {
            val sp = speakers[i]
            val lLen = pack.leftEarFilters[sp]?.size ?: 0
            val rLen = pack.rightEarFilters[sp]?.size ?: 0
            if (lLen > maxLen) maxLen = lLen
            if (rLen > maxLen) maxLen = rLen
        }

        val requiredPartitions = if (maxLen == 0) 0 else (maxLen + blockSize - 1) / blockSize
        ensureCapacity(requiredPartitions)
        activePartitions = requiredPartitions

        for (c in 0 until DIRECTIONAL_COUNT) {
            filterLeftReal[c].fill(0f)
            filterLeftImag[c].fill(0f)
            filterRightReal[c].fill(0f)
            filterRightImag[c].fill(0f)

            val sp = speakers[c]
            val leftIr = pack.leftEarFilters[sp]
            val rightIr = pack.rightEarFilters[sp]

            for (p in 0 until requiredPartitions) {
                val baseOffset = p * fftSize
                partitionFilterInto(leftIr, p, filterLeftReal[c], filterLeftImag[c], baseOffset)
                partitionFilterInto(rightIr, p, filterRightReal[c], filterRightImag[c], baseOffset)
            }
        }

        resetState()
    }

    /**
     * Copies pre-transformed filter spectra from [other] without re-running FFTs.
     * Used when duplicating an active pack to a standby convolver during mode switches.
     */
    internal fun copyFiltersFrom(other: PartitionedConvolver) {
        ensureCapacity(other.activePartitions)
        activePartitions = other.activePartitions
        val usedFloats = activePartitions * fftSize
        for (c in 0 until DIRECTIONAL_COUNT) {
            if (usedFloats > 0) {
                other.filterLeftReal[c].copyInto(filterLeftReal[c], 0, 0, usedFloats)
                other.filterLeftImag[c].copyInto(filterLeftImag[c], 0, 0, usedFloats)
                other.filterRightReal[c].copyInto(filterRightReal[c], 0, 0, usedFloats)
                other.filterRightImag[c].copyInto(filterRightImag[c], 0, 0, usedFloats)
            }
        }
        resetState()
    }

    private fun partitionFilterInto(
        ir: FloatArray?,
        partitionIndex: Int,
        dstReal: FloatArray,
        dstImag: FloatArray,
        dstOffset: Int,
    ) {
        if (ir == null || ir.isEmpty()) return
        val start = partitionIndex * blockSize
        if (start >= ir.size) return

        val copyLen = min(blockSize, ir.size - start)
        scratchReal.fill(0f)
        scratchImag.fill(0f)
        ir.copyInto(scratchReal, 0, start, start + copyLen)
        fft.fft(scratchReal, scratchImag)
        scratchReal.copyInto(dstReal, dstOffset, 0, fftSize)
        scratchImag.copyInto(dstImag, dstOffset, 0, fftSize)
    }

    private fun ensureCapacity(requiredPartitions: Int) {
        if (requiredPartitions <= capacity) return
        var newCap = capacity
        while (newCap < requiredPartitions) {
            newCap = newCap shl 1
        }
        capacity = newCap
        filterLeftReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        filterLeftImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        filterRightReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        filterRightImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        fdlReal = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        fdlImag = Array(DIRECTIONAL_COUNT) { FloatArray(capacity * fftSize) }
        fdlHead = 0
    }

    /**
     * Convolves one block of up to [blockSize] samples from [inputs] (8-channel planar array
     * indexed by [Speaker71.channelIndex]) into [outLeft] and [outRight] with unity channel gains.
     */
    fun processBlock(
        inputs: Array<FloatArray>,
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int = blockSize,
    ) {
        processBlock(inputs, UNITY_GAINS, outLeft, outRight, frameCount)
    }

    /**
     * Convolves one block of up to [blockSize] samples from [inputs] (indexed by
     * [Speaker71.channelIndex]) scaled by [channelGains] (size 7, ordered as
     * [Speaker71.DIRECTIONAL]) into [outLeft] and [outRight].
     *
     * Performs zero heap allocations.
     */
    fun processBlock(
        inputs: Array<FloatArray>,
        channelGains: FloatArray,
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int = blockSize,
    ) {
        require(frameCount in 0..blockSize) {
            "frameCount ($frameCount) must be in 0..$blockSize"
        }
        if (frameCount == 0) return

        if (activePartitions == 0) {
            for (i in 0 until frameCount) {
                outLeft[i] = 0f
                outRight[i] = 0f
            }
            bandEnergyMatrix.fill(0f)
            return
        }

        accLeftReal.fill(0f)
        accLeftImag.fill(0f)
        accRightReal.fill(0f)
        accRightImag.fill(0f)

        val headOffset = fdlHead * fftSize
        val cap = capacity
        val parts = activePartitions
        val nBins = halfBins + 1 // Real signals have conjugate-symmetric spectra: 0..N/2 suffice

        // 7 forward FFTs + accumulate 7 * P complex products into shared AccL / AccR
        for (c in 0 until DIRECTIONAL_COUNT) {
            val chIndex = DIRECTIONAL_CHANNEL_INDICES[c]
            val gain = channelGains[c]
            val src = if (chIndex < inputs.size) inputs[chIndex] else null

            scratchReal.fill(0f)
            scratchImag.fill(0f)
            if (src != null && gain != 0f) {
                val limit = min(frameCount, src.size)
                for (i in 0 until limit) {
                    scratchReal[i] = src[i] * gain
                }
            }

            fft.fft(scratchReal, scratchImag)
            accumulateBandEnergies(c)
            scratchReal.copyInto(fdlReal[c], headOffset, 0, fftSize)
            scratchImag.copyInto(fdlImag[c], headOffset, 0, fftSize)

            val chFdlR = fdlReal[c]
            val chFdlI = fdlImag[c]
            val chFiltLR = filterLeftReal[c]
            val chFiltLI = filterLeftImag[c]
            val chFiltRR = filterRightReal[c]
            val chFiltRI = filterRightImag[c]

            for (p in 0 until parts) {
                var slot = fdlHead - p
                if (slot < 0) slot += cap
                val xBase = slot * fftSize
                val hBase = p * fftSize

                for (k in 0 until nBins) {
                    val xIdx = xBase + k
                    val hIdx = hBase + k
                    val xr = chFdlR[xIdx]
                    val xi = chFdlI[xIdx]

                    val hlr = chFiltLR[hIdx]
                    val hli = chFiltLI[hIdx]
                    accLeftReal[k] += xr * hlr - xi * hli
                    accLeftImag[k] += xr * hli + xi * hlr

                    val hrr = chFiltRR[hIdx]
                    val hri = chFiltRI[hIdx]
                    accRightReal[k] += xr * hrr - xi * hri
                    accRightImag[k] += xr * hri + xi * hrr
                }
            }
        }

        // Reconstruct conjugate-symmetric upper half before 2 inverse FFTs
        accLeftImag[0] = 0f
        accLeftImag[halfBins] = 0f
        accRightImag[0] = 0f
        accRightImag[halfBins] = 0f
        for (k in 1 until halfBins) {
            val mirror = fftSize - k
            accLeftReal[mirror] = accLeftReal[k]
            accLeftImag[mirror] = -accLeftImag[k]
            accRightReal[mirror] = accRightReal[k]
            accRightImag[mirror] = -accRightImag[k]
        }

        fft.ifft(accLeftReal, accLeftImag)
        fft.ifft(accRightReal, accRightImag)

        // Overlap-Add output
        for (i in 0 until frameCount) {
            outLeft[i] = accLeftReal[i] + overlapLeft[i]
            outRight[i] = accRightReal[i] + overlapRight[i]
        }
        for (i in 0 until blockSize) {
            overlapLeft[i] = accLeftReal[blockSize + i]
            overlapRight[i] = accRightReal[blockSize + i]
        }

        fdlHead = if (fdlHead + 1 >= cap) 0 else fdlHead + 1
    }

    /** Clears all FDL history and overlap-add tail buffers without allocations. */
    fun reset() = resetState()

    /** Clears all FDL history and overlap-add tail buffers without allocations. */
    fun resetState() {
        for (c in 0 until DIRECTIONAL_COUNT) {
            fdlReal[c].fill(0f)
            fdlImag[c].fill(0f)
        }
        fdlHead = 0
        overlapLeft.fill(0f)
        overlapRight.fill(0f)
        bandEnergyMatrix.fill(0f)
    }

    /** Copies the latest 7x4 speaker-band energy matrix into [dst] (`dst.size >= 28`). */
    fun copyBandEnergiesInto(dst: FloatArray) {
        require(dst.size >= bandEnergyMatrix.size) {
            "dst size (${dst.size}) must be >= ${bandEnergyMatrix.size}"
        }
        bandEnergyMatrix.copyInto(dst, 0, 0, bandEnergyMatrix.size)
    }

    private fun accumulateBandEnergies(speakerIndex: Int) {
        val maxBin = halfBins
        val lowEnd = min(3, maxBin)
        var eLow = 0f
        for (k in 1..lowEnd) {
            val re = scratchReal[k]
            val im = scratchImag[k]
            eLow += re * re + im * im
        }

        val vocalEnd = min(26, maxBin)
        var eVocal = 0f
        for (k in 4..vocalEnd) {
            val re = scratchReal[k]
            val im = scratchImag[k]
            eVocal += re * re + im * im
        }

        val presEnd = min(69, maxBin)
        var ePres = 0f
        for (k in 27..presEnd) {
            val re = scratchReal[k]
            val im = scratchImag[k]
            ePres += re * re + im * im
        }

        val airEnd = min(171, maxBin)
        var eAir = 0f
        for (k in 70..airEnd) {
            val re = scratchReal[k]
            val im = scratchImag[k]
            eAir += re * re + im * im
        }

        val rowBase = speakerIndex * BAND_COUNT
        bandEnergyMatrix[rowBase] = eLow
        bandEnergyMatrix[rowBase + 1] = eVocal
        bandEnergyMatrix[rowBase + 2] = ePres
        bandEnergyMatrix[rowBase + 3] = eAir
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE = 256
        const val DEFAULT_MAX_PARTITIONS = 64 // 16,384 taps @ 48 kHz (~341 ms)
        const val BAND_COUNT = 4
        private const val DIRECTIONAL_COUNT = 7
        private val DIRECTIONAL_CHANNEL_INDICES = IntArray(DIRECTIONAL_COUNT) { idx ->
            Speaker71.DIRECTIONAL[idx].channelIndex
        }
        private val UNITY_GAINS = FloatArray(DIRECTIONAL_COUNT) { 1f }
    }
}
