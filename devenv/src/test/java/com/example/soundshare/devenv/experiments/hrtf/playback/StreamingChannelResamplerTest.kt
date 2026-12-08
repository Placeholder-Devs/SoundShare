package com.example.soundshare.devenv.experiments.hrtf.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class StreamingChannelResamplerTest {

    @Test
    fun passthroughAt48kHz_isSampleExact() {
        val resampler = StreamingChannelResampler(48_000, 48_000)
        assertTrue(resampler.isPassthrough)

        val inFrame = FloatArray(8) { ch -> (ch + 1) * 0.1f }
        val outFrame = FloatArray(8)
        resampler.pushInputFrame(inFrame)
        assertTrue(resampler.canProduceOutput())
        resampler.popOutputFrame(outFrame)
        for (ch in 0 until 8) {
            assertEquals(inFrame[ch], outFrame[ch], 0f)
        }
    }

    @Test
    fun resamples44100To48000_continuousSineHasZeroBoundaryClicksAndExactFrequency() {
        verifyContinuousSineResampling(sourceRate = 44_100, freqHz = 1000.0)
    }

    @Test
    fun resamples96000To48000_continuousSineHasZeroBoundaryClicksAndExactFrequency() {
        verifyContinuousSineResampling(sourceRate = 96_000, freqHz = 1000.0)
    }

    @Test
    fun resamples32000To48000_continuousSineHasZeroBoundaryClicksAndExactFrequency() {
        verifyContinuousSineResampling(sourceRate = 32_000, freqHz = 800.0)
    }

    private fun verifyContinuousSineResampling(sourceRate: Int, freqHz: Double) {
        val targetRate = 48_000
        val resampler = StreamingChannelResampler(sourceRate, targetRate)
        assertFalse(resampler.isPassthrough)

        val blockSize = 256
        val numBlocks = 12
        val totalOutputNeeded = blockSize * numBlocks
        val allOutputs = Array(8) { FloatArray(totalOutputNeeded) }
        val blockBuf = Array(8) { FloatArray(blockSize) }
        val inFrame = FloatArray(8)

        var inSampleIdx = 0L
        var producedTotal = 0
        for (blk in 0 until numBlocks) {
            var producedInBlock = 0
            while (producedInBlock < blockSize) {
                while (!resampler.canProduceOutput()) {
                    val v = (0.7 * sin(2.0 * PI * freqHz * inSampleIdx / sourceRate.toDouble())).toFloat()
                    for (ch in 0 until 8) {
                        inFrame[ch] = if (ch % 2 == 0) v else -v
                    }
                    resampler.pushInputFrame(inFrame)
                    inSampleIdx++
                }
                resampler.popOutputFrame(blockBuf, producedInBlock)
                producedInBlock++
            }
            for (ch in 0 until 8) {
                System.arraycopy(blockBuf[ch], 0, allOutputs[ch], producedTotal, blockSize)
            }
            producedTotal += blockSize
        }

        // Skip initial filter edge transient (first 64 samples), then verify smooth continuity
        // across every sample AND every 256-sample block boundary (no clicks / step jumps).
        val maxExpectedStep = (0.7 * 2.0 * PI * freqHz / targetRate.toDouble()) * 1.15
        val ch0 = allOutputs[0]
        for (i in 64 until totalOutputNeeded) {
            assertTrue(ch0[i].isFinite())
            val diff = abs(ch0[i] - ch0[i - 1])
            assertTrue(
                "Discontinuity at sample $i (sourceRate=$sourceRate): diff=$diff > $maxExpectedStep",
                diff <= maxExpectedStep,
            )
            // Opposite-polarity channels remain exact mirrors
            assertEquals(-ch0[i], allOutputs[1][i], 1e-5f)
        }

        // Verify steady-state frequency & amplitude by correlating with sin/cos at freqHz @ 48 kHz
        val start = 256
        val evalLen = totalOutputNeeded - start
        var sumSin = 0.0
        var sumCos = 0.0
        var sumSq = 0.0
        for (i in start until totalOutputNeeded) {
            val angle = 2.0 * PI * freqHz * i / targetRate.toDouble()
            val y = ch0[i].toDouble()
            sumSin += y * sin(angle)
            sumCos += y * cos(angle)
            sumSq += y * y
        }
        val rmsMeasured = sqrt(sumSq / evalLen)
        val toneMagnitude = 2.0 * sqrt(sumSin * sumSin + sumCos * sumCos) / evalLen
        val expectedAmplitude = 0.7
        assertEquals(expectedAmplitude / sqrt(2.0), rmsMeasured, 0.03)
        assertEquals(expectedAmplitude, toneMagnitude, 0.03)
    }
}
