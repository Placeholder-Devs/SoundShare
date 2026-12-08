package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class MovingObjectTestSourceTest {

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
    fun manualDrag_placesEnergyAccuratelyOnFlFcSrAndBl() {
        val cases = listOf(
            Triple(Speaker71.FL, -0.5f, 0.866f),
            Triple(Speaker71.FC, 0f, 1f),
            Triple(Speaker71.SR, 1f, 0f),
            Triple(Speaker71.BL, -0.707f, -0.707f),
        )

        val blockSize = 512
        val outputs = allocateOutputs(blockSize)

        for ((expectedSpeaker, x, y) in cases) {
            val source = MovingObjectTestSource(
                initialTrajectory = ObjectTrajectory.MANUAL_DRAG,
                initialTone = MovingObjectTone.WARM_SYNTH,
            )
            source.setManualPosition(x, y)
            val mask = source.readBlock(outputs, blockSize)
            assertAllFinite(outputs, blockSize)
            assertEquals(
                "Expected only ${expectedSpeaker.label} active at ($x, $y)",
                expectedSpeaker.maskBit,
                mask,
            )

            val targetRms = rms(outputs[expectedSpeaker.channelIndex], blockSize)
            assertTrue("Expected audible energy on ${expectedSpeaker.label}", targetRms > 0.05)

            for (ch in 0 until 8) {
                if (ch != expectedSpeaker.channelIndex) {
                    assertEquals(
                        "Unexpected energy on ch $ch at ($x, $y)",
                        0.0,
                        rms(outputs[ch], blockSize),
                        1e-6,
                    )
                }
            }
            assertEquals(x, source.currentObjectPosition.x, 1e-3f)
            assertEquals(y, source.currentObjectPosition.y, 1e-3f)
            assertTrue(source.currentObjectPosition.active)
        }
    }

    @Test
    fun computeSpatialGains_maintainsConstantDirectionalPowerEverywhereIncludingInterior() {
        val ringScratch = FloatArray(8)
        val gains = FloatArray(8)
        val radii = floatArrayOf(0f, 0.1f, 0.25f, 0.44f, 0.5f, 0.9f, 1.0f)

        for (r in radii) {
            for (deg in 0 until 360 step 15) {
                val rad = Math.toRadians(deg.toDouble())
                val x = (r * kotlin.math.sin(rad)).toFloat()
                val y = (r * kotlin.math.cos(rad)).toFloat()
                MovingObjectTestSource.computeSpatialGains(x, y, 0f, ringScratch, gains)

                var dirEnergy = 0f
                for (speaker in Speaker71.DIRECTIONAL) {
                    val g = gains[speaker.channelIndex]
                    assertTrue(g.isFinite())
                    dirEnergy += g * g
                }
                assertEquals(
                    "Directional constant power violated at r=$r deg=$deg",
                    1.0f,
                    dirEnergy,
                    1e-5f,
                )

                if (r >= 0.45f) {
                    assertEquals(0f, gains[Speaker71.LFE.channelIndex], 0f)
                } else {
                    assertTrue(gains[Speaker71.LFE.channelIndex] in 0f..0.15f)
                }
            }
        }
    }

    @Test
    fun orbit360AndFigure8_maintainConstantDirectionalPowerAndZeroNan() {
        for (trajectory in listOf(ObjectTrajectory.ORBIT_360, ObjectTrajectory.FIGURE_8)) {
            val source = MovingObjectTestSource(
                initialTrajectory = trajectory,
                initialTone = MovingObjectTone.WARM_SYNTH,
                initialSpeed = 2.0f,
                basePeriodSeconds = 2.0f,
            )
            // With basePeriod=2s and speed=2.0 -> 1s full cycle. Read 10 blocks of 4800 frames (1s).
            val blockSize = 4800
            val outputs = allocateOutputs(blockSize)
            var unionMask = 0
            val dirPowers = mutableListOf<Double>()

            for (b in 0 until 10) {
                val mask = source.readBlock(outputs, blockSize)
                assertAllFinite(outputs, blockSize)
                assertTrue("Expected active speakers in $trajectory block $b", mask != 0)
                unionMask = unionMask or mask

                var blockDirSq = 0.0
                for (speaker in Speaker71.DIRECTIONAL) {
                    val buf = outputs[speaker.channelIndex]
                    for (i in 0 until blockSize) {
                        val v = buf[i].toDouble()
                        blockDirSq += v * v
                    }
                }
                dirPowers += blockDirSq / blockSize
            }

            // Both trajectories visit all 4 quadrants and directional speakers
            assertTrue((unionMask and Speaker71.FL.maskBit) != 0)
            assertTrue((unionMask and Speaker71.FR.maskBit) != 0)
            assertTrue((unionMask and Speaker71.BL.maskBit) != 0)
            assertTrue((unionMask and Speaker71.BR.maskBit) != 0)

            val avgPower = dirPowers.average()
            assertTrue("Expected audible directional power in $trajectory: $avgPower", avgPower > 0.005)
            for ((idx, power) in dirPowers.withIndex()) {
                assertTrue(
                    "$trajectory block $idx directional power $power deviated from mean $avgPower",
                    abs(power - avgPower) < avgPower * 0.40,
                )
            }

            if (trajectory == ObjectTrajectory.FIGURE_8) {
                // Figure-8 crosses through center, engaging subtle LFE warmth
                assertTrue((unionMask and Speaker71.LFE.maskBit) != 0)
            } else {
                // ORBIT_360 stays at r=0.95 >= 0.45, keeping LFE silent
                assertEquals(0, unionMask and Speaker71.LFE.maskBit)
            }
        }
    }

    @Test
    fun frontToBackAndDiagonalSweep_exerciseExpectedPathsWithZeroNan() {
        val frontToBack = MovingObjectTestSource(
            initialTrajectory = ObjectTrajectory.FRONT_TO_BACK,
            initialTone = MovingObjectTone.PINK_PULSE,
            initialSpeed = 2.0f,
            basePeriodSeconds = 2.0f,
        )
        val blockSize = 4800
        val outputs = allocateOutputs(blockSize)
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var ftbMask = 0

        repeat(10) {
            ftbMask = ftbMask or frontToBack.readBlock(outputs, blockSize)
            assertAllFinite(outputs, blockSize)
            val pos = frontToBack.currentObjectPosition
            assertEquals(0f, pos.x, 1e-5f)
            if (pos.y < minY) minY = pos.y
            if (pos.y > maxY) maxY = pos.y
        }
        assertTrue("FRONT_TO_BACK should reach front (maxY=$maxY)", maxY > 0.7f)
        assertTrue("FRONT_TO_BACK should reach back (minY=$minY)", minY < -0.7f)
        assertTrue((ftbMask and Speaker71.FC.maskBit) != 0)
        assertTrue((ftbMask and Speaker71.BL.maskBit) != 0)
        assertTrue((ftbMask and Speaker71.BR.maskBit) != 0)

        val diag = MovingObjectTestSource(
            initialTrajectory = ObjectTrajectory.DIAGONAL_SWEEP,
            initialTone = MovingObjectTone.PINK_PULSE,
            initialSpeed = 2.0f,
            basePeriodSeconds = 2.0f,
        )
        var diagMask = 0
        var sawFlQuad = false
        var sawBrQuad = false
        var sawFrQuad = false
        var sawBlQuad = false

        repeat(10) {
            diagMask = diagMask or diag.readBlock(outputs, blockSize)
            assertAllFinite(outputs, blockSize)
            val pos = diag.currentObjectPosition
            if (pos.x < -0.3f && pos.y > 0.3f) sawFlQuad = true
            if (pos.x > 0.3f && pos.y < -0.3f) sawBrQuad = true
            if (pos.x > 0.3f && pos.y > 0.3f) sawFrQuad = true
            if (pos.x < -0.3f && pos.y < -0.3f) sawBlQuad = true
        }
        assertTrue("DIAGONAL_SWEEP should visit FL, BR, FR, BL quadrants", sawFlQuad && sawBrQuad && sawFrQuad && sawBlQuad)
        assertTrue((diagMask and Speaker71.FL.maskBit) != 0)
        assertTrue((diagMask and Speaker71.BR.maskBit) != 0)
        assertTrue((diagMask and Speaker71.FR.maskBit) != 0)
        assertTrue((diagMask and Speaker71.BL.maskBit) != 0)
    }

    @Test
    fun allTonesAndSpeeds_produceZeroNanAndSupportPingAndReset() {
        val blockSize = 512
        val outputs = allocateOutputs(blockSize)

        for (tone in MovingObjectTone.entries) {
            for (speed in floatArrayOf(0.25f, 1.0f, 2.0f)) {
                val source = MovingObjectTestSource(
                    initialTrajectory = ObjectTrajectory.ORBIT_360,
                    initialTone = tone,
                    initialSpeed = speed,
                )
                assertEquals(48_000, source.sampleRate)
                assertEquals(8, source.channelCount)

                var totalEnergy = 0.0
                repeat(8) {
                    val mask = source.readBlock(outputs, blockSize)
                    assertAllFinite(outputs, blockSize)
                    assertTrue(mask != 0)
                    for (ch in 0 until 8) {
                        totalEnergy += rms(outputs[ch], blockSize)
                    }
                }
                assertTrue("Expected non-zero energy for tone=$tone speed=$speed", totalEnergy > 0.01)
            }
        }

        // Verify speaker ping overlay + reset
        val source = MovingObjectTestSource(ObjectTrajectory.MANUAL_DRAG)
        source.triggerSpeakerPing(Speaker71.SL)
        val pingMask = source.readBlock(outputs, 480)
        assertAllFinite(outputs, 480)
        assertEquals(Speaker71.SL.maskBit, pingMask)
        assertTrue(rms(outputs[Speaker71.SL.channelIndex], 480) > 0.01)

        source.reset()
        assertEquals(0, source.activeSpeakerMask)
    }
}
