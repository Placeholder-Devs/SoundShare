package com.example.soundshare.devenv.experiments.hrtf.playback

import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free single-producer / single-consumer (SPSC) multichannel ring buffer holding
 * [capacity] frames (default `32_768` frames = `~682 ms` at 48 kHz, exceeding `24,000` frames)
 * across [channels] (`8`) float32 planar channels.
 *
 * Designed so background `MediaCodec` I/O never stalls the urgent `AudioTrack` thread,
 * zero-fills cleanly on underrun, and supports instant thread-safe [clear] on seek.
 */
class MultichannelRingBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
    val channels: Int = NUM_71_CHANNELS,
) {
    init {
        require(capacity > 0) { "capacity must be > 0, got $capacity" }
        require(channels > 0) { "channels must be > 0, got $channels" }
    }

    private val isPowerOfTwo = (capacity and (capacity - 1)) == 0
    private val mask = (capacity - 1).toLong()
    private val ring = Array(channels) { FloatArray(capacity) }

    private val writePos = AtomicLong(0L)
    private val readPos = AtomicLong(0L)
    private val clearEpoch = AtomicLong(0L)

    fun availableRead(): Int =
        (writePos.get() - readPos.get()).toInt().coerceIn(0, capacity)

    fun availableWrite(): Int =
        (capacity - (writePos.get() - readPos.get()).toInt()).coerceIn(0, capacity)

    /**
     * Writes a single [channels]-element frame into the ring buffer.
     * Returns `true` if written, or `false` if the ring buffer is full.
     */
    fun writeFrame(frame: FloatArray): Boolean {
        val w = writePos.get()
        val r = readPos.get()
        if (w - r >= capacity.toLong()) return false

        val idx = indexFor(w)
        val count = minOf(channels, frame.size)
        for (ch in 0 until count) {
            ring[ch][idx] = frame[ch]
        }
        for (ch in count until channels) {
            ring[ch][idx] = 0f
        }
        writePos.set(w + 1L)
        return true
    }

    /**
     * Writes up to [frameCount] planar frames from [inputs] starting at [inputOffset].
     * Returns the number of frames actually written.
     */
    fun writeBlock(
        inputs: Array<FloatArray>,
        frameCount: Int,
        inputOffset: Int = 0,
    ): Int {
        if (frameCount <= 0) return 0
        val w = writePos.get()
        val r = readPos.get()
        val free = (capacity.toLong() - (w - r)).toInt().coerceIn(0, capacity)
        val toWrite = minOf(frameCount, free)
        if (toWrite <= 0) return 0

        val chCount = minOf(channels, inputs.size)
        for (i in 0 until toWrite) {
            val idx = indexFor(w + i.toLong())
            val srcIdx = inputOffset + i
            for (ch in 0 until chCount) {
                ring[ch][idx] = inputs[ch][srcIdx]
            }
            for (ch in chCount until channels) {
                ring[ch][idx] = 0f
            }
        }
        writePos.set(w + toWrite.toLong())
        return toWrite
    }

    /**
     * Reads up to [frameCount] planar frames into [outputs] starting at [outputOffset].
     * Any remaining frames on underrun (or concurrent [clear]) are zero-filled.
     * Returns the number of valid frames read from the buffer.
     */
    fun readBlock(
        outputs: Array<FloatArray>,
        frameCount: Int,
        outputOffset: Int = 0,
    ): Int {
        if (frameCount <= 0) return 0
        val outChCount = minOf(channels, outputs.size)

        val epochBefore = clearEpoch.get()
        val r = readPos.get()
        val w = writePos.get()
        val available = (w - r).toInt().coerceIn(0, capacity)
        val toCopy = minOf(frameCount, available)

        for (i in 0 until toCopy) {
            val idx = indexFor(r + i.toLong())
            val dstIdx = outputOffset + i
            for (ch in 0 until outChCount) {
                outputs[ch][dstIdx] = ring[ch][idx]
            }
        }

        if (toCopy > 0) {
            val epochAfter = clearEpoch.get()
            if (epochAfter != epochBefore || !readPos.compareAndSet(r, r + toCopy.toLong())) {
                // Concurrent clear() on seek: zero-fill entire block so no pre/post-seek mix leaks.
                for (ch in 0 until outChCount) {
                    outputs[ch].fill(0f, outputOffset, outputOffset + frameCount)
                }
                return 0
            }
        }

        if (toCopy < frameCount) {
            val zeroStart = outputOffset + toCopy
            val zeroEnd = outputOffset + frameCount
            for (ch in 0 until outChCount) {
                outputs[ch].fill(0f, zeroStart, zeroEnd)
            }
        }
        return toCopy
    }

    /**
     * Instantly discards all buffered frames in a thread-safe manner (e.g. on seek).
     */
    fun clear() {
        clearEpoch.incrementAndGet()
        val w = writePos.get()
        readPos.set(w)
        clearEpoch.incrementAndGet()
    }

    private fun indexFor(pos: Long): Int =
        if (isPowerOfTwo) {
            (pos and mask).toInt()
        } else {
            (pos % capacity.toLong()).toInt()
        }

    companion object {
        const val DEFAULT_CAPACITY = 32_768
    }
}
