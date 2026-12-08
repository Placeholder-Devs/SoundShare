package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.AtmosOamdFrame
import com.example.soundshare.devenv.experiments.hrtf.AtmosObjectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtmosObjectTimelineTest {

    @Test
    fun sampleAt_interpolatesLinearlyAcrossFull32MsFrame() {
        val timeline = AtmosObjectTimeline()
        assertFalse(timeline.hasOamdData)

        timeline.pushFrames(
            listOf(
                AtmosOamdFrame(
                    presentationTimeUs = 0L,
                    rampDurationSamples = 1536, // 32_000 us at 48 kHz
                    objectCount = 1,
                    bedChannelMask = 0,
                    objects = listOf(
                        AtmosObjectState(
                            objectId = 1,
                            x = 0f,
                            y = 0f,
                            z = 0f,
                            size = 0.1f,
                            gainDb = -6f,
                            isBed = false,
                            active = true,
                        ),
                    ),
                ),
                AtmosOamdFrame(
                    presentationTimeUs = 32_000L,
                    rampDurationSamples = 1536,
                    objectCount = 1,
                    bedChannelMask = 0,
                    objects = listOf(
                        AtmosObjectState(
                            objectId = 1,
                            x = 1f,
                            y = 1f,
                            z = 1f,
                            size = 0.9f,
                            gainDb = 0f,
                            isBed = false,
                            active = true,
                        ),
                    ),
                ),
            ),
        )

        assertTrue(timeline.hasOamdData)
        val mid = timeline.sampleAt(16_000L)
        assertEquals(1, mid.size)
        assertEquals(1, mid[0].objectId)
        assertEquals(0.5f, mid[0].x, 1e-4f)
        assertEquals(0.5f, mid[0].y, 1e-4f)
        assertEquals(0.5f, mid[0].z, 1e-4f)
        assertEquals(0.5f, mid[0].size, 1e-4f)
        assertEquals(-3f, mid[0].gainDb, 1e-4f)
        assertFalse(mid[0].isBed)
        assertTrue(mid[0].active)
    }

    @Test
    fun sampleAt_respectsCustomRampDurationSamplesReachingTargetEarly() {
        val timeline = AtmosObjectTimeline()
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 0L,
                rampDurationSamples = 1536,
                objectCount = 1,
                bedChannelMask = 0,
                objects = listOf(AtmosObjectState(objectId = 10, x = 0f, y = 0f, z = 0f)),
            ),
        )
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 32_000L,
                rampDurationSamples = 512, // 512 / 48_000 s = 10_666 us
                objectCount = 1,
                bedChannelMask = 0,
                objects = listOf(AtmosObjectState(objectId = 10, x = 1f, y = 1f, z = 1f)),
            ),
        )

        val halfwayRamp = timeline.sampleAt(5_333L).single()
        assertEquals(0.5f, halfwayRamp.x, 1e-3f)
        assertEquals(0.5f, halfwayRamp.y, 1e-3f)
        assertEquals(0.5f, halfwayRamp.z, 1e-3f)

        val atRampEnd = timeline.sampleAt(10_666L).single()
        assertEquals(1f, atRampEnd.x, 1e-4f)
        assertEquals(1f, atRampEnd.y, 1e-4f)
        assertEquals(1f, atRampEnd.z, 1e-4f)

        val afterRampBeforeNextFrame = timeline.sampleAt(16_000L).single()
        assertEquals(1f, afterRampBeforeNextFrame.x, 1e-4f)
        assertEquals(1f, afterRampBeforeNextFrame.y, 1e-4f)
        assertEquals(1f, afterRampBeforeNextFrame.z, 1e-4f)
    }

    @Test
    fun clear_resetsHasOamdDataAndSamplesEmpty() {
        val timeline = AtmosObjectTimeline()
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 0L,
                rampDurationSamples = 1536,
                objectCount = 1,
                bedChannelMask = 0x3,
                objects = listOf(AtmosObjectState(objectId = 0, x = 0.25f, y = 0.5f, z = 0f, isBed = true)),
            ),
        )
        assertTrue(timeline.hasOamdData)
        assertEquals(1, timeline.sampleAt(0L).size)

        timeline.clear()
        assertFalse(timeline.hasOamdData)
        assertTrue(timeline.sampleAt(0L).isEmpty())
        assertNull(timeline.sampleFrameAt(0L))
    }

    @Test
    fun capacityBound_evictsOldestAndPreservesLoopWrapTail() {
        val timeline = AtmosObjectTimeline(maxFrames = 8)
        for (i in 0 until 10) {
            val ptsUs = 10_000_000L + i * 32_000L
            timeline.pushFrame(
                AtmosOamdFrame(
                    presentationTimeUs = ptsUs,
                    rampDurationSamples = 1536,
                    objectCount = 1,
                    bedChannelMask = 0,
                    objects = listOf(AtmosObjectState(objectId = 1, x = i / 10f, y = 0.5f, z = 0f)),
                ),
            )
        }
        // Oldest two frames (i=0, i=1) were evicted; earliest is i=2 at 10_064_000 us.
        val clampedEarliest = timeline.sampleAt(0L).single()
        assertEquals(0.2f, clampedEarliest.x, 1e-4f)

        // Simulate loop wrap back to 0 us while tail (~10.288s) is still needed.
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 0L,
                rampDurationSamples = 1536,
                objectCount = 1,
                bedChannelMask = 0,
                objects = listOf(AtmosObjectState(objectId = 1, x = 0.99f, y = 0f, z = 0f)),
            ),
        )
        assertEquals(0.99f, timeline.sampleAt(0L).single().x, 1e-4f)
        assertEquals(0.9f, timeline.sampleAt(10_000_000L + 9 * 32_000L).single().x, 1e-4f)
    }

    @Test
    fun sampleFrameAt_matchesObjectsByIdAndPreservesBedFlags() {
        val timeline = AtmosObjectTimeline()
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 0L,
                rampDurationSamples = 1536,
                objectCount = 2,
                bedChannelMask = 0x1,
                objects = listOf(
                    AtmosObjectState(objectId = 0, x = 0f, y = 0f, z = 0f, isBed = true, active = true),
                    AtmosObjectState(objectId = 11, x = 0.2f, y = 0.8f, z = 0f, isBed = false, active = true),
                ),
            ),
        )
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 32_000L,
                rampDurationSamples = 1536,
                objectCount = 2,
                bedChannelMask = 0x1,
                objects = listOf(
                    AtmosObjectState(objectId = 11, x = 0.6f, y = 0.4f, z = 0.8f, isBed = false, active = true),
                    AtmosObjectState(objectId = 0, x = 0f, y = 0f, z = 0f, isBed = true, active = true),
                ),
            ),
        )

        val frame = timeline.sampleFrameAt(16_000L)!!
        assertEquals(0x1, frame.bedChannelMask)
        val obj11 = frame.objects.first { it.objectId == 11 }
        val bed0 = frame.objects.first { it.objectId == 0 }
        assertEquals(0.4f, obj11.x, 1e-4f)
        assertEquals(0.6f, obj11.y, 1e-4f)
        assertEquals(0.4f, obj11.z, 1e-4f)
        assertFalse(obj11.isBed)
        assertTrue(bed0.isBed)
    }
}
