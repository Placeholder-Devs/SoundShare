package com.example.soundshare.devenv.experiments.hrtf.ui.room3d

import kotlin.math.sqrt

/**
 * Timestamped 3D spatial point in room coordinates (`Vec3`) or normalized 2D (`z = 0f`) coordinates.
 */
data class TimedTrailPoint(
    val x: Float,
    val y: Float,
    val z: Float,
    val timestampMs: Long,
) {
    fun toVec3(): Vec3 = Vec3(x, y, z)
}

/**
 * Fixed-capacity, timestamp-pruned motion history with teleport-discontinuity reset and
 * stationary-jitter suppression. Shared by the 3D Room Canvas and 2D 7.1 Room Map.
 */
class TrailBuffer(
    private val maxCapacity: Int = DEFAULT_MAX_CAPACITY,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val minStepDistance: Float = DEFAULT_MIN_STEP_DISTANCE,
    private val minRenderPathLength: Float = DEFAULT_MIN_RENDER_PATH_LENGTH,
) {
    private val points = ArrayDeque<TimedTrailPoint>(maxCapacity + 1)

    val size: Int
        get() = points.size

    fun clear() {
        points.clear()
    }

    fun prune(nowMs: Long) {
        if (points.isEmpty()) return
        val lastTs = points.last().timestampMs
        if (nowMs < lastTs) {
            points.clear()
            return
        }
        while (points.isNotEmpty() && nowMs - points.first().timestampMs > maxAgeMs) {
            points.removeFirst()
        }
    }

    /**
     * Appends `(x, y, z)` at [timestampMs], pruning expired points first.
     * Clears prior history if distance from the previous sample exceeds [maxJumpDistance]
     * (preventing cross-room straight-line artifacts on object reassignment or teleportation).
     */
    fun append(
        x: Float,
        y: Float,
        z: Float = 0f,
        timestampMs: Long,
        maxJumpDistance: Float,
    ): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        prune(timestampMs)

        val prev = points.lastOrNull()
        if (prev != null) {
            val dx = x - prev.x
            val dy = y - prev.y
            val dz = z - prev.z
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            if (!dist.isFinite() || dist > maxJumpDistance) {
                points.clear()
            } else if (dist < minStepDistance) {
                return false
            }
        }

        points.addLast(TimedTrailPoint(x = x, y = y, z = z, timestampMs = timestampMs))
        while (points.size > maxCapacity) {
            points.removeFirst()
        }
        return true
    }

    fun totalPathLength(): Float {
        if (points.size < 2) return 0f
        var sum = 0f
        var prev: TimedTrailPoint? = null
        for (pt in points) {
            if (prev != null) {
                val dx = pt.x - prev.x
                val dy = pt.y - prev.y
                val dz = pt.z - prev.z
                sum += sqrt(dx * dx + dy * dy + dz * dz)
            }
            prev = pt
        }
        return sum
    }

    /**
     * Returns chronologically ordered (`tail -> head`) points if live (not stale) and total
     * movement path meets [minPathLength], otherwise returns empty (suppressing stationary knots).
     */
    fun activeVec3Trail(
        nowMs: Long,
        maxCount: Int = maxCapacity,
        minPathLength: Float = minRenderPathLength,
    ): List<Vec3> {
        prune(nowMs)
        if (points.size < 2 || maxCount < 2) return emptyList()
        if (totalPathLength() < minPathLength) return emptyList()
        val takeCount = minOf(points.size, maxCount)
        val startIdx = points.size - takeCount
        val result = ArrayList<Vec3>(takeCount)
        var idx = 0
        for (pt in points) {
            if (idx >= startIdx) {
                result.add(pt.toVec3())
            }
            idx++
        }
        return result
    }

    fun snapshot(nowMs: Long? = null): List<TimedTrailPoint> {
        if (nowMs != null) prune(nowMs)
        return points.toList()
    }

    companion object {
        const val DEFAULT_MAX_CAPACITY = 14
        const val DEFAULT_MAX_AGE_MS = 650L
        const val DEFAULT_MIN_STEP_DISTANCE = 0.03f
        const val DEFAULT_MIN_RENDER_PATH_LENGTH = 0.15f
    }
}
