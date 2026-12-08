package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class SpatialCentroidTrackerTest {

    @Test
    fun tracksIndividualSpeakersToExpectedQuadrantsAndMeasuresRms() {
        val tracker = SpatialCentroidTracker(sampleRate = 48_000)
        val blockSize = 256
        val channels = Array(8) { FloatArray(blockSize) }

        fun driveSingleSpeaker(speaker: Speaker71, amplitude: Float = 0.5f) {
            tracker.reset()
            for (ch in 0 until 8) channels[ch].fill(0f)
            for (i in 0 until blockSize) {
                channels[speaker.channelIndex][i] =
                    amplitude * sin(2.0 * PI * 375.0 * i / 48_000.0).toFloat()
            }
            tracker.analyze(channels, blockSize)
        }

        // FL -> front-left (x < 0, y > 0) and accurate RMS dBFS
        driveSingleSpeaker(Speaker71.FL, amplitude = 0.5f)
        val flPt = tracker.currentPoint
        assertTrue("FL should be active", flPt.active)
        assertTrue("FL should be left (x=${flPt.x})", flPt.x < -0.3f)
        assertTrue("FL should be front (y=${flPt.y})", flPt.y > 0.6f)
        val expectedRmsDb = (20.0 * log10(0.5 / kotlin.math.sqrt(2.0))).toFloat()
        assertEquals(expectedRmsDb, tracker.channelRmsDb[Speaker71.FL.channelIndex], 0.25f)
        assertEquals(-96f, tracker.channelRmsDb[Speaker71.FR.channelIndex], 0.01f)

        // SR -> right (x > 0, |y| < 0.2)
        driveSingleSpeaker(Speaker71.SR, amplitude = 0.5f)
        val srPt = tracker.currentPoint
        assertTrue("SR should be active", srPt.active)
        assertTrue("SR should be right (x=${srPt.x})", srPt.x > 0.8f)
        assertTrue("SR should have |y| < 0.2 (y=${srPt.y})", abs(srPt.y) < 0.2f)

        // BL -> back-left (x < 0, y < 0)
        driveSingleSpeaker(Speaker71.BL, amplitude = 0.5f)
        val blPt = tracker.currentPoint
        assertTrue("BL should be active", blPt.active)
        assertTrue("BL should be left (x=${blPt.x})", blPt.x < -0.5f)
        assertTrue("BL should be back (y=${blPt.y})", blPt.y < -0.5f)
    }

    @Test
    fun respectsActivityThresholdAndResetsCleanly() {
        val tracker = SpatialCentroidTracker(sampleRate = 48_000)
        val blockSize = 256
        val channels = Array(8) { FloatArray(blockSize) }

        // Drive FL below -55 dBFS (-65 dBFS) -> inactive
        val quietAmp = 10f.pow(-65f / 20f)
        channels[Speaker71.FL.channelIndex].fill(quietAmp)
        val quietPt = tracker.analyze(channels, blockSize)
        assertFalse("Expected -65 dBFS signal to be inactive", quietPt.active)

        // Drive LFE only (non-directional) at -10 dBFS -> still inactive for 2D centroid
        channels[Speaker71.FL.channelIndex].fill(0f)
        channels[Speaker71.LFE.channelIndex].fill(0.3f)
        val lfeOnlyPt = tracker.analyze(channels, blockSize)
        assertFalse("LFE alone should not activate directional centroid", lfeOnlyPt.active)
        assertTrue("LFE RMS meter should still measure signal", tracker.channelRmsDb[Speaker71.LFE.channelIndex] > -15f)

        // Drive FC above -55 dBFS -> active, then reset()
        channels[Speaker71.FC.channelIndex].fill(0.2f)
        val activePt = tracker.analyze(channels, blockSize)
        assertTrue(activePt.active)
        assertTrue(activePt.y > 0.9f)

        tracker.reset()
        assertFalse(tracker.currentPoint.active)
        assertEquals(0f, tracker.currentPoint.x, 0f)
        assertEquals(0f, tracker.currentPoint.y, 0f)
        for (ch in 0 until 8) {
            assertEquals(-96f, tracker.channelRmsDb[ch], 0f)
        }
    }

    @Test
    fun smoothlyFollowsOrbiting71ObjectAcrossAllQuadrants() {
        val tracker = SpatialCentroidTracker(sampleRate = 48_000)
        val blockSize = 256
        val channels = Array(8) { FloatArray(blockSize) }
        val directional = Speaker71.DIRECTIONAL
        val dirAnglesRad = directional.map { Math.toRadians(it.azimuthDeg.toDouble()) }

        var sawFrontRight = false
        var sawBackRight = false
        var sawBackLeft = false
        var sawFrontLeft = false
        var prevX = 0f
        var prevY = 0f
        var maxJump = 0f

        val totalBlocks = 120
        for (b in 0 until totalBlocks) {
            val azRad = 2.0 * PI * b / totalBlocks.toDouble()
            val targetX = sin(azRad)
            val targetY = cos(azRad)

            for (ch in 0 until 8) channels[ch].fill(0f)
            // Distribute energy to the directional speakers via positive cosine projection
            for (d in directional.indices) {
                val sp = directional[d]
                val spX = sin(dirAnglesRad[d])
                val spY = cos(dirAnglesRad[d])
                val dot = (targetX * spX + targetY * spY).coerceAtLeast(0.0)
                val gain = (dot * dot * 0.4).toFloat()
                if (gain > 0f) {
                    val buf = channels[sp.channelIndex]
                    for (i in 0 until blockSize) {
                        buf[i] = gain * sin(2.0 * PI * 440.0 * i / 48_000.0).toFloat()
                    }
                }
            }

            val pt = tracker.analyze(channels, blockSize)
            assertTrue("Orbiting object should stay active at block $b", pt.active)
            assertFalse(pt.x.isNaN() || pt.y.isNaN())

            if (b > 0) {
                val jump = hypot(pt.x - prevX, pt.y - prevY)
                if (jump > maxJump) maxJump = jump
            }
            prevX = pt.x
            prevY = pt.y

            if (pt.x > 0.2f && pt.y > 0.2f) sawFrontRight = true
            if (pt.x > 0.2f && pt.y < -0.2f) sawBackRight = true
            if (pt.x < -0.2f && pt.y < -0.2f) sawBackLeft = true
            if (pt.x < -0.2f && pt.y > 0.2f) sawFrontLeft = true
        }

        assertTrue("Expected centroid to visit front-right", sawFrontRight)
        assertTrue("Expected centroid to visit back-right", sawBackRight)
        assertTrue("Expected centroid to visit back-left", sawBackLeft)
        assertTrue("Expected centroid to visit front-left", sawFrontLeft)
        assertTrue("Expected smooth trajectory without large jumps, maxJump=$maxJump", maxJump < 0.25f)
    }
}
