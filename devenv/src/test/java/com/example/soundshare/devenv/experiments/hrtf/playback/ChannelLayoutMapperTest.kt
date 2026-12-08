package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChannelLayoutMapperTest {

    @Test
    fun surround71_passthroughOrderPreservedForDefaultAndChannelMasks() {
        val masks = intArrayOf(
            0,
            ChannelLayoutMapper.CHANNEL_OUT_7POINT1_SURROUND,
            ChannelLayoutMapper.CHANNEL_OUT_7POINT1_SURROUND_ALT,
        )
        val input = floatArrayOf(0.11f, -0.22f, 0.33f, -0.44f, 0.55f, -0.66f, 0.77f, -0.88f)
        val out = FloatArray(8)

        for (mask in masks) {
            val mapper = ChannelLayoutMapper(
                sourceChannels = 8,
                androidChannelMask = mask,
                initialSurround51Mapping = Surround51Mapping.DUAL_SPREAD,
            )
            assertFalse(mapper.isSurround51Or50)
            mapper.mapFrame(input, out)
            assertArrayEquals("mask=0x${mask.toString(16)}", input, out, 1e-6f)

            // Changing Surround51Mapping must never alter native 7.1 channels
            mapper.setSurround51Mapping(Surround51Mapping.SIDE_ONLY)
            mapper.mapFrame(input, out)
            assertArrayEquals(input, out, 1e-6f)
        }
    }

    @Test
    fun androidChannelMask_distinguishes51BackVs51SideInRawMaskMode() {
        val backMapper = ChannelLayoutMapper(
            sourceChannels = 6,
            androidChannelMask = ChannelLayoutMapper.CHANNEL_OUT_5POINT1,
            initialSurround51Mapping = null,
        )
        val sideMapper = ChannelLayoutMapper(
            sourceChannels = 6,
            androidChannelMask = ChannelLayoutMapper.CHANNEL_OUT_5POINT1_SIDE,
            initialSurround51Mapping = null,
        )

        val input = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.8f, -0.6f)
        val outBack = FloatArray(8)
        val outSide = FloatArray(8)

        backMapper.mapFrame(input, outBack)
        sideMapper.mapFrame(input, outSide)

        assertEquals(0.8f, outBack[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(-0.6f, outBack[Speaker71.BR.channelIndex], 1e-6f)
        assertEquals(0f, outBack[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(0f, outBack[Speaker71.SR.channelIndex], 1e-6f)

        assertEquals(0.8f, outSide[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(-0.6f, outSide[Speaker71.SR.channelIndex], 1e-6f)
        assertEquals(0f, outSide[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(0f, outSide[Speaker71.BR.channelIndex], 1e-6f)
    }

    @Test
    fun surround51_dualSpread_sideOnly_andBackOnly_switchDynamicallyAndConserveEnergy() {
        val mapper = ChannelLayoutMapper(
            sourceChannels = 6,
            androidChannelMask = ChannelLayoutMapper.CHANNEL_OUT_5POINT1,
            initialSurround51Mapping = Surround51Mapping.DUAL_SPREAD,
        )
        assertTrue(mapper.isSurround51Or50)

        val ls = 0.8f
        val rs = -0.6f
        val input = floatArrayOf(0.1f, -0.1f, 0.25f, 0.05f, ls, rs)
        val out = FloatArray(8)

        // DUAL_SPREAD: -3 dB (0.70710677f) split & energy conserved
        mapper.mapFrame(input, out)
        val expectedSplit = 0.70710677f
        assertEquals(0.1f, out[Speaker71.FL.channelIndex], 1e-6f)
        assertEquals(-0.1f, out[Speaker71.FR.channelIndex], 1e-6f)
        assertEquals(0.25f, out[Speaker71.FC.channelIndex], 1e-6f)
        assertEquals(0.05f, out[Speaker71.LFE.channelIndex], 1e-6f)
        assertEquals(ls * expectedSplit, out[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(ls * expectedSplit, out[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(rs * expectedSplit, out[Speaker71.SR.channelIndex], 1e-6f)
        assertEquals(rs * expectedSplit, out[Speaker71.BR.channelIndex], 1e-6f)

        val leftSurroundEnergy = out[Speaker71.SL.channelIndex] * out[Speaker71.SL.channelIndex] +
            out[Speaker71.BL.channelIndex] * out[Speaker71.BL.channelIndex]
        val rightSurroundEnergy = out[Speaker71.SR.channelIndex] * out[Speaker71.SR.channelIndex] +
            out[Speaker71.BR.channelIndex] * out[Speaker71.BR.channelIndex]
        assertEquals(ls * ls, leftSurroundEnergy, 1e-5f)
        assertEquals(rs * rs, rightSurroundEnergy, 1e-5f)

        // SIDE_ONLY
        mapper.setSurround51Mapping(Surround51Mapping.SIDE_ONLY)
        mapper.mapFrame(input, out)
        assertEquals(ls, out[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(rs, out[Speaker71.SR.channelIndex], 1e-6f)
        assertEquals(0f, out[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(0f, out[Speaker71.BR.channelIndex], 1e-6f)

        // BACK_ONLY
        mapper.setSurround51Mapping(Surround51Mapping.BACK_ONLY)
        mapper.mapFrame(input, out)
        assertEquals(ls, out[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(rs, out[Speaker71.BR.channelIndex], 1e-6f)
        assertEquals(0f, out[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(0f, out[Speaker71.SR.channelIndex], 1e-6f)
    }

    @Test
    fun lowerAndIntermediateChannelCounts_mapCleanly() {
        val out = FloatArray(8)

        // 1ch -> FC
        ChannelLayoutMapper(1).mapFrame(floatArrayOf(0.5f), out)
        assertEquals(0.5f, out[Speaker71.FC.channelIndex], 1e-6f)
        assertEquals(0f, out[Speaker71.FL.channelIndex], 1e-6f)

        // 2ch -> FL, FR
        ChannelLayoutMapper(2).mapFrame(floatArrayOf(0.2f, -0.3f), out)
        assertEquals(0.2f, out[Speaker71.FL.channelIndex], 1e-6f)
        assertEquals(-0.3f, out[Speaker71.FR.channelIndex], 1e-6f)

        // 3ch -> FL, FR, FC
        ChannelLayoutMapper(3).mapFrame(floatArrayOf(0.2f, -0.3f, 0.4f), out)
        assertEquals(0.4f, out[Speaker71.FC.channelIndex], 1e-6f)

        // 4ch -> FL, FR, BL, BR
        ChannelLayoutMapper(4).mapFrame(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), out)
        assertEquals(0.3f, out[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(0.4f, out[Speaker71.BR.channelIndex], 1e-6f)

        // 5ch (5.0) -> applies Surround51Mapping DUAL_SPREAD
        ChannelLayoutMapper(5, initialSurround51Mapping = Surround51Mapping.DUAL_SPREAD)
            .mapFrame(floatArrayOf(0.1f, 0.2f, 0.3f, 0.5f, -0.5f), out)
        assertEquals(0.5f * 0.70710677f, out[Speaker71.SL.channelIndex], 1e-6f)
        assertEquals(0.5f * 0.70710677f, out[Speaker71.BL.channelIndex], 1e-6f)

        // 7ch (6.1 with BACK_CENTER mask) -> BC splits -3dB into BL + BR
        ChannelLayoutMapper(7, androidChannelMask = ChannelLayoutMapper.CHANNEL_OUT_6POINT1)
            .mapFrame(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0.6f), out)
        assertEquals(0.6f * 0.70710677f, out[Speaker71.BL.channelIndex], 1e-6f)
        assertEquals(0.6f * 0.70710677f, out[Speaker71.BR.channelIndex], 1e-6f)
    }

    @Test
    fun decodeAndMapFrame_supportsAllPcmEncodings() {
        val mapper = ChannelLayoutMapper(2)
        val out = FloatArray(8)

        // 8-bit unsigned PCM: 192 -> (192-128)/128 = 0.5, 64 -> -0.5
        val buf8 = ByteBuffer.wrap(byteArrayOf(192.toByte(), 64.toByte()))
        mapper.decodeAndMapFrame(buf8, ChannelLayoutMapper.ENCODING_PCM_8BIT, out)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[1], 1e-4f)

        // 16-bit signed LE PCM
        val buf16 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(16384)
            .putShort(-16384)
            .apply { rewind() }
        mapper.decodeAndMapFrame(buf16, ChannelLayoutMapper.ENCODING_PCM_16BIT, out)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[1], 1e-4f)

        // 24-bit packed LE PCM
        val pos24 = 4194304 // 0.5 * 8388608
        val neg24 = -4194304
        val buf24 = ByteBuffer.wrap(
            byteArrayOf(
                (pos24 and 0xFF).toByte(),
                ((pos24 ushr 8) and 0xFF).toByte(),
                ((pos24 ushr 16) and 0xFF).toByte(),
                (neg24 and 0xFF).toByte(),
                ((neg24 ushr 8) and 0xFF).toByte(),
                ((neg24 ushr 16) and 0xFF).toByte(),
            ),
        )
        mapper.decodeAndMapFrame(buf24, ChannelLayoutMapper.ENCODING_PCM_24BIT_PACKED, out)
        assertEquals(0.5f, out[0], 1e-5f)
        assertEquals(-0.5f, out[1], 1e-5f)

        // 32-bit signed LE PCM
        val buf32 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1073741824)
            .putInt(-1073741824)
            .apply { rewind() }
        mapper.decodeAndMapFrame(buf32, ChannelLayoutMapper.ENCODING_PCM_32BIT, out)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(-0.5f, out[1], 1e-6f)

        // 32-bit IEEE float LE
        val bufFloat = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.25f)
            .putFloat(-0.75f)
            .apply { rewind() }
        mapper.decodeAndMapFrame(bufFloat, ChannelLayoutMapper.ENCODING_PCM_FLOAT, out)
        assertEquals(0.25f, out[0], 1e-6f)
        assertEquals(-0.75f, out[1], 1e-6f)
    }
}
