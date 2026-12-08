package com.example.soundshare.ui.binaural.room3d

import com.example.soundshare.ui.binaural.AcousticBand
import com.example.soundshare.ui.binaural.AcousticObjectEstimate
import com.example.soundshare.ui.binaural.RoomCameraPreset
import com.example.soundshare.ui.binaural.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class Room3DMathTest {

    @Test
    fun originAtTargetYProjectsToViewportCenterAcrossAllPresets() {
        val dims = RoomDimensionPresets.STUDIO
        val width = 1280f
        val height = 720f

        for (preset in RoomCameraPreset.entries) {
            val cam = OrbitCamera.fromPreset(preset, dims)
            val projected = Room3DMath.project(
                point = Vec3(0f, cam.targetY, 0f),
                camera = cam,
                viewportWidth = width,
                viewportHeight = height,
            )
            assertNotNull("Expected origin to project for preset $preset", projected)
            projected!!
            assertTrue("Origin should be visible for preset $preset", projected.visible)
            assertEquals(width * 0.5f, projected.screenX, 1e-2f)
            assertEquals(height * 0.5f, projected.screenY, 1e-2f)
            assertEquals(cam.distance, projected.depth, 1e-2f)
        }
    }

    @Test
    fun closerObjectsHaveSmallerDepthAndStrictlyLargerPerspectiveScale() {
        val cam = OrbitCamera.fromPreset(RoomCameraPreset.THEATER_REAR, RoomDimensionPresets.STUDIO)
        val width = 1080f
        val height = 1920f

        val nearPoint = Vec3(0f, cam.targetY, -2.0f)
        val midPoint = Vec3(0f, cam.targetY, 0.0f)
        val farPoint = Vec3(0f, cam.targetY, 3.0f)

        val pNear = Room3DMath.project(nearPoint, cam, width, height)!!
        val pMid = Room3DMath.project(midPoint, cam, width, height)!!
        val pFar = Room3DMath.project(farPoint, cam, width, height)!!

        assertTrue(pNear.depth < pMid.depth)
        assertTrue(pMid.depth < pFar.depth)

        assertTrue(pNear.scale > pMid.scale)
        assertTrue(pMid.scale > pFar.scale)
    }

    @Test
    fun clampPitchRadPreventsGimbalInversionBeyondMinMaxDegrees() {
        val minRad = Math.toRadians(OrbitCamera.MIN_PITCH_DEG.toDouble()).toFloat()
        val maxRad = Math.toRadians(OrbitCamera.MAX_PITCH_DEG.toDouble()).toFloat()

        assertEquals(maxRad, OrbitCamera.clampPitchRad(0f), 1e-6f)
        assertEquals(maxRad, OrbitCamera.clampPitchRad(Math.toRadians(35.0).toFloat()), 1e-6f)

        assertEquals(minRad, OrbitCamera.clampPitchRad(Math.toRadians(-89.9).toFloat()), 1e-6f)
        assertEquals(minRad, OrbitCamera.clampPitchRad(Math.toRadians(-120.0).toFloat()), 1e-6f)

        val valid = Math.toRadians(-32.5).toFloat()
        assertEquals(valid, OrbitCamera.clampPitchRad(valid), 1e-6f)

        val nanClamped = OrbitCamera.clampPitchRad(Float.NaN)
        assertTrue(nanClamped in minRad..maxRad)
    }

    @Test
    fun nearPlaneClippingAndInvalidInputsReturnNull() {
        val cam = OrbitCamera(
            yawRad = 0f,
            pitchRad = Math.toRadians(-15.0).toFloat(),
            distance = 5f,
            fovDeg = 52f,
            targetY = 0.9f,
        )
        val behindCamera = Vec3(0f, 3.0f, -10f)
        assertNull(Room3DMath.project(behindCamera, cam, 1000f, 1000f))

        val cosP = cos(cam.pitchRad)
        val sinP = sin(cam.pitchRad)
        val camPos = Vec3(0f, cam.targetY - sinP * cam.distance, -cosP * cam.distance)
        assertNull(Room3DMath.project(camPos, cam, 1000f, 1000f))

        val barelyAhead = Vec3(
            camPos.x,
            camPos.y + sinP * 0.1f,
            camPos.z + cosP * 0.1f,
        )
        assertNull(Room3DMath.project(barelyAhead, cam, 1000f, 1000f))

        assertNull(Room3DMath.project(Vec3(0f, 1f, 0f), cam, 0f, 1000f))
        assertNull(Room3DMath.project(Vec3(0f, 1f, 0f), cam, 1000f, 0f))
        assertNull(Room3DMath.project(Vec3(Float.NaN, 1f, 0f), cam, 1000f, 1000f))
        assertNull(Room3DMath.project(Vec3(0f, Float.POSITIVE_INFINITY, 0f), cam, 1000f, 1000f))
    }

    @Test
    fun mapAcousticObjectToRoom3DKeepsAllBandsBoundedAndFinite() {
        val roomPresets = listOf(
            RoomDimensionPresets.ANECHOIC,
            RoomDimensionPresets.STUDIO,
            RoomDimensionPresets.SPACIOUS,
        )
        val testCoords = listOf(
            -1f to -1f,
            0f to 0f,
            1f to 1f,
            -2.5f to 3.0f,
            Float.NaN to Float.NEGATIVE_INFINITY,
        )
        val testEnergies = listOf(-96f, -60f, -24f, -3f, 0f, Float.NaN)

        for (dims in roomPresets) {
            for (band in AcousticBand.entries) {
                for ((nx, ny) in testCoords) {
                    for (energyDb in testEnergies) {
                        val mapped = Room3DMath.mapAcousticObjectToRoom3D(
                            obj = AcousticObjectEstimate(
                                band = band,
                                x = nx,
                                y = ny,
                                energyDb = energyDb,
                                confidence = if (energyDb.isFinite()) 0.7f else Float.NaN,
                                active = true,
                            ),
                            dims = dims,
                        )
                        assertTrue(mapped.position.x.isFinite())
                        assertTrue(mapped.position.y.isFinite())
                        assertTrue(mapped.position.z.isFinite())
                        assertTrue(mapped.radiusM.isFinite() && mapped.radiusM > 0f)
                        assertTrue(mapped.energyDb.isFinite())
                        assertTrue(mapped.spread.isFinite())

                        assertTrue(
                            "X=${mapped.position.x} out of bounds for width=${dims.widthM}",
                            abs(mapped.position.x) <= dims.widthM * 0.44f + 1e-4f,
                        )
                        assertTrue(
                            "Z=${mapped.position.z} out of bounds for depth=${dims.depthM}",
                            abs(mapped.position.z) <= dims.depthM * 0.44f + 1e-4f,
                        )
                        assertTrue(
                            "Y=${mapped.position.y} below 0.25m for $band",
                            mapped.position.y >= 0.25f - 1e-4f,
                        )
                        assertTrue(
                            "Y=${mapped.position.y} above 0.90*height (${dims.heightM * 0.90f}) for $band",
                            mapped.position.y <= dims.heightM * 0.90f + 1e-4f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun unprojectFloorDragRoundTripsProjectedFloorCoordinates() {
        val dims = RoomDimensionPresets.STUDIO
        val width = 1080f
        val height = 1920f
        val floorY = 0.15f
        val samples = listOf(
            0f to 0f,
            0.75f to 0.5f,
            -0.6f to 0.8f,
            0.35f to -0.7f,
            -0.85f to -0.4f,
        )

        for (preset in RoomCameraPreset.entries) {
            val cam = OrbitCamera.fromPreset(preset, dims)
            for ((nx, ny) in samples) {
                val world = Vec3(
                    x = nx * 0.44f * dims.widthM,
                    y = floorY,
                    z = ny * 0.44f * dims.depthM,
                )
                val projected = Room3DMath.project(world, cam, width, height)!!
                val unprojected = Room3DMath.unprojectFloorDrag(
                    screenX = projected.screenX,
                    screenY = projected.screenY,
                    floorY = floorY,
                    camera = cam,
                    viewportWidth = width,
                    viewportHeight = height,
                    dims = dims,
                )
                assertNotNull("Expected floor intersection for $preset at ($nx, $ny)", unprojected)
                assertEquals(nx, unprojected!!.first, 1e-3f)
                assertEquals(ny, unprojected.second, 1e-3f)
            }
        }
    }

    @Test
    fun buildBoxMeshCullsBackFacesShadesAndSortsBackToFront() {
        val cam = OrbitCamera.fromPreset(RoomCameraPreset.FRONT_HERO, RoomDimensionPresets.STUDIO)
        val quads = Room3DMath.buildBoxMesh(
            center = Vec3(0f, 0.5f, 2.0f),
            size = Vec3(0.4f, 1.0f, 0.4f),
            yawRad = PI.toFloat(),
            camera = cam,
        )

        assertTrue("Expected 1..3 visible faces for convex box, got ${quads.size}", quads.size in 1..3)
        assertEquals(1, quads.count { it.isFrontFace })

        for (i in 0 until quads.size) {
            assertTrue("Intensity ${quads[i].intensity} out of [0.65, 1.0]", quads[i].intensity in 0.65f..1.0f)
            if (i > 0) {
                assertTrue(
                    "Quads not sorted back-to-front: ${quads[i - 1].centerDepth} < ${quads[i].centerDepth}",
                    quads[i - 1].centerDepth >= quads[i].centerDepth,
                )
            }
        }
    }

    @Test
    fun speakerLayoutCoversAll8ChannelsInsideRoomAndAimsTowardOrigin() {
        val dims = RoomDimensionPresets.SPACIOUS
        val positions = Room3DMath.speaker3DPositions(dims)
        val sizes = Room3DMath.speakerBoxSizes(dims)

        assertEquals(Speaker71.entries.toSet(), positions.keys)
        assertEquals(Speaker71.entries.toSet(), sizes.keys)

        for (speaker in Speaker71.entries) {
            val pos = positions.getValue(speaker)
            val size = sizes.getValue(speaker)
            assertTrue(abs(pos.x) < dims.widthM * 0.5f)
            assertTrue(pos.y > 0f && pos.y < dims.heightM)
            assertTrue(abs(pos.z) < dims.depthM * 0.5f)
            assertTrue(size.x > 0f && size.y > 0f && size.z > 0f)

            val yaw = Room3DMath.speakerYawRad(speaker)
            val baffleDirX = sin(yaw)
            val baffleDirZ = cos(yaw)
            val toOriginX = -pos.x
            val toOriginZ = -pos.z
            val dot = baffleDirX * toOriginX + baffleDirZ * toOriginZ
            assertTrue("Speaker $speaker baffle should aim toward origin (dot=$dot)", dot > 0f)
        }
    }

    @Test
    fun dampTowardUsesShortestYawArc() {
        val current = OrbitCamera(
            yawRad = Math.toRadians(170.0).toFloat(),
            pitchRad = Math.toRadians(-20.0).toFloat(),
            distance = 8f,
        )
        val target = OrbitCamera(
            yawRad = Math.toRadians(-170.0).toFloat(),
            pitchRad = Math.toRadians(-30.0).toFloat(),
            distance = 10f,
        )
        val mid = OrbitCamera.dampToward(current, target, 0.5f)
        assertTrue("Expected yaw near ±180°, got ${Math.toDegrees(mid.yawRad.toDouble())}", abs(abs(mid.yawRad) - PI.toFloat()) < 0.05f)
        assertFalse(abs(mid.yawRad) < 0.5f)
    }
}
