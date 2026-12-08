package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.AtmosOamdFrame
import com.example.soundshare.devenv.experiments.hrtf.AtmosObjectState

/**
 * Thread-safe bounded timeline of decoded Dolby Atmos OAMD metadata frames ordered by
 * [AtmosOamdFrame.presentationTimeUs], with smooth per-object linear interpolation across the
 * Dolby OAMD [AtmosOamdFrame.rampDurationSamples] window (48,000 Hz sample clock).
 */
class AtmosObjectTimeline(
    private val maxFrames: Int = DEFAULT_MAX_FRAMES,
) {
    init {
        require(maxFrames > 0) { "maxFrames must be > 0, got $maxFrames" }
    }

    private val lock = Any()
    private val frames = ArrayList<AtmosOamdFrame>(minOf(maxFrames, DEFAULT_MAX_FRAMES))

    @Volatile
    private var _hasOamdData: Boolean = false

    val hasOamdData: Boolean
        get() = _hasOamdData

    fun pushFrame(frame: AtmosOamdFrame) {
        synchronized(lock) {
            insertLocked(frame)
            _hasOamdData = frames.isNotEmpty()
        }
    }

    fun pushFrames(newFrames: List<AtmosOamdFrame>) {
        if (newFrames.isEmpty()) return
        synchronized(lock) {
            for (i in newFrames.indices) {
                insertLocked(newFrames[i])
            }
            _hasOamdData = frames.isNotEmpty()
        }
    }

    fun clear() {
        synchronized(lock) {
            frames.clear()
            _hasOamdData = false
        }
    }

    fun sampleAt(playbackTimeUs: Long): List<AtmosObjectState> =
        sampleFrameAt(playbackTimeUs)?.objects ?: emptyList()

    fun sampleFrameAt(playbackTimeUs: Long): AtmosOamdFrame? {
        synchronized(lock) {
            if (frames.isEmpty()) return null
            if (frames.size == 1) return frames[0]

            val first = frames[0]
            if (playbackTimeUs <= first.presentationTimeUs) return first

            val last = frames[frames.lastIndex]
            if (playbackTimeUs >= last.presentationTimeUs) return last

            val searchIdx = binarySearchByPts(playbackTimeUs)
            if (searchIdx >= 0) {
                return frames[searchIdx]
            }

            val nextIdx = (-searchIdx - 1).coerceIn(1, frames.lastIndex)
            val prev = frames[nextIdx - 1]
            val next = frames[nextIdx]

            val deltaUs = next.presentationTimeUs - prev.presentationTimeUs
            if (deltaUs <= 0L) return next

            val rampUs = if (next.rampDurationSamples > 0) {
                (next.rampDurationSamples.toLong() * 1_000_000L) / OAMD_SAMPLE_RATE_HZ
            } else {
                deltaUs
            }
            val effectiveRampUs = minOf(rampUs.coerceAtLeast(1L), deltaUs)
            val elapsedUs = (playbackTimeUs - prev.presentationTimeUs).coerceAtLeast(0L)
            val alpha = (elapsedUs.toDouble() / effectiveRampUs.toDouble()).toFloat().coerceIn(0f, 1f)

            if (alpha <= 0f) return prev
            if (alpha >= 1f) return next

            val interpolated = ArrayList<AtmosObjectState>(next.objects.size)
            for (i in next.objects.indices) {
                val targetObj = next.objects[i]
                val prevObj = prev.objects.firstOrNull { it.objectId == targetObj.objectId }
                if (prevObj != null && prevObj.active && targetObj.active) {
                    interpolated.add(
                        AtmosObjectState(
                            objectId = targetObj.objectId,
                            x = lerp(prevObj.x, targetObj.x, alpha),
                            y = lerp(prevObj.y, targetObj.y, alpha),
                            z = lerp(prevObj.z, targetObj.z, alpha),
                            size = lerp(prevObj.size, targetObj.size, alpha),
                            gainDb = lerp(prevObj.gainDb, targetObj.gainDb, alpha),
                            isBed = targetObj.isBed,
                            active = targetObj.active,
                        ),
                    )
                } else {
                    interpolated.add(targetObj)
                }
            }

            return AtmosOamdFrame(
                presentationTimeUs = playbackTimeUs,
                rampDurationSamples = next.rampDurationSamples,
                objectCount = interpolated.size,
                bedChannelMask = next.bedChannelMask,
                objects = interpolated,
            )
        }
    }

    private fun insertLocked(frame: AtmosOamdFrame) {
        if (frames.isEmpty()) {
            frames.add(frame)
            return
        }

        val lastIdx = frames.lastIndex
        val lastPts = frames[lastIdx].presentationTimeUs
        if (frame.presentationTimeUs > lastPts) {
            frames.add(frame)
            if (frames.size > maxFrames) {
                frames.removeAt(0)
            }
            return
        }
        if (frame.presentationTimeUs == lastPts) {
            frames[lastIdx] = frame
            return
        }

        val searchIdx = binarySearchByPts(frame.presentationTimeUs)
        if (searchIdx >= 0) {
            frames[searchIdx] = frame
            return
        }

        val insertIdx = (-searchIdx - 1).coerceIn(0, frames.size)
        frames.add(insertIdx, frame)
        if (frames.size > maxFrames) {
            // If looping wrapped back to ~0 while the tail of the previous pass is still buffered
            // for playback, peel off the oldest stale frame after the loop-wrap gap instead of
            // evicting newly decoded frames at the front.
            val evictIdx = if (
                insertIdx + 1 < frames.size &&
                frames[insertIdx + 1].presentationTimeUs - frame.presentationTimeUs > LOOP_GAP_THRESHOLD_US
            ) {
                insertIdx + 1
            } else {
                0
            }
            frames.removeAt(evictIdx)
        }
    }

    private fun binarySearchByPts(ptsUs: Long): Int {
        var low = 0
        var high = frames.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midPts = frames[mid].presentationTimeUs
            when {
                midPts < ptsUs -> low = mid + 1
                midPts > ptsUs -> high = mid - 1
                else -> return mid
            }
        }
        return -(low + 1)
    }

    companion object {
        const val DEFAULT_MAX_FRAMES = 512
        private const val OAMD_SAMPLE_RATE_HZ = 48_000L
        private const val LOOP_GAP_THRESHOLD_US = 1_000_000L

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    }
}
