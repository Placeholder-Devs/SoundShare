package com.example.soundshare.devenv.experiments.hrtf.io

import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Right-side ear channel pairing for 14-channel HeSuVi HRIR WAV files:
 * - [IPSILATERAL_FIRST]: standard HeSuVi order (`6:FC-L, 7:FC-R, 8:FR-R, 9:FR-L, 10:SR-R, 11:SR-L, 12:BR-R, 13:BR-L`).
 * - [LEFT_FIRST]: left-ear-first pair order (`6:FC-L, 7:FC-R, 8:FR-L, 9:FR-R, 10:SR-L, 11:SR-R, 12:BR-L, 13:BR-R`).
 * - [SPLIT_7_7]: Dual-7 split order (`0..5:FL/SL/BL, 6:FC-L, 7..12:FR/SR/BR (R then L), 13:FC-R`).
 * - [AUTO]: detects [SPLIT_7_7] when left-half `(0..5)` and right-half `(7..12)` pairs are
 *   ipsilateral-dominant with `E6 ~= E13` and `E7 > 1.5 * E6`, detects [LEFT_FIRST] when
 *   left-side pairs `(0,1), (2,3), (4,5)` are left-dominant and right-side pairs `(8,9), (10,11), (12,13)`
 *   have odd-channel energy > 2x even-channel energy, and otherwise defaults to [IPSILATERAL_FIRST].
 */
enum class HeSuViRightOrder {
    AUTO,
    IPSILATERAL_FIRST,
    LEFT_FIRST,
    SPLIT_7_7,
}

/**
 * Converts decoded [WavData] into a normalized, 48 kHz [HrirPack] ready for [Binaural71Engine].
 */
object HrirPackParser {
    const val TARGET_SAMPLE_RATE: Int = SincResampler.TARGET_SAMPLE_RATE
    const val MIN_IMPULSE_LENGTH: Int = 64
    const val MAX_IMPULSE_LENGTH: Int = 8192
    const val SILENCE_THRESHOLD: Float = 3.1622777e-5f // -90 dBFS

    fun parseWavBytes(
        bytes: ByteArray,
        id: String,
        name: String,
        isBundled: Boolean,
        hesuviRightOrder: HeSuViRightOrder = HeSuViRightOrder.AUTO,
    ): HrirPack {
        val wav = WavReader.read(bytes)
        return parse(wav, id = id, name = name, isBundled = isBundled, hesuviRightOrder = hesuviRightOrder)
    }

    fun parse(
        wav: WavData,
        id: String,
        name: String,
        isBundled: Boolean,
        hesuviRightOrder: HeSuViRightOrder = HeSuViRightOrder.AUTO,
    ): HrirPack {
        val layout = when (wav.channelCount) {
            14 -> HrirChannelLayout.HESUVI_14CH
            7 -> HrirChannelLayout.HESUVI_7CH_SYMMETRIC
            2 -> HrirChannelLayout.STEREO_2CH
            else -> throw WavParseException(
                "Unsupported HRIR channel count ${wav.channelCount}; expected 2, 7, or 14 channels",
                WavParseException.Reason.UNSUPPORTED_FORMAT,
            )
        }

        val rawLeft = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        val rawRight = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)

        when (layout) {
            HrirChannelLayout.HESUVI_14CH -> mapHeSuVi14(wav.channels, hesuviRightOrder, rawLeft, rawRight)
            HrirChannelLayout.HESUVI_7CH_SYMMETRIC -> mapHeSuVi7Symmetric(wav.channels, rawLeft, rawRight)
            HrirChannelLayout.STEREO_2CH -> mapStereo2Ch(wav.channels, rawLeft, rawRight)
        }

