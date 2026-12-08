package com.example.soundshare.devenv.experiments.hrtf.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class WavReaderTest {

    @Test
    fun parses16BitPcmWithOddJunkChunk() {
        val sr = 48_000
        val samples = arrayOf(
            floatArrayOf(0f, 0.5f, -0.5f, -1.0f),
            floatArrayOf(0.25f, -0.25f, 0.75f, 0.0f),
        )
        val wavBytes = buildWav(
            sampleRate = sr,
            channels = samples,
            formatTag = WavReader.WAVE_FORMAT_PCM,
            bitsPerSample = 16,
            extraChunks = listOf("JUNK" to byteArrayOf(1, 2, 3, 4, 5)), // odd size -> tests pad byte
        )

        val decoded = WavReader.read(wavBytes)
        assertEquals(sr, decoded.sampleRate)
        assertEquals(2, decoded.channelCount)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(WavReader.WAVE_FORMAT_PCM, decoded.formatTag)
        assertEquals(4, decoded.frameCount)
        assertArrayEquals(samples[0], decoded.channels[0], 1e-4f)
        assertArrayEquals(samples[1], decoded.channels[1], 1e-4f)
    }

    @Test
    fun parses24BitPcm() {
        val sr = 44_100
        val samples = arrayOf(
            floatArrayOf(0f, 0.5f, -0.5f, -0.9999f),
            floatArrayOf(-0.125f, 0.875f, -0.75f, 0.125f),
        )
        val wavBytes = buildWav(
            sampleRate = sr,
            channels = samples,
            formatTag = WavReader.WAVE_FORMAT_PCM,
            bitsPerSample = 24,
        )

        val decoded = WavReader.read(wavBytes)
        assertEquals(sr, decoded.sampleRate)
        assertEquals(24, decoded.bitsPerSample)
        assertArrayEquals(samples[0], decoded.channels[0], 1e-5f)
        assertArrayEquals(samples[1], decoded.channels[1], 1e-5f)
    }

    @Test
    fun parses32BitPcm() {
        val samples = arrayOf(
            floatArrayOf(0f, 0.25f, -0.75f, 0.9999f),
        )
        val wavBytes = buildWav(
            sampleRate = 48_000,
            channels = samples,
            formatTag = WavReader.WAVE_FORMAT_PCM,
            bitsPerSample = 32,
        )

        val decoded = WavReader.read(wavBytes)
        assertEquals(32, decoded.bitsPerSample)
        assertArrayEquals(samples[0], decoded.channels[0], 1e-6f)
    }

    @Test
    fun parses32BitIeeeFloatSkippingFactAndPeakChunks() {
        val samples = arrayOf(
            floatArrayOf(0.125f, -0.375f, 0.625f),
            floatArrayOf(-0.5f, 0.25f, -0.125f),
        )
        val wavBytes = buildWav(
            sampleRate = 96_000,
            channels = samples,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
            extraChunks = listOf(
                "fact" to ByteArray(4),
                "PEAK" to ByteArray(24),
                "LIST" to ByteArray(11),
            ),
        )

        val decoded = WavReader.read(wavBytes)
        assertEquals(96_000, decoded.sampleRate)
        assertEquals(WavReader.WAVE_FORMAT_IEEE_FLOAT, decoded.formatTag)
        assertArrayEquals(samples[0], decoded.channels[0], 1e-7f)
        assertArrayEquals(samples[1], decoded.channels[1], 1e-7f)
    }

    @Test
    fun parsesWaveFormatExtensible14ChannelPcmAndFloat() {
        val chCount = 14
        val frames = 16
        val channels = Array(chCount) { ch ->
            FloatArray(frames) { f -> if (f == 0) (ch + 1) / 20f else 0f }
        }

        val extensiblePcm = buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_EXTENSIBLE,
            bitsPerSample = 32,
            extensibleSubFormat = WavReader.WAVE_FORMAT_PCM,
            validBitsPerSample = 24,
        )
        val decodedPcm = WavReader.read(extensiblePcm)
        assertEquals(14, decodedPcm.channelCount)
        assertEquals(WavReader.WAVE_FORMAT_EXTENSIBLE, decodedPcm.formatTag)
        assertEquals(WavReader.WAVE_FORMAT_PCM, decodedPcm.effectiveFormatTag)
        assertEquals(24, decodedPcm.validBitsPerSample)
        for (ch in 0 until chCount) {
            assertArrayEquals(channels[ch], decodedPcm.channels[ch], 1e-6f)
        }

        val extensibleFloat = buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_EXTENSIBLE,
            bitsPerSample = 32,
            extensibleSubFormat = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            validBitsPerSample = 32,
        )
        val decodedFloat = WavReader.read(extensibleFloat)
        assertEquals(WavReader.WAVE_FORMAT_EXTENSIBLE, decodedFloat.formatTag)
        assertEquals(WavReader.WAVE_FORMAT_IEEE_FLOAT, decodedFloat.effectiveFormatTag)
        for (ch in 0 until chCount) {
            assertArrayEquals(channels[ch], decodedFloat.channels[ch], 1e-7f)
        }
    }

    @Test
    fun rejectsFilesExceedingDurationLimit() {
        val sr = 48_000
        val tooLong = arrayOf(FloatArray(sr * 2 + 100)) // > 2.0 s
        val wavBytes = buildWav(
            sampleRate = sr,
            channels = tooLong,
            formatTag = WavReader.WAVE_FORMAT_PCM,
            bitsPerSample = 16,
        )

        try {
            WavReader.read(wavBytes)
            fail("Expected WavParseException for >2s duration")
        } catch (e: WavParseException) {
            assertEquals(WavParseException.Reason.DURATION_EXCEEDED, e.reason)
        }

        // Configurable maxDurationSeconds allows reading longer WAVs when explicitly permitted.
        val permitted = WavReader.read(wavBytes, maxDurationSeconds = 5.0)
        assertEquals(sr * 2 + 100, permitted.frameCount)
    }

    @Test
    fun rejectsFilesExceedingChannelLimit() {
        val tooManyChannels = Array(33) { FloatArray(8) }
        val wavBytes = buildWav(
            sampleRate = 48_000,
            channels = tooManyChannels,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        try {
            WavReader.read(wavBytes)
            fail("Expected WavParseException for >32 channels")
        } catch (e: WavParseException) {
            assertEquals(WavParseException.Reason.TOO_MANY_CHANNELS, e.reason)
        }
    }

    @Test
    fun rejectsNonFiniteFloatSamples() {
        val samples = arrayOf(floatArrayOf(0.1f, Float.NaN, 0.2f))
        val wavBytes = buildWav(
            sampleRate = 48_000,
            channels = samples,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        try {
            WavReader.read(wavBytes)
            fail("Expected WavParseException for NaN sample")
        } catch (e: WavParseException) {
            assertEquals(WavParseException.Reason.NON_FINITE_SAMPLE, e.reason)
        }
    }

    @Test
    fun rejectsInvalidHeader() {
        try {
            WavReader.read("NOT_A_WAV_FILE".toByteArray())
            fail("Expected WavParseException")
        } catch (e: WavParseException) {
            assertEquals(WavParseException.Reason.INVALID_HEADER, e.reason)
            assertTrue(abs(1) == 1)
        }
    }

    companion object {
        fun buildWav(
            sampleRate: Int,
            channels: Array<FloatArray>,
            formatTag: Int,
            bitsPerSample: Int,
            extensibleSubFormat: Int = WavReader.WAVE_FORMAT_PCM,
            validBitsPerSample: Int = bitsPerSample,
            extraChunks: List<Pair<String, ByteArray>> = emptyList(),
        ): ByteArray {
            val chCount = channels.size
            val frames = channels[0].size
            val bytesPerSample = bitsPerSample / 8
            val blockAlign = chCount * bytesPerSample
            val byteRate = sampleRate * blockAlign

            val fmtPayload = if (formatTag == WavReader.WAVE_FORMAT_EXTENSIBLE) {
                ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putShort(formatTag.toShort())
                    putShort(chCount.toShort())
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(blockAlign.toShort())
                    putShort(bitsPerSample.toShort())
                    putShort(22.toShort())
                    putShort(validBitsPerSample.toShort())
                    putInt(0) // dwChannelMask
                    // KSDATAFORMAT_SUBTYPE GUID: first 4 bytes = subformat, then 0000-0010-8000-00aa00389b71
                    putInt(extensibleSubFormat)
                    putShort(0x0000)
                    putShort(0x0010)
                    put(byteArrayOf(0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71))
                }.array()
            } else {
                ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putShort(formatTag.toShort())
                    putShort(chCount.toShort())
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(blockAlign.toShort())
                    putShort(bitsPerSample.toShort())
                }.array()
            }

            val effectiveTag = if (formatTag == WavReader.WAVE_FORMAT_EXTENSIBLE) extensibleSubFormat else formatTag
            val dataBuffer = ByteBuffer.allocate(frames * blockAlign).order(ByteOrder.LITTLE_ENDIAN)
            for (f in 0 until frames) {
                for (c in 0 until chCount) {
                    val v = channels[c][f]
                    when (effectiveTag) {
                        WavReader.WAVE_FORMAT_PCM -> when (bitsPerSample) {
                            16 -> {
                                val s = (v * 32768.0).toInt().coerceIn(-32768, 32767)
                                dataBuffer.putShort(s.toShort())
                            }
                            24 -> {
                                val s = (v * 8388608.0).toInt().coerceIn(-8388608, 8388607)
                                dataBuffer.put((s and 0xFF).toByte())
                                dataBuffer.put(((s ushr 8) and 0xFF).toByte())
                                dataBuffer.put(((s ushr 16) and 0xFF).toByte())
                            }
                            32 -> {
                                val s = (v.toDouble() * 2147483648.0).toLong()
                                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                                dataBuffer.putInt(s)
                            }
                        }
                        WavReader.WAVE_FORMAT_IEEE_FLOAT -> dataBuffer.putInt(v.toRawBits())
                    }
                }
            }
            val dataPayload = dataBuffer.array()

            val body = ByteArrayOutputStream()
            fun writeChunk(id: String, payload: ByteArray) {
                body.write(id.toByteArray(Charsets.US_ASCII))
                body.write(
                    ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).array()
                )
                body.write(payload)
                if (payload.size % 2 == 1) body.write(0)
            }

            writeChunk("fmt ", fmtPayload)
            for ((chunkId, chunkBytes) in extraChunks) {
                writeChunk(chunkId, chunkBytes)
            }
            writeChunk("data", dataPayload)

            val bodyBytes = body.toByteArray()
            val out = ByteArrayOutputStream()
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + bodyBytes.size).array())
            out.write("WAVE".toByteArray(Charsets.US_ASCII))
            out.write(bodyBytes)
            return out.toByteArray()
        }
    }
}
