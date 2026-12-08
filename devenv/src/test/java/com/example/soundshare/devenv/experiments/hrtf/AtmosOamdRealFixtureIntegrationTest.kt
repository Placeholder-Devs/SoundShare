package com.example.soundshare.devenv.experiments.hrtf

import com.example.soundshare.devenv.experiments.hrtf.atmos.AtmosOamdParser
import com.example.soundshare.devenv.experiments.hrtf.atmos.Eac3EmdfScanner
import com.example.soundshare.devenv.experiments.hrtf.playback.AtmosObjectTimeline
import com.example.soundshare.devenv.experiments.hrtf.ui.room3d.RoomDimensions
import com.example.soundshare.devenv.experiments.hrtf.ui.room3d.Room3DMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class AtmosOamdRealFixtureIntegrationTest {

    @Test
    fun realEc3FixtureFlowsEndToEndIntoRoom3DBoundsAndSnapshot() {
        val fixture = locateFixture()
        val rawBytes = fixture.readBytes()

        val scanResult = Eac3EmdfScanner.scanSample(rawBytes, 0, rawBytes.size)
        assertTrue("Expected real JOC payload in openjoc-joc.ec3", scanResult.hasJocPayload)
        assertEquals(8, scanResult.syncframeCount)
        assertEquals(8, scanResult.oamdPayloads.size)

        val parser = AtmosOamdParser()
        val parsedFrames = parser.parseSample(rawBytes, rawBytes.size, presentationTimeUs = 0L)
        assertTrue(parser.detectedJoc)
        assertEquals(8, parsedFrames.size)

        val timeline = AtmosObjectTimeline()
        timeline.pushFrames(parsedFrames)
        assertTrue(timeline.hasOamdData)

        val dims = RoomDimensions.STUDIO
        val probeTimesUs = longArrayOf(0L, 16_000L, 32_000L, 112_000L, 224_000L)
        for (ptsUs in probeTimesUs) {
            val frame = timeline.sampleFrameAt(ptsUs)
            assertNotNull("Expected interpolated frame at $ptsUs us", frame)
            frame!!
            assertTrue("Expected objectCount > 0 at $ptsUs us", frame.objectCount > 0)

            val snapshot = AcousticRoomSnapshot(
                trackingSource = ObjectTrackingSource.REAL_ATMOS_OAMD,
                atmosObjects = frame.objects,
                atmosBedCount = frame.objects.count { it.isBed && it.active },
                atmosDynamicObjectCount = frame.objects.count { !it.isBed && it.active },
            )
            assertEquals(ObjectTrackingSource.REAL_ATMOS_OAMD, snapshot.trackingSource)

            for (obj in snapshot.atmosObjects) {
                assertTrue(obj.x in 0f..1f)
                assertTrue(obj.y in 0f..1f)
                assertTrue(obj.z in -1f..1f)
                val pos3d = Room3DMath.mapAtmosOamdToRoom3D(obj, dims)
                assertInRoomBounds(pos3d.x, pos3d.y, pos3d.z, dims)
                println(
                    String.format(
                        Locale.US,
                        "OAMD_REAL_E2E ptsUs=%d objCount=%d bedMask=0x%04X id=%d " +
                            "atmos=(%.3f,%.3f,%.3f) room3d=(%.3f,%.3f,%.3f) active=%s isBed=%s",
                        ptsUs,
                        frame.objectCount,
                        frame.bedChannelMask,
                        obj.objectId,
                        obj.x,
                        obj.y,
                        obj.z,
                        pos3d.x,
                        pos3d.y,
                        pos3d.z,
                        obj.active,
                        obj.isBed,
                    ),
                )
            }
        }
    }

    @Test
    fun activeMovingAtmosObjectsInterpolateSmoothlyThroughFloorEarAndCeiling() {
        val dims = RoomDimensions.SPACIOUS
        val timeline = AtmosObjectTimeline()
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 0L,
                rampDurationSamples = 1536, // 32 ms @ 48 kHz
                objectCount = 2,
                bedChannelMask = Speaker71.FL.maskBit or Speaker71.FR.maskBit,
                objects = listOf(
                    AtmosObjectState(
                        objectId = 1,
                        x = 0.0f,
                        y = 0.0f,
                        z = 0.0f,
                        size = 0.2f,
                        gainDb = -6f,
                        isBed = false,
                        active = true,
                    ),
                    AtmosObjectState(
                        objectId = 2,
                        x = 1.0f,
                        y = 1.0f,
                        z = -1.0f,
                        size = 0.6f,
                        gainDb = -12f,
                        isBed = false,
                        active = true,
                    ),
                ),
            ),
        )
        timeline.pushFrame(
            AtmosOamdFrame(
                presentationTimeUs = 32_000L,
                rampDurationSamples = 1536,
                objectCount = 2,
                bedChannelMask = Speaker71.FL.maskBit or Speaker71.FR.maskBit,
                objects = listOf(
                    AtmosObjectState(
                        objectId = 1,
                        x = 1.0f,
                        y = 1.0f,
                        z = 1.0f,
                        size = 0.4f,
                        gainDb = 0f,
                        isBed = false,
                        active = true,
                    ),
                    AtmosObjectState(
                        objectId = 2,
                        x = 0.25f,
                        y = 0.5f,
                        z = 0.5f,
                        size = 0.8f,
                        gainDb = -3f,
                        isBed = false,
                        active = true,
                    ),
                ),
            ),
        )

        val midFrame = timeline.sampleFrameAt(16_000L)!!
        val obj1Mid = midFrame.objects.first { it.objectId == 1 }
        assertEquals(0.5f, obj1Mid.x, 1e-4f)
        assertEquals(0.5f, obj1Mid.y, 1e-4f)
        assertEquals(0.5f, obj1Mid.z, 1e-4f)

        val midPos = Room3DMath.mapAtmosOamdToRoom3D(obj1Mid, dims)
        assertInRoomBounds(midPos.x, midPos.y, midPos.z, dims)
        assertEquals(0f, midPos.x, 1e-3f)
        assertEquals(0f, midPos.z, 1e-3f)
        assertTrue("Mid elevation should rise above 1.15m ear level (got ${midPos.y})", midPos.y > 1.8f)

        val ceilPos = Room3DMath.mapAtmosOamdToRoom3D(
            AtmosObjectState(objectId = 1, x = 0.8f, y = 0.2f, z = 1.0f, active = true),
            dims,
        )
        assertInRoomBounds(ceilPos.x, ceilPos.y, ceilPos.z, dims)
        assertTrue("Right front ceiling expected x>0, z>0, y>=3.6", ceilPos.x > 0f && ceilPos.z > 0f && ceilPos.y >= 3.6f)

        timeline.clear()
        assertFalse(timeline.hasOamdData)
    }

    private fun assertInRoomBounds(x: Float, y: Float, z: Float, dims: RoomDimensions) {
        val halfW = dims.widthM * 0.5f + 1e-3f
        val halfD = dims.depthM * 0.5f + 1e-3f
        assertTrue(x.isFinite() && y.isFinite() && z.isFinite())
        assertTrue("x=$x out of [-$halfW, $halfW]", x in -halfW..halfW)
        assertTrue("y=$y out of [0.15, ${dims.heightM}]", y in 0.149f..(dims.heightM + 1e-3f))
        assertTrue("z=$z out of [-$halfD, $halfD]", z in -halfD..halfD)
    }

    private fun locateFixture(): File {
        val candidates = listOf(
            File("rust/soundshare-jni/tests/fixtures/openjoc-joc.ec3"),
            File("../rust/soundshare-jni/tests/fixtures/openjoc-joc.ec3"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate openjoc-joc.ec3 from ${File(".").absolutePath}")
    }
}