        // Resample to 48,000 Hz if needed.
        val resampledLeft = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        val resampledRight = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        for (speaker in Speaker71.DIRECTIONAL) {
            val l = rawLeft.getValue(speaker)
            val r = rawRight.getValue(speaker)
            if (wav.sampleRate == TARGET_SAMPLE_RATE) {
                resampledLeft[speaker] = l
                resampledRight[speaker] = r
            } else {
                resampledLeft[speaker] = SincResampler.resample(l, wav.sampleRate, TARGET_SAMPLE_RATE)
                resampledRight[speaker] = SincResampler.resample(r, wav.sampleRate, TARGET_SAMPLE_RATE)
            }
        }

        // Trim trailing silence across all 14 filters and clamp length to [64, 8192].
        val trimmedLength = computeTrimmedLength(resampledLeft, resampledRight)
        val finalLeft = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        val finalRight = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        for (speaker in Speaker71.DIRECTIONAL) {
            finalLeft[speaker] = resizeFilter(resampledLeft.getValue(speaker), trimmedLength)
            finalRight[speaker] = resizeFilter(resampledRight.getValue(speaker), trimmedLength)
        }

        normalizeLoudnessInPlace(finalLeft, finalRight)

        return HrirPack(
            id = id,
            name = name,
            sampleRate = TARGET_SAMPLE_RATE,
            originalSampleRate = wav.sampleRate,
            layout = layout,
            impulseLength = trimmedLength,
            isBundled = isBundled,
            leftEarFilters = finalLeft,
            rightEarFilters = finalRight,
        )
    }

    internal fun normalizeLoudnessInPlace(
        leftFilters: Map<Speaker71, FloatArray>,
        rightFilters: Map<Speaker71, FloatArray>,
    ) {
        var totalEnergy = 0.0
        for (speaker in Speaker71.DIRECTIONAL) {
            totalEnergy += energyOf(leftFilters.getValue(speaker))
            totalEnergy += energyOf(rightFilters.getValue(speaker))
        }
        if (totalEnergy <= 0.0 || !totalEnergy.isFinite()) {
            throw WavParseException(
                "HRIR pack contains zero or non-finite audio energy",
                WavParseException.Reason.CORRUPT_DATA,
            )
        }
        val meanSpeakerEnergy = totalEnergy / Speaker71.DIRECTIONAL.size.toDouble()
        val gain = (1.0 / sqrt(meanSpeakerEnergy)).toFloat()
        for (speaker in Speaker71.DIRECTIONAL) {
            scaleInPlace(leftFilters.getValue(speaker), gain)
            scaleInPlace(rightFilters.getValue(speaker), gain)
        }
    }

    private fun mapHeSuVi14(
        ch: Array<FloatArray>,
        rightOrder: HeSuViRightOrder,
        leftOut: MutableMap<Speaker71, FloatArray>,
        rightOut: MutableMap<Speaker71, FloatArray>,
    ) {
        leftOut[Speaker71.FL] = ch[0].copyOf()
        rightOut[Speaker71.FL] = ch[1].copyOf()
        leftOut[Speaker71.SL] = ch[2].copyOf()
        rightOut[Speaker71.SL] = ch[3].copyOf()
        leftOut[Speaker71.BL] = ch[4].copyOf()
        rightOut[Speaker71.BL] = ch[5].copyOf()

        val resolvedOrder = when (rightOrder) {
            HeSuViRightOrder.IPSILATERAL_FIRST,
            HeSuViRightOrder.LEFT_FIRST,
            HeSuViRightOrder.SPLIT_7_7,
            -> rightOrder
            HeSuViRightOrder.AUTO -> detectRightOrder(ch)
        }

        when (resolvedOrder) {
            HeSuViRightOrder.SPLIT_7_7 -> {
                // Dual-7 split: 0..6 = left-side + FC-L, 7..13 = right-side (ipsilateral-first) + FC-R
                leftOut[Speaker71.FC] = ch[6].copyOf()
                rightOut[Speaker71.FR] = ch[7].copyOf()
                leftOut[Speaker71.FR] = ch[8].copyOf()
                rightOut[Speaker71.SR] = ch[9].copyOf()
                leftOut[Speaker71.SR] = ch[10].copyOf()
                rightOut[Speaker71.BR] = ch[11].copyOf()
                leftOut[Speaker71.BR] = ch[12].copyOf()
                rightOut[Speaker71.FC] = ch[13].copyOf()
            }
            HeSuViRightOrder.LEFT_FIRST -> {
                leftOut[Speaker71.FC] = ch[6].copyOf()
                rightOut[Speaker71.FC] = ch[7].copyOf()
                leftOut[Speaker71.FR] = ch[8].copyOf()
                rightOut[Speaker71.FR] = ch[9].copyOf()
                leftOut[Speaker71.SR] = ch[10].copyOf()
                rightOut[Speaker71.SR] = ch[11].copyOf()
                leftOut[Speaker71.BR] = ch[12].copyOf()
                rightOut[Speaker71.BR] = ch[13].copyOf()
            }
            HeSuViRightOrder.IPSILATERAL_FIRST,
            HeSuViRightOrder.AUTO,
            -> {
                // Standard HeSuVi 14-ch ipsilateral-first right side: 8=FR-R, 9=FR-L, 10=SR-R, 11=SR-L, 12=BR-R, 13=BR-L
                leftOut[Speaker71.FC] = ch[6].copyOf()
                rightOut[Speaker71.FC] = ch[7].copyOf()
                rightOut[Speaker71.FR] = ch[8].copyOf()
                leftOut[Speaker71.FR] = ch[9].copyOf()
                rightOut[Speaker71.SR] = ch[10].copyOf()
                leftOut[Speaker71.SR] = ch[11].copyOf()
                rightOut[Speaker71.BR] = ch[12].copyOf()
                leftOut[Speaker71.BR] = ch[13].copyOf()
            }
        }
    }

    private fun detectRightOrder(ch: Array<FloatArray>): HeSuViRightOrder {
        val e = DoubleArray(14) { i -> energyOf(ch[i]) }
        val leftPairsStrong =
            e[0] > e[1] * 2.0 &&
                e[2] > e[3] * 2.0 &&
                e[4] > e[5] * 2.0

        val splitRightPairsStrong =
            e[7] > e[8] * 2.0 &&
                e[9] > e[10] * 2.0 &&
                e[11] > e[12] * 2.0

        val centerMatches13 = e[13] > 0.0 && (e[6] / e[13]) in 0.5..2.0
        if (leftPairsStrong && splitRightPairsStrong && centerMatches13 && e[7] > e[6] * 1.5) {
            return HeSuViRightOrder.SPLIT_7_7
        }

        val leftSpeakersLeftDominant =
            e[0] > e[1] &&
                e[2] > e[3] &&
                e[4] > e[5]

        val rightPairsOddDominant =
            e[9] > e[8] * 2.0 &&
                e[11] > e[10] * 2.0 &&
                e[13] > e[12] * 2.0

        return if (leftSpeakersLeftDominant && rightPairsOddDominant) {
            HeSuViRightOrder.LEFT_FIRST
        } else {
            HeSuViRightOrder.IPSILATERAL_FIRST
        }
    }

    private fun mapHeSuVi7Symmetric(
        ch: Array<FloatArray>,
        leftOut: MutableMap<Speaker71, FloatArray>,
        rightOut: MutableMap<Speaker71, FloatArray>,
    ) {
        leftOut[Speaker71.FL] = ch[0].copyOf()
        rightOut[Speaker71.FL] = ch[1].copyOf()
        leftOut[Speaker71.SL] = ch[2].copyOf()
        rightOut[Speaker71.SL] = ch[3].copyOf()
        leftOut[Speaker71.BL] = ch[4].copyOf()
        rightOut[Speaker71.BL] = ch[5].copyOf()
        leftOut[Speaker71.FC] = ch[6].copyOf()
        rightOut[Speaker71.FC] = ch[6].copyOf()

        // Mirror left speakers onto right side.
        rightOut[Speaker71.FR] = ch[0].copyOf()
        leftOut[Speaker71.FR] = ch[1].copyOf()
        rightOut[Speaker71.SR] = ch[2].copyOf()
        leftOut[Speaker71.SR] = ch[3].copyOf()
        rightOut[Speaker71.BR] = ch[4].copyOf()
        leftOut[Speaker71.BR] = ch[5].copyOf()
    }

    private fun mapStereo2Ch(
        ch: Array<FloatArray>,
        leftOut: MutableMap<Speaker71, FloatArray>,
        rightOut: MutableMap<Speaker71, FloatArray>,
    ) {
        val ipsi = ch[0]
        val contra = ch[1]
        val len = ipsi.size

        leftOut[Speaker71.FL] = ipsi.copyOf()
        rightOut[Speaker71.FL] = contra.copyOf()
        rightOut[Speaker71.FR] = ipsi.copyOf()
        leftOut[Speaker71.FR] = contra.copyOf()

        val center = FloatArray(len) { i -> 0.5f * (ipsi[i] + contra[i]) }
        leftOut[Speaker71.FC] = center
        rightOut[Speaker71.FC] = center.copyOf()

        leftOut[Speaker71.SL] = scaleCopy(ipsi, 0.85f)
        rightOut[Speaker71.SL] = scaleCopy(contra, 0.85f)
        rightOut[Speaker71.SR] = scaleCopy(ipsi, 0.85f)
        leftOut[Speaker71.SR] = scaleCopy(contra, 0.85f)

        leftOut[Speaker71.BL] = scaleCopy(ipsi, 0.70f)
        rightOut[Speaker71.BL] = scaleCopy(contra, 0.70f)
        rightOut[Speaker71.BR] = scaleCopy(ipsi, 0.70f)
        leftOut[Speaker71.BR] = scaleCopy(contra, 0.70f)
    }

    private fun computeTrimmedLength(
        leftFilters: Map<Speaker71, FloatArray>,
        rightFilters: Map<Speaker71, FloatArray>,
    ): Int {
        var maxAbs = 0f
        for (speaker in Speaker71.DIRECTIONAL) {
            val l = leftFilters.getValue(speaker)
            val r = rightFilters.getValue(speaker)
            for (v in l) maxAbs = maxOf(maxAbs, abs(v))
            for (v in r) maxAbs = maxOf(maxAbs, abs(v))
        }
        if (maxAbs == 0f || !maxAbs.isFinite()) {
            throw WavParseException(
                "HRIR pack contains only silence or non-finite values",
                WavParseException.Reason.CORRUPT_DATA,
            )
        }

        val threshold = min(SILENCE_THRESHOLD, maxAbs * 1e-4f)
        var lastActive = 0
        for (speaker in Speaker71.DIRECTIONAL) {
            val l = leftFilters.getValue(speaker)
            val r = rightFilters.getValue(speaker)
            for (i in l.indices.reversed()) {
                if (i <= lastActive) break
                if (abs(l[i]) > threshold) {
                    lastActive = i
                    break
                }
            }
            for (i in r.indices.reversed()) {
                if (i <= lastActive) break
                if (abs(r[i]) > threshold) {
                    lastActive = i
                    break
                }
            }
        }
        return (lastActive + 1).coerceIn(MIN_IMPULSE_LENGTH, MAX_IMPULSE_LENGTH)
    }

    private fun resizeFilter(source: FloatArray, targetLength: Int): FloatArray {
        val out = FloatArray(targetLength)
        source.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = min(source.size, targetLength))
        return out
    }

    private fun scaleCopy(source: FloatArray, scale: Float): FloatArray =
        FloatArray(source.size) { i -> source[i] * scale }

    private fun scaleInPlace(array: FloatArray, scale: Float) {
        for (i in array.indices) {
            array[i] *= scale
        }
    }

    private fun energyOf(array: FloatArray): Double {
        var sum = 0.0
        for (v in array) {
            val d = v.toDouble()
            sum += d * d
        }
        return sum
    }
}
