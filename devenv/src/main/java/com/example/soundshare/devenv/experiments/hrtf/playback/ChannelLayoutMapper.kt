package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import java.nio.ByteBuffer

/**
 * Pure-Kotlin, allocation-free channel layout mapper converting decoded PCM frames
 * (`1..8` channels) into canonical 8-channel [Speaker71] order:
 * `0:FL, 1:FR, 2:FC, 3:LFE, 4:BL, 5:BR, 6:SL, 7:SR`.
 *
 * Honors Android `AudioFormat` `KEY_CHANNEL_MASK` (distinguishing `CHANNEL_OUT_5POINT1` `0xFC`
 * back `BL+BR`, `CHANNEL_OUT_5POINT1_SIDE` `0x183C` `SL+SR`, `CHANNEL_OUT_6POINT1` `0x4FC`,
 * and `CHANNEL_OUT_7POINT1_SURROUND` `0x18FC`/`0x63FC`), and dynamically applies
 * [Surround51Mapping] (`DUAL_SPREAD` `-3 dB` `0.70710677f`, `SIDE_ONLY`, `BACK_ONLY`) for
 * 5.1/5.0 streams without reallocating buffers.
 */
class ChannelLayoutMapper(
    val sourceChannels: Int,
    val androidChannelMask: Int = 0,
    initialSurround51Mapping: Surround51Mapping? = Surround51Mapping.DUAL_SPREAD,
) {
    private val roles = IntArray(sourceChannels.coerceAtLeast(0))
    private val directTargets = IntArray(sourceChannels.coerceAtLeast(0)) { -1 }

    val rawChannelMap: IntArray
    val isSurround51Or50: Boolean

    @Volatile
    private var surround51Mapping: Surround51Mapping? = initialSurround51Mapping

    init {
        val resolved = resolveRawChannelMap(sourceChannels, androidChannelMask)
        rawChannelMap = resolved

        var hasSidePair = false
        var hasBackPair = false
        var hasBackCenter = false
        var lsIndex = -1
        var rsIndex = -1

        for (i in resolved.indices) {
            when (resolved[i]) {
                Speaker71.SL.channelIndex -> {
                    hasSidePair = true
                    lsIndex = i
                }
                Speaker71.SR.channelIndex -> {
                    hasSidePair = true
                    rsIndex = i
                }
                Speaker71.BL.channelIndex -> {
                    hasBackPair = true
                    if (lsIndex < 0) lsIndex = i
                }
                Speaker71.BR.channelIndex -> {
                    hasBackPair = true
                    if (rsIndex < 0) rsIndex = i
                }
                ROLE_BACK_CENTER -> {
                    hasBackCenter = true
                }
            }
        }

        // 5.1 / 5.0 streams have a single surround pair (either BL+BR or SL+SR, not both)
        val singleSurroundPair = (hasSidePair xor hasBackPair) && !hasBackCenter &&
            (sourceChannels == 5 || sourceChannels == 6) && lsIndex >= 0 && rsIndex >= 0
        isSurround51Or50 = singleSurroundPair

        for (i in resolved.indices) {
            val target = resolved[i]
            when {
                singleSurroundPair && i == lsIndex -> {
                    roles[i] = ROLE_LS
                    directTargets[i] = target
                }
                singleSurroundPair && i == rsIndex -> {
                    roles[i] = ROLE_RS
                    directTargets[i] = target
                }
                target == ROLE_BACK_CENTER -> {
                    roles[i] = ROLE_BC
                    directTargets[i] = -1
                }
                target in 0 until NUM_71_CHANNELS -> {
                    roles[i] = ROLE_DIRECT
                    directTargets[i] = target
                }
                else -> {
                    roles[i] = ROLE_DROP
                    directTargets[i] = -1
                }
            }
        }
    }

    fun setSurround51Mapping(mapping: Surround51Mapping?) {
        surround51Mapping = mapping
    }

    fun getSurround51Mapping(): Surround51Mapping? = surround51Mapping

    /**
     * Maps one interleaved float frame (`inputInterleaved[inputOffset .. inputOffset + sourceChannels)`)
     * into [out8Channels] (`0..7`). Zero heap allocations.
     */
    fun mapFrame(
        inputInterleaved: FloatArray,
        out8Channels: FloatArray,
        inputOffset: Int = 0,
    ) {
        out8Channels.fill(0f, 0, NUM_71_CHANNELS)
        val count = minOf(sourceChannels, inputInterleaved.size - inputOffset)
        val mapping = surround51Mapping
        for (ch in 0 until count) {
            routeSample(ch, sanitizeSample(inputInterleaved[inputOffset + ch]), mapping, out8Channels)
        }
    }

    /**
     * Maps one planar float frame (`inputPlanar[0..sourceChannels-1][frameIndex]`)
     * into [out8Channels] (`0..7`). Zero heap allocations.
     */
    fun mapFrame(
        inputPlanar: Array<FloatArray>,
        frameIndex: Int,
        out8Channels: FloatArray,
    ) {
        out8Channels.fill(0f, 0, NUM_71_CHANNELS)
        val count = minOf(sourceChannels, inputPlanar.size)
        val mapping = surround51Mapping
        for (ch in 0 until count) {
            routeSample(ch, sanitizeSample(inputPlanar[ch][frameIndex]), mapping, out8Channels)
        }
    }

    /**
     * Decodes one interleaved PCM frame from [buffer] at its current position in [pcmEncoding]
     * and writes canonical 8-channel floats into [out8Channels] (`0..7`). Zero heap allocations.
     */
    fun decodeAndMapFrame(
        buffer: ByteBuffer,
        pcmEncoding: Int,
        out8Channels: FloatArray,
    ) {
        out8Channels.fill(0f, 0, NUM_71_CHANNELS)
        val mapping = surround51Mapping
        for (ch in 0 until sourceChannels) {
            val sample = sanitizeSample(decodePcmSample(buffer, pcmEncoding))
            routeSample(ch, sample, mapping, out8Channels)
        }
    }

    private fun routeSample(
        srcCh: Int,
        sample: Float,
        mapping: Surround51Mapping?,
        out8Channels: FloatArray,
    ) {
        when (roles[srcCh]) {
            ROLE_DIRECT -> {
                val target = directTargets[srcCh]
                out8Channels[target] = sanitizeSample(out8Channels[target] + sample)
            }
            ROLE_LS -> {
                when (mapping) {
                    Surround51Mapping.DUAL_SPREAD -> {
                        val split = sample * SURROUND_SPLIT_GAIN
                        out8Channels[IDX_SL] = sanitizeSample(out8Channels[IDX_SL] + split)
                        out8Channels[IDX_BL] = sanitizeSample(out8Channels[IDX_BL] + split)
                    }
                    Surround51Mapping.SIDE_ONLY -> {
                        out8Channels[IDX_SL] = sanitizeSample(out8Channels[IDX_SL] + sample)
                    }
                    Surround51Mapping.BACK_ONLY -> {
                        out8Channels[IDX_BL] = sanitizeSample(out8Channels[IDX_BL] + sample)
                    }
                    null -> {
                        val target = directTargets[srcCh]
                        if (target in 0 until NUM_71_CHANNELS) {
                            out8Channels[target] = sanitizeSample(out8Channels[target] + sample)
                        }
                    }
                }
            }
            ROLE_RS -> {
                when (mapping) {
                    Surround51Mapping.DUAL_SPREAD -> {
                        val split = sample * SURROUND_SPLIT_GAIN
                        out8Channels[IDX_SR] = sanitizeSample(out8Channels[IDX_SR] + split)
                        out8Channels[IDX_BR] = sanitizeSample(out8Channels[IDX_BR] + split)
                    }
                    Surround51Mapping.SIDE_ONLY -> {
                        out8Channels[IDX_SR] = sanitizeSample(out8Channels[IDX_SR] + sample)
                    }
                    Surround51Mapping.BACK_ONLY -> {
                        out8Channels[IDX_BR] = sanitizeSample(out8Channels[IDX_BR] + sample)
                    }
                    null -> {
                        val target = directTargets[srcCh]
                        if (target in 0 until NUM_71_CHANNELS) {
                            out8Channels[target] = sanitizeSample(out8Channels[target] + sample)
                        }
                    }
                }
            }
            ROLE_BC -> {
                val split = sample * SURROUND_SPLIT_GAIN
                out8Channels[IDX_BL] = sanitizeSample(out8Channels[IDX_BL] + split)
                out8Channels[IDX_BR] = sanitizeSample(out8Channels[IDX_BR] + split)
            }
        }
    }

    companion object {
        // Android AudioFormat.CHANNEL_OUT_* constants (pure Kotlin so JVM unit tests need no stubbing)
        const val CHANNEL_OUT_DEFAULT = 0x1
        const val CHANNEL_OUT_FRONT_LEFT = 0x4
        const val CHANNEL_OUT_FRONT_RIGHT = 0x8
        const val CHANNEL_OUT_FRONT_CENTER = 0x10
        const val CHANNEL_OUT_LOW_FREQUENCY = 0x20
        const val CHANNEL_OUT_BACK_LEFT = 0x40
        const val CHANNEL_OUT_BACK_RIGHT = 0x80
        const val CHANNEL_OUT_FRONT_LEFT_OF_CENTER = 0x100
        const val CHANNEL_OUT_FRONT_RIGHT_OF_CENTER = 0x200
        const val CHANNEL_OUT_BACK_CENTER = 0x400
        const val CHANNEL_OUT_SIDE_LEFT = 0x800
        const val CHANNEL_OUT_SIDE_RIGHT = 0x1000

        const val CHANNEL_OUT_5POINT1 = 0xFC
        const val CHANNEL_OUT_5POINT1_SIDE = 0x183C
        const val CHANNEL_OUT_6POINT1 = 0x4FC
        const val CHANNEL_OUT_7POINT1 = 0x3FC
        const val CHANNEL_OUT_7POINT1_SURROUND = 0x18FC
        const val CHANNEL_OUT_7POINT1_SURROUND_ALT = 0x63FC

        // Android AudioFormat.ENCODING_PCM_* constants
        const val ENCODING_PCM_16BIT = 2
        const val ENCODING_PCM_8BIT = 3
        const val ENCODING_PCM_FLOAT = 4
        const val ENCODING_PCM_24BIT_PACKED = 21
        const val ENCODING_PCM_32BIT = 22

        const val SURROUND_SPLIT_GAIN = 0.70710677f

        private const val IDX_FL = 0
        private const val IDX_FR = 1
        private const val IDX_FC = 2
        private const val IDX_LFE = 3
        private const val IDX_BL = 4
        private const val IDX_BR = 5
        private const val IDX_SL = 6
        private const val IDX_SR = 7

        private const val ROLE_DROP = -1
        private const val ROLE_DIRECT = 0
        private const val ROLE_LS = 1
        private const val ROLE_RS = 2
        private const val ROLE_BC = 3

        internal const val ROLE_BACK_CENTER = -2

        private val ANDROID_MASK_ORDER = intArrayOf(
            CHANNEL_OUT_FRONT_LEFT,
            CHANNEL_OUT_FRONT_RIGHT,
            CHANNEL_OUT_FRONT_CENTER,
            CHANNEL_OUT_LOW_FREQUENCY,
            CHANNEL_OUT_BACK_LEFT,
            CHANNEL_OUT_BACK_RIGHT,
            CHANNEL_OUT_FRONT_LEFT_OF_CENTER,
            CHANNEL_OUT_FRONT_RIGHT_OF_CENTER,
            CHANNEL_OUT_BACK_CENTER,
            CHANNEL_OUT_SIDE_LEFT,
            CHANNEL_OUT_SIDE_RIGHT,
        )

        fun bytesPerSample(pcmEncoding: Int): Int = when (pcmEncoding) {
            ENCODING_PCM_8BIT -> 1
            ENCODING_PCM_16BIT -> 2
            ENCODING_PCM_24BIT_PACKED -> 3
            ENCODING_PCM_32BIT, ENCODING_PCM_FLOAT -> 4
            else -> 2
        }

        fun decodePcmSample(buffer: ByteBuffer, pcmEncoding: Int): Float = when (pcmEncoding) {
            ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
            ENCODING_PCM_16BIT -> buffer.short.toFloat() / 32768f
            ENCODING_PCM_24BIT_PACKED -> {
                val b0 = buffer.get().toInt() and 0xFF
                val b1 = (buffer.get().toInt() and 0xFF) shl 8
                val b2 = buffer.get().toInt() shl 16
                (b0 or b1 or b2).toFloat() / 8388608f
            }
            ENCODING_PCM_32BIT -> (buffer.int.toDouble() / 2147483648.0).toFloat()
            ENCODING_PCM_FLOAT -> buffer.float
            else -> buffer.short.toFloat() / 32768f
        }

        /**
         * Converts a `WAVE_FORMAT_EXTENSIBLE` channel mask into the corresponding Android
         * `AudioFormat.CHANNEL_OUT_*` bitmask.
         */
        fun waveMaskToAndroidMask(waveChannelMask: Int): Int {
            if (waveChannelMask == 0) return 0
            var out = 0
            if ((waveChannelMask and 0x1) != 0) out = out or CHANNEL_OUT_FRONT_LEFT
            if ((waveChannelMask and 0x2) != 0) out = out or CHANNEL_OUT_FRONT_RIGHT
            if ((waveChannelMask and 0x4) != 0) out = out or CHANNEL_OUT_FRONT_CENTER
            if ((waveChannelMask and 0x8) != 0) out = out or CHANNEL_OUT_LOW_FREQUENCY
            if ((waveChannelMask and 0x10) != 0) out = out or CHANNEL_OUT_BACK_LEFT
            if ((waveChannelMask and 0x20) != 0) out = out or CHANNEL_OUT_BACK_RIGHT
            if ((waveChannelMask and 0x40) != 0) out = out or CHANNEL_OUT_FRONT_LEFT_OF_CENTER
            if ((waveChannelMask and 0x80) != 0) out = out or CHANNEL_OUT_FRONT_RIGHT_OF_CENTER
            if ((waveChannelMask and 0x100) != 0) out = out or CHANNEL_OUT_BACK_CENTER
            if ((waveChannelMask and 0x200) != 0) out = out or CHANNEL_OUT_SIDE_LEFT
            if ((waveChannelMask and 0x400) != 0) out = out or CHANNEL_OUT_SIDE_RIGHT
            return out
        }

        fun resolveRawChannelMap(sourceChannels: Int, androidChannelMask: Int = 0): IntArray {
            if (sourceChannels <= 0) return IntArray(0)

            // Handle explicit 7.1 surround masks (including 0x63FC alias)
            if (sourceChannels == NUM_71_CHANNELS &&
                (androidChannelMask == CHANNEL_OUT_7POINT1_SURROUND ||
                    androidChannelMask == CHANNEL_OUT_7POINT1_SURROUND_ALT)
            ) {
                return intArrayOf(IDX_FL, IDX_FR, IDX_FC, IDX_LFE, IDX_BL, IDX_BR, IDX_SL, IDX_SR)
            }

            if (androidChannelMask != 0 && androidChannelMask != CHANNEL_OUT_DEFAULT) {
                val mapped = IntArray(sourceChannels) { -1 }
                var ch = 0
                for (bit in ANDROID_MASK_ORDER) {
                    if ((androidChannelMask and bit) != 0 && ch < sourceChannels) {
                        mapped[ch] = when (bit) {
                            CHANNEL_OUT_FRONT_LEFT -> IDX_FL
                            CHANNEL_OUT_FRONT_RIGHT -> IDX_FR
                            CHANNEL_OUT_FRONT_CENTER -> IDX_FC
                            CHANNEL_OUT_LOW_FREQUENCY -> IDX_LFE
                            CHANNEL_OUT_BACK_LEFT -> IDX_BL
                            CHANNEL_OUT_BACK_RIGHT -> IDX_BR
                            CHANNEL_OUT_BACK_CENTER -> ROLE_BACK_CENTER
                            CHANNEL_OUT_SIDE_LEFT -> IDX_SL
                            CHANNEL_OUT_SIDE_RIGHT -> IDX_SR
                            else -> -1
                        }
                        ch++
                    }
                }
                if (mapped.any { it >= 0 || it == ROLE_BACK_CENTER }) return mapped
            }

            return when (sourceChannels) {
                1 -> intArrayOf(IDX_FC)
                2 -> intArrayOf(IDX_FL, IDX_FR)
                3 -> intArrayOf(IDX_FL, IDX_FR, IDX_FC)
                4 -> intArrayOf(IDX_FL, IDX_FR, IDX_BL, IDX_BR)
                5 -> intArrayOf(IDX_FL, IDX_FR, IDX_FC, IDX_BL, IDX_BR)
                6 -> intArrayOf(IDX_FL, IDX_FR, IDX_FC, IDX_LFE, IDX_BL, IDX_BR)
                7 -> intArrayOf(IDX_FL, IDX_FR, IDX_FC, IDX_LFE, IDX_BL, IDX_BR, IDX_SL)
                else -> IntArray(sourceChannels) { idx ->
                    if (idx < NUM_71_CHANNELS) idx else -1
                }
            }
        }
    }
}
