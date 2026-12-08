package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class Synthetic71TestSourceTest {

    private fun allocateOutputs(frameCount: Int = 256): Array<FloatArray> =
        Array(8) { FloatArray(frameCount) }

    private fun rms(samples: FloatArray, count: Int = samples.size): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    private fun assertAllFinite(outputs: Array<FloatArray>, frameCount: Int) {
        for (ch in 0 until 8) {
            for (i in 0 until frameCount) {
                assertTrue(
                    "Non-finite sample on ch $ch frame $i: ${outputs[ch][i]}",
                    outputs[ch][i].isFinite(),
                )
            }
        }
    }

    @Test
    fun walk71_isolatesEnergySequentiallyThroughAll8SpeakersWithSilentGaps() {
        val source = Synthetic71TestSource(TestSourcePattern.WALK_71)
        assertEquals(48_000, source.sampleRate)
        assertEquals(8, source.channelCount)

        val expectedOrder = listOf(
            Speaker71.FL,
            Speaker71.FC,
            Speaker71.FR,
            Speaker71.SR,
            Speaker71.BR,
            Speaker71.BL,
            Speaker71.SL,
            Speaker71.LFE,
        )

        // Read in clean 400-frame chunks:
        // 0.9 s burst = 43,200 frames = 108 chunks of 400 frames
        // 0.25 s gap = 12,000 frames = 30 chunks of 400 frames
        val chunkSize = 400
        val outputs = allocateOutputs(chunkSize)

        for (target in expectedOrder) {
            var burstEnergy = 0.0
            for (block in 0 until 108) {
                val mask = source.readBlock(outputs, chunkSize)
                assertAllFinite(outputs, chunkSize)
                assertEquals(
                    "Expected only ${target.label} mask during burst block $block",
                    target.maskBit,
                    mask,
                )
                assertEquals(target.maskBit, source.activeSpeakerMask)

                for (ch in 0 until 8) {
                    val chRms = rms(outputs[ch], chunkSize)
                    if (ch == target.channelIndex) {
                        burstEnergy += chRms
                    } else {
                        assertEquals(
                            "Channel $ch leaked signal during ${target.label} burst",
                            0.0,
                            chRms,
                            0.0,
                        )
                    }
                }
            }
            assertTrue("Expected audible energy on ${target.label}", burstEnergy > 1.0)

            // Verify 0.25 s silent gap
            for (gapBlock in 0 until 30) {
                val mask = source.readBlock(outputs, chunkSize)
                assertEquals("Expected mask=0 during gap after ${target.label}", 0, mask)
                assertEquals(0, source.activeSpeakerMask)
                for (ch in 0 until 8) {
                    assertEquals(0.0, rms(outputs[ch], chunkSize), 0.0)
                }
            }
        }
    }

    @Test
    fun triggerSpeakerPing_isolatesEachSpeakerAndReturnsToSilence() {
        val source = Synthetic71TestSource(TestSourcePattern.PING_ONLY)
        val blockSize = 480 // 600 ms = 28,800 frames = 60 blocks of 480 frames
        val outputs = allocateOutputs(blockSize)

        // Initially silent in PING_ONLY mode
        assertEquals(0, source.readBlock(outputs, blockSize))
        for (ch in 0 until 8) {
            assertEquals(0.0, rms(outputs[ch], blockSize), 0.0)
        }

        for (speaker in Speaker71.entries) {
            source.triggerSpeakerPing(speaker)
            var totalTargetEnergy = 0.0

            for (block in 0 until 60) {
                val mask = source.readBlock(outputs, blockSize)
                assertAllFinite(outputs, blockSize)
                assertEquals(
                    "Expected only ${speaker.label} mask during ping block $block",
                    speaker.maskBit,
                    mask,
                )
                assertEquals(speaker.maskBit, source.activeSpeakerMask)

                for (ch in 0 until 8) {
                    val chRms = rms(outputs[ch], blockSize)
                    if (ch == speaker.channelIndex) {
                        totalTargetEnergy += chRms
                    } else {
                        assertEquals(
                            "Channel $ch non-zero during ${speaker.label} ping",
                            0.0,
                            chRms,
                            0.0,
                        )
                    }
                }
            }
            assertTrue("Ping for ${speaker.label} produced insufficient energy", totalTargetEnergy > 0.5)

            // Next blocks after 600 ms must return cleanly to silence/idle
            for (idleBlock in 0 until 5) {
                val mask = source.readBlock(outputs, blockSize)
                assertEquals("Expected idle mask=0 after ${speaker.label} ping", 0, mask)
                assertEquals(0, source.activeSpeakerMask)
                for (ch in 0 until 8) {
                    assertEquals(0.0, rms(outputs[ch], blockSize), 0.0)
                }
            }
        }
    }

    @Test
    fun orbit360_maintainsConstantPowerZeroNanAndHitsAllHorizontalSpeakers() {
        // Check exact constant-power VBAP law across all 360 degrees
        val gains = FloatArray(8)
        for (deg in 0 until 360) {
            Synthetic71TestSource.computeVbapGains(deg.toFloat(), gains)
            var sumSq = 0f
            for (ch in 0 until 8) {
                assertTrue(gains[ch].isFinite())
                sumSq += gains[ch] * gains[ch]
            }
            assertEquals("LFE gain must stay 0 in horizontal orbit", 0f, gains[Speaker71.LFE.channelIndex], 0f)
            assertEquals("Constant power violated at ${deg}°", 1.0f, sumSq, 1e-5f)
        }

        // Run a full 2-second 360° orbit sweep and check finite bounds, LFE silence, and horizontal coverage
        val source = Synthetic71TestSource(
            initialPattern = TestSourcePattern.ORBIT_360,
            orbitPeriodSeconds = 2.0f,
        )
        val blockSize = 4800 // 100 ms per block -> 20 blocks = full 360° sweep
        val outputs = allocateOutputs(blockSize)
        var unionMask = 0
        val blockPowers = mutableListOf<Double>()

        for (b in 0 until 20) {
            val mask = source.readBlock(outputs, blockSize)
            assertAllFinite(outputs, blockSize)
            assertEquals(
                "LFE bit must never be set in ORBIT_360",
                0,
                mask and Speaker71.LFE.maskBit,
            )
            assertTrue("Expected non-zero active speakers in orbit", mask != 0)
            unionMask = unionMask or mask

            // Total power across all 7 directional channels per block should remain stable
            var totalBlockSq = 0.0
            for (ch in 0 until 8) {
                if (ch == Speaker71.LFE.channelIndex) {
                    assertEquals(0.0, rms(outputs[ch], blockSize), 0.0)
                }
                for (i in 0 until blockSize) {
                    val v = outputs[ch][i].toDouble()
                    totalBlockSq += v * v
                }
            }
            blockPowers += totalBlockSq / blockSize
        }

        val expectedHorizontalMask = Speaker71.DIRECTIONAL.fold(0) { acc, s -> acc or s.maskBit }
        assertEquals(
            "Orbit sweep must activate all 7 horizontal directional speakers",
            expectedHorizontalMask,
            unionMask,
        )

        val avgPower = blockPowers.average()
        assertTrue("Orbit power too low: $avgPower", avgPower > 0.005)
        for ((idx, power) in blockPowers.withIndex()) {
            // Pink noise over 100 ms has small natural low-frequency variance, should stay well within 3x / 0.3x of mean
            assertTrue(
                "Block $idx power $power deviated wildly from mean $avgPower",
                abs(power - avgPower) < avgPower * 0.75,
            )
        }
    }

    @Test
    fun stereoChord_outputsStrictlyOnFlAndFrWithZeroNan() {
        val source = Synthetic71TestSource(TestSourcePattern.STEREO_CHORD)
        assertEquals(2, source.channelCount)

        val blockSize = 256
        val outputs = allocateOutputs(blockSize)
        var flEnergy = 0.0
        var frEnergy = 0.0

        for (b in 0 until 200) {
            val mask = source.readBlock(outputs, blockSize)
            assertAllFinite(outputs, blockSize)
            assertEquals(Speaker71.FL.maskBit or Speaker71.FR.maskBit, mask)
            assertEquals(mask, source.activeSpeakerMask)

            flEnergy += rms(outputs[Speaker71.FL.channelIndex], blockSize)
            frEnergy += rms(outputs[Speaker71.FR.channelIndex], blockSize)

            for (ch in 2 until 8) {
                assertEquals(
                    "Surround/center/LFE channel $ch must remain silent in STEREO_CHORD",
                    0.0,
                    rms(outputs[ch], blockSize),
                    0.0,
                )
            }
        }
        assertTrue("FL energy should be audible", flEnergy > 1.0)
        assertTrue("FR energy should be audible", frEnergy > 1.0)
    }

    @Test
    fun reset_restoresWalkToFrontLeftCleanly() {
        val source = Synthetic71TestSource(TestSourcePattern.WALK_71)
        val outputs = allocateOutputs(400)
        // Advance past FL into FC
        repeat(140) { source.readBlock(outputs, 400) }
        assertEquals(Speaker71.FC.maskBit, source.activeSpeakerMask)

        source.reset()
        assertEquals(0, source.activeSpeakerMask)
        val maskAfterReset = source.readBlock(outputs, 400)
        assertEquals(Speaker71.FL.maskBit, maskAfterReset)
    }
}
