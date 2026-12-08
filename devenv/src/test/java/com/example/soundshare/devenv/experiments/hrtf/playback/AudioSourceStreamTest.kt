package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class AudioSourceStreamTest {

    private fun buildWav(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        isFloat: Boolean,
        frameCount: Int,
        includeJunkChunk: Boolean = false,
        sampleFn: (frame: Int, ch: Int) -> Float,
    ): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val blockAlign = channels * bytesPerSample
        val dataSize = frameCount * blockAlign

        val dataOut = ByteArrayOutputStream(dataSize)
        for (f in 0 until frameCount) {
            for (ch in 0 until channels) {
                val s = sampleFn(f, ch).coerceIn(-1f, 1f)
                if (isFloat) {
                    val bits = s.toBits()
                    dataOut.write(bits and 0xFF)
                    dataOut.write((bits ushr 8) and 0xFF)
                    dataOut.write((bits ushr 16) and 0xFF)
                    dataOut.write((bits ushr 24) and 0xFF)
                } else {
                    when (bitsPerSample) {
                        16 -> {
                            val v = (s * 32767f).roundToInt().coerceIn(-32768, 32767)
                            dataOut.write(v and 0xFF)
                            dataOut.write((v ushr 8) and 0xFF)
                        }
                        24 -> {
                            val v = (s * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                            dataOut.write(v and 0xFF)
                            dataOut.write((v ushr 8) and 0xFF)
                            dataOut.write((v ushr 16) and 0xFF)
                        }
                        32 -> {
                            val v = (s.toDouble() * 2147483647.0).roundToInt()
                            dataOut.write(v and 0xFF)
                            dataOut.write((v ushr 8) and 0xFF)
                            dataOut.write((v ushr 16) and 0xFF)
                            dataOut.write((v ushr 24) and 0xFF)
                        }
                    }
                }
            }
        }
        val pcmBytes = dataOut.toByteArray()

        val junkChunkSize = if (includeJunkChunk) 5 else 0 // odd size tests RIFF pad byte
        val junkTotal = if (includeJunkChunk) 8 + junkChunkSize + 1 else 0
        val fmtChunkSize = 16
        val riffSize = 4 + (8 + fmtChunkSize) + junkTotal + (8 + pcmBytes.size)

        val out = ByteArrayOutputStream(riffSize + 8)
        fun writeAscii(s: String) = s.forEach { out.write(it.code) }
        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeU32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        writeAscii("RIFF")
        writeU32(riffSize)
        writeAscii("WAVE")

        writeAscii("fmt ")
        writeU32(fmtChunkSize)
        writeU16(if (isFloat) 3 else 1)
        writeU16(channels)
        writeU32(sampleRate)
        writeU32(sampleRate * blockAlign)
        writeU16(blockAlign)
        writeU16(bitsPerSample)

        if (includeJunkChunk) {
            writeAscii("JUNK")
            writeU32(junkChunkSize)
            repeat(junkChunkSize) { out.write(0x42) }
            out.write(0) // RIFF 16-bit alignment pad byte
        }

        writeAscii("data")
        writeU32(pcmBytes.size)
        out.write(pcmBytes)
        return out.toByteArray()
    }

    private fun rms(samples: FloatArray, count: Int): Double {
        var s = 0.0
        for (i in 0 until count) s += samples[i].toDouble() * samples[i].toDouble()
        return sqrt(s / count)
    }

    @Test
    fun stereo24BitWithJunkChunk_mapsToFlFrAndLoopsCleanly() {
        val frames = 480
        val wav = buildWav(
            sampleRate = 48_000,
            channels = 2,
            bitsPerSample = 24,
            isFloat = false,
            frameCount = frames,
            includeJunkChunk = true,
        ) { f, ch ->
            val freq = if (ch == 0) 400.0 else 800.0
            0.5f * sin(2.0 * PI * freq * f / 48_000.0).toFloat()
        }

        val stream = AudioSourceStream.fromBytes(wav, "stereo24.wav")
        assertEquals(48_000, stream.sampleRate)
        assertEquals(2, stream.channelCount)

        val outputs = Array(8) { FloatArray(256) }
        // Read 4 blocks (1024 frames > 480 file length -> crosses EOF loop twice)
        repeat(4) {
            val mask = stream.readBlock(outputs, 256)
            assertEquals(Speaker71.FL.maskBit or Speaker71.FR.maskBit, mask)
            assertTrue(rms(outputs[0], 256) > 0.25)
            assertTrue(rms(outputs[1], 256) > 0.25)
            for (ch in 2 until 8) {
                assertEquals(0.0, rms(outputs[ch], 256), 0.0)
            }
        }
        stream.close()
    }

    @Test
    fun smpte6ChannelFloat32_mapsToFlFrFcLfeBlBr() {
        val wav = buildWav(
            sampleRate = 48_000,
            channels = 6,
            bitsPerSample = 32,
            isFloat = true,
            frameCount = 512,
        ) { f, ch ->
            // Put energy ONLY on ch 4 (BL) and ch 2 (FC)
            if (ch == 2 || ch == 4) {
                0.4f * sin(2.0 * PI * 300.0 * f / 48_000.0).toFloat()
            } else {
                0f
            }
        }

        val stream = AudioSourceStream.fromBytes(wav, "surround51.wav")
        assertEquals(6, stream.channelCount)
        val outputs = Array(8) { FloatArray(256) }
        val mask = stream.readBlock(outputs, 256)

        assertEquals(Speaker71.FC.maskBit or Speaker71.BL.maskBit, mask)
        assertTrue(rms(outputs[Speaker71.FC.channelIndex], 256) > 0.2)
        assertTrue(rms(outputs[Speaker71.BL.channelIndex], 256) > 0.2)
        assertEquals(0.0, rms(outputs[Speaker71.SL.channelIndex], 256), 0.0)
        assertEquals(0.0, rms(outputs[Speaker71.SR.channelIndex], 256), 0.0)
        stream.close()
    }

    @Test
    fun resamples44100To48000WithFiniteOutputAndSupportsPingOverlay() {
        val wav = buildWav(
            sampleRate = 44_100,
            channels = 8,
            bitsPerSample = 16,
            isFloat = false,
            frameCount = 4410,
        ) { f, ch ->
            if (ch == Speaker71.FL.channelIndex) {
                0.5f * sin(2.0 * PI * 1000.0 * f / 44_100.0).toFloat()
            } else {
                0f
            }
        }

        val stream = AudioSourceStream.fromBytes(wav, "music_44k_71.wav")
        val outputs = Array(8) { FloatArray(256) }
        val mask1 = stream.readBlock(outputs, 256)
        assertEquals(Speaker71.FL.maskBit, mask1)
        assertTrue(rms(outputs[Speaker71.FL.channelIndex], 256) > 0.2)
        for (i in 0 until 256) {
            assertTrue(abs(outputs[Speaker71.FL.channelIndex][i]) <= 1.0f)
        }

        // Trigger ping overlay on SR while FL file continues playing
        stream.triggerSpeakerPing(Speaker71.SR)
        val mask2 = stream.readBlock(outputs, 256)
        assertTrue((mask2 and Speaker71.FL.maskBit) != 0)
        assertTrue((mask2 and Speaker71.SR.maskBit) != 0)
        assertTrue(rms(outputs[Speaker71.SR.channelIndex], 256) > 0.01)
        stream.close()
    }

    @Test
    fun seekToMs_loopingFalse_andSurround51Mapping_workOnWavStream() {
        // 1 second of 5.1 48kHz audio: first 0.5s has FC only, second 0.5s has Ls/Rs only
        val totalFrames = 48_000
        val wav = buildWav(
            sampleRate = 48_000,
            channels = 6,
            bitsPerSample = 16,
            isFloat = false,
            frameCount = totalFrames,
        ) { f, ch ->
            if (f < 24_000) {
                if (ch == 2) 0.5f else 0f
            } else {
                if (ch == 4 || ch == 5) 0.6f else 0f
            }
        }

        val stream = AudioSourceStream.fromBytes(wav, "seek51.wav")
        assertEquals(1000L, stream.durationMs)
        assertEquals(0L, stream.positionMs)

        stream.setSurround51Mapping(Surround51Mapping.DUAL_SPREAD)
        stream.setLooping(false)

        // Seek to 600 ms (second half: Ls + Rs)
        stream.seekToMs(600L)
        assertEquals(600L, stream.positionMs)

        val outputs = Array(8) { FloatArray(256) }
        val maskDual = stream.readBlock(outputs, 256)
        val expectedMaskDual = Speaker71.BL.maskBit or Speaker71.BR.maskBit or
            Speaker71.SL.maskBit or Speaker71.SR.maskBit
        assertEquals(expectedMaskDual, maskDual)
        assertEquals(0.6f * 0.70710677f, outputs[Speaker71.SL.channelIndex][0], 1e-3f)
        assertEquals(0.6f * 0.70710677f, outputs[Speaker71.BL.channelIndex][0], 1e-3f)

        // Switch dynamically to SIDE_ONLY
        stream.setSurround51Mapping(Surround51Mapping.SIDE_ONLY)
        val maskSide = stream.readBlock(outputs, 256)
        assertEquals(Speaker71.SL.maskBit or Speaker71.SR.maskBit, maskSide)

        // Seek near end and read past EOF with looping=false -> outputs silence at EOF
        stream.seekToMs(995L)
        stream.readBlock(outputs, 256) // 240 frames left -> finishes at 1000ms
        val maskAfterEof = stream.readBlock(outputs, 256)
        assertEquals(0, maskAfterEof)
        assertEquals(1000L, stream.positionMs)
        assertEquals(0.0, rms(outputs[Speaker71.SL.channelIndex], 256), 0.0)
        stream.close()
    }
}
