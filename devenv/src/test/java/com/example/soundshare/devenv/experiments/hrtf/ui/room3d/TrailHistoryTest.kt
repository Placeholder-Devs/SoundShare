package com.example.soundshare.devenv.experiments.hrtf.ui.room3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailHistoryTest {

    @Test
    fun smoothMovementAccumulatesUpToMaxCapacityWithoutDroppingPointsEarly() {
        val buffer = TrailBuffer(
            maxCapacity = 14,
            maxAgeMs = 650L,
            minStepDistance = 0.03f,
            minRenderPathLength = 0.15f,
        )
        val maxJump = 0.30f * RoomDimensions.STUDIO.widthM // 2.40 m

        for (i in 0 until 20) {
            val tMs = 1_000L + i * 25L // 20 * 25 ms = 500 ms total span < 650 ms
            buffer.append(
                x = -1.5f + i * 0.16f,
                y = 1.2f,
                z = 0.4f,
                timestampMs = tMs,
                maxJumpDistance = maxJump,
            )
        }

        // Oldest 6 dropped once exceeding capacity of 14; last 14 retained cleanly.
        assertEquals(14, buffer.size)
        val active = buffer.activeVec3Trail(nowMs = 1_500L)
        assertEquals(14, active.size)
        // First retained sample should be i=6 (-1.5 + 6 * 0.16 = -0.54)
        assertEquals(-0.54f, active.first().x, 1e-4f)
        // Head sample should be i=19 (-1.5 + 19 * 0.16 = +1.54)
        assertEquals(1.54f, active.last().x, 1e-4f)
    }

    @Test
    fun teleportJumpExceedingThresholdResetsTrailToPreventCrossRoomCobweb() {
        val dims = RoomDimensions.STUDIO // widthM = 8.0 -> jump threshold = 2.40 m
        val maxJump = 0.30f * dims.widthM
        val buffer = TrailBuffer(
            maxCapacity = 14,
            maxAgeMs = 650L,
            minStepDistance = 0.03f,
            minRenderPathLength = 0.15f,
        )

        buffer.append(x = -3.0f, y = 1.15f, z = 0.5f, timestampMs = 100L, maxJumpDistance = maxJump)
        buffer.append(x = -2.6f, y = 1.15f, z = 0.5f, timestampMs = 132L, maxJumpDistance = maxJump)
        buffer.append(x = -2.2f, y = 1.15f, z = 0.5f, timestampMs = 164L, maxJumpDistance = maxJump)
        assertEquals(3, buffer.size)

        // Sudden cross-room jump > 2.40 m (Reassigned Atmos object ID / seek)
        buffer.append(x = 2.8f, y = 2.2f, z = -1.5f, timestampMs = 196L, maxJumpDistance = maxJump)
        assertEquals("Trail must reset on teleport jump", 1, buffer.size)
        assertTrue(buffer.activeVec3Trail(nowMs = 200L).isEmpty())

        // Subsequent smooth samples grow from the new origin only
        buffer.append(x = 2.5f, y = 2.2f, z = -1.3f, timestampMs = 228L, maxJumpDistance = maxJump)
        val active = buffer.activeVec3Trail(nowMs = 230L)
        assertEquals(2, active.size)
        assertEquals(2.8f, active.first().x, 1e-4f)
        assertEquals(2.5f, active.last().x, 1e-4f)
    }

    @Test
    fun stalePointsOlderThan650MsPruneAutomatically() {
        val buffer = TrailBuffer(
            maxCapacity = 14,
            maxAgeMs = 650L,
            minStepDistance = 0.03f,
            minRenderPathLength = 0.15f,
        )
        val maxJump = 2.4f

        buffer.append(x = 0.0f, y = 1.15f, z = 0.0f, timestampMs = 100L, maxJumpDistance = maxJump)
        buffer.append(x = 0.2f, y = 1.15f, z = 0.0f, timestampMs = 200L, maxJumpDistance = maxJump)
        buffer.append(x = 0.4f, y = 1.15f, z = 0.0f, timestampMs = 800L, maxJumpDistance = maxJump)

        // At t = 800 ms, sample at 100 ms has age 700 > 650 ms so it was pruned on append!
        val at800 = buffer.activeVec3Trail(nowMs = 800L)
        assertEquals(2, at800.size)
        assertEquals(0.2f, at800.first().x, 1e-4f)

        // At t = 900 ms, sample at 200 ms has age 700 > 650 ms -> pruned, leaving 1 sample (< 2 -> empty trail)
        assertTrue(buffer.activeVec3Trail(nowMs = 900L).isEmpty())
        assertEquals(1, buffer.size)

        // At t = 1500 ms, all samples expired -> completely dissolved
        buffer.prune(1500L)
        assertEquals(0, buffer.size)
    }

    @Test
    fun stationaryPathShorterThanThresholdIsSuppressed() {
        val buffer = TrailBuffer(
            maxCapacity = 14,
            maxAgeMs = 650L,
            minStepDistance = 0.02f,
            minRenderPathLength = 0.15f,
        )
        buffer.append(x = 0.00f, y = 1.15f, z = 0.00f, timestampMs = 100L, maxJumpDistance = 2.4f)
        buffer.append(x = 0.04f, y = 1.15f, z = 0.00f, timestampMs = 132L, maxJumpDistance = 2.4f)
        buffer.append(x = 0.08f, y = 1.15f, z = 0.00f, timestampMs = 164L, maxJumpDistance = 2.4f)

        // Total path length is 0.08 m < 0.15 m threshold
        assertEquals(3, buffer.size)
        assertTrue(buffer.activeVec3Trail(nowMs = 180L).isEmpty())

        // Crosses >= 0.15 m total movement -> trail renders
        buffer.append(x = 0.20f, y = 1.15f, z = 0.00f, timestampMs = 196L, maxJumpDistance = 2.4f)
        assertEquals(4, buffer.activeVec3Trail(nowMs = 200L).size)
    }
}
