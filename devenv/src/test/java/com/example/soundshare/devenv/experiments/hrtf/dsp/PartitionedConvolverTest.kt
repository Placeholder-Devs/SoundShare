package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class PartitionedConvolverTest {

    @Test
    fun matchesNaiveTimeDomainConvolutionAcross1024SampleMultiPartitionImpulses() {
        val blockSize = 256
        val irLen = 1024 // 4 partitions
        val numBlocks = 8
        val totalSamples = blockSize * numBlocks
        val rng = Random(77)

        val leftIrs = mutableMapOf<Speaker71, FloatArray>()
        val rightIrs = mutableMapOf<Speaker71, FloatArray>()
        val inputs = Array(8) { FloatArray(totalSamples) }

        for (sp in Speaker71.DIRECTIONAL) {
            leftIrs[sp] = FloatArray(irLen) { i ->
                ((rng.nextFloat() * 2f - 1f) * (1f - i / irLen.toFloat())) * 0.25f
            }
            rightIrs[sp] = FloatArray(irLen) { i ->
                ((rng.nextFloat() * 2f - 1f) * (1f - i / irLen.toFloat())) * 0.25f
            }
            val ch = inputs[sp.channelIndex]
            for (n in 0 until (blockSize * 4)) { // 4 blocks of signal + 4 blocks of tail
                ch[n] = (rng.nextFloat() * 2f - 1f) * 0.4f
            }
        }

        val pack = HrirPack(
            id = "test-1024",
            name = "Test 1024",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = irLen,
            isBundled = false,
            leftEarFilters = leftIrs,
            rightEarFilters = rightIrs,
        )

        val convolver = PartitionedConvolver(blockSize = blockSize)
        convolver.loadPack(pack)
        assertEquals(4, convolver.activePartitions)

        // Naive reference convolution across all 7 directional speakers
        val refLeft = FloatArray(totalSamples)
        val refRight = FloatArray(totalSamples)
        for (sp in Speaker71.DIRECTIONAL) {
            val x = inputs[sp.channelIndex]
            val hl = leftIrs[sp]!!
            val hr = rightIrs[sp]!!
            for (n in 0 until totalSamples) {
                var accL = 0.0
                var accR = 0.0
                val kMax = minOf(n, irLen - 1)
                for (k in 0..kMax) {
                    val xv = x[n - k].toDouble()
                    accL += xv * hl[k].toDouble()
                    accR += xv * hr[k].toDouble()
                }
                refLeft[n] += accL.toFloat()
                refRight[n] += accR.toFloat()
            }
        }

        val blockInputs = Array(8) { FloatArray(blockSize) }
        val blockOutL = FloatArray(blockSize)
        val blockOutR = FloatArray(blockSize)
        val actualLeft = FloatArray(totalSamples)
        val actualRight = FloatArray(totalSamples)

        for (b in 0 until numBlocks) {
            val off = b * blockSize
            for (ch in 0 until 8) {
                inputs[ch].copyInto(blockInputs[ch], 0, off, off + blockSize)
            }
            convolver.processBlock(blockInputs, blockOutL, blockOutR, blockSize)
            blockOutL.copyInto(actualLeft, off)
            blockOutR.copyInto(actualRight, off)
        }

        var maxErr = 0f
        for (i in 0 until totalSamples) {
            val errL = abs(actualLeft[i] - refLeft[i])
            val errR = abs(actualRight[i] - refRight[i])
            if (errL > maxErr) maxErr = errL
            if (errR > maxErr) maxErr = errR
        }
        assertTrue("Max convolution error $maxErr exceeded 1e-4", maxErr < 1e-4f)
    }

    @Test
    fun diracDeltaHrirProducesExactPassthrough() {
        val blockSize = 256
        val irLen = 512
        val leftIrs = Speaker71.DIRECTIONAL.associateWith { sp ->
            FloatArray(irLen).also { if (sp == Speaker71.FL) it[0] = 1f }
        }
        val rightIrs = Speaker71.DIRECTIONAL.associateWith { sp ->
            FloatArray(irLen).also { if (sp == Speaker71.FR) it[0] = 1f }
        }
        val pack = HrirPack(
            id = "dirac",
            name = "Dirac",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = irLen,
            isBundled = false,
            leftEarFilters = leftIrs,
            rightEarFilters = rightIrs,
        )

        val convolver = PartitionedConvolver(blockSize = blockSize)
        convolver.loadPack(pack)

        val rng = Random(5)
        val inputs = Array(8) { FloatArray(blockSize) }
        for (i in 0 until blockSize) {
            inputs[Speaker71.FL.channelIndex][i] = rng.nextFloat() * 2f - 1f
            inputs[Speaker71.FR.channelIndex][i] = rng.nextFloat() * 2f - 1f
        }

        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)
        convolver.processBlock(inputs, outL, outR, blockSize)

        for (i in 0 until blockSize) {
            assertEquals(inputs[Speaker71.FL.channelIndex][i], outL[i], 1e-5f)
            assertEquals(inputs[Speaker71.FR.channelIndex][i], outR[i], 1e-5f)
        }
    }

    @Test
    fun arbitraryImpulseLengthAndResetWorkCleanly() {
        val blockSize = 256
        val irLen = 700 // non-multiple of 256 (3 partitions)
        val rng = Random(11)
        val flLeft = FloatArray(irLen) { (rng.nextFloat() * 2f - 1f) * 0.3f }
        val leftIrs = Speaker71.DIRECTIONAL.associateWith { sp ->
            if (sp == Speaker71.FL) flLeft else FloatArray(irLen)
        }
        val rightIrs = Speaker71.DIRECTIONAL.associateWith { FloatArray(irLen) }
        val pack = HrirPack(
            id = "len-700",
            name = "Len 700",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = irLen,
            isBundled = false,
            leftEarFilters = leftIrs,
            rightEarFilters = rightIrs,
        )

        val convolver = PartitionedConvolver(blockSize = blockSize)
        convolver.loadPack(pack)
        assertEquals(3, convolver.activePartitions)

        val inputs = Array(8) { FloatArray(blockSize) }
        inputs[Speaker71.FL.channelIndex][0] = 1f
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        convolver.processBlock(inputs, outL, outR, blockSize)
        for (i in 0 until blockSize) {
            assertEquals(flLeft[i], outL[i], 1e-5f)
        }

        // Reset should discard remaining 700-sample tail
        convolver.reset()
        inputs[Speaker71.FL.channelIndex][0] = 0f
        convolver.processBlock(inputs, outL, outR, blockSize)
        for (i in 0 until blockSize) {
            assertEquals(0f, outL[i], 1e-6f)
            assertEquals(0f, outR[i], 1e-6f)
        }
    }
}
