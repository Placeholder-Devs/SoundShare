package com.example.soundshare.devenv.experiments.hrtf.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MultichannelRingBufferTest {

    @Test
    fun writeAndRead_wrapsAroundAndZeroFillsOnUnderrun() {
        val ring = MultichannelRingBuffer(capacity = 16, channels = 8)
        assertEquals(0, ring.availableRead())
        assertEquals(16, ring.availableWrite())

        val inBlock = Array(8) { ch -> FloatArray(10) { i -> (ch * 100 + i + 1).toFloat() } }
        assertEquals(10, ring.writeBlock(inBlock, 10))
        assertEquals(10, ring.availableRead())
        assertEquals(6, ring.availableWrite())

        // Partial read of 6 frames
        val out6 = Array(8) { FloatArray(6) }
        assertEquals(6, ring.readBlock(out6, 6))
        for (ch in 0 until 8) {
            for (i in 0 until 6) {
                assertEquals((ch * 100 + i + 1).toFloat(), out6[ch][i], 0f)
            }
        }
        assertEquals(4, ring.availableRead())
        assertEquals(12, ring.availableWrite())

        // Write 10 more -> wraps past capacity=16
        val inBlock2 = Array(8) { ch -> FloatArray(10) { i -> (ch * 100 + i + 20).toFloat() } }
        assertEquals(10, ring.writeBlock(inBlock2, 10))
        assertEquals(14, ring.availableRead())

        // Read 18 frames (14 available + 4 underrun -> must zero-fill last 4)
        val out18 = Array(8) { FloatArray(18) { 999f } }
        assertEquals(14, ring.readBlock(out18, 18))
        for (ch in 0 until 8) {
            for (i in 0 until 4) {
                assertEquals((ch * 100 + (i + 6) + 1).toFloat(), out18[ch][i], 0f)
            }
            for (i in 0 until 10) {
                assertEquals((ch * 100 + i + 20).toFloat(), out18[ch][4 + i], 0f)
            }
            for (i in 14 until 18) {
                assertEquals(0f, out18[ch][i], 0f)
            }
        }
        assertEquals(0, ring.availableRead())
        assertEquals(16, ring.availableWrite())
    }

    @Test
    fun clear_resetsAvailabilityImmediatelyForSeek() {
        val ring = MultichannelRingBuffer(capacity = 24_000, channels = 8)
        val frame = FloatArray(8) { 1f }
        repeat(1000) {
            assertTrue(ring.writeFrame(frame))
        }
        assertEquals(1000, ring.availableRead())
        assertEquals(23_000, ring.availableWrite())

        ring.clear()
        assertEquals(0, ring.availableRead())
        assertEquals(24_000, ring.availableWrite())

        val out = Array(8) { FloatArray(64) { -1f } }
        assertEquals(0, ring.readBlock(out, 64))
        for (ch in 0 until 8) {
            for (i in 0 until 64) {
                assertEquals(0f, out[ch][i], 0f)
            }
        }
    }

    @Test
    fun writeFrame_returnsFalseWhenFull() {
        val ring = MultichannelRingBuffer(capacity = 4, channels = 8)
        val frame = FloatArray(8) { 0.5f }
        repeat(4) { assertTrue(ring.writeFrame(frame)) }
        assertFalse(ring.writeFrame(frame))
    }

    @Test
    fun concurrentSpscProducerConsumerAndClear_maintainsInvariants() {
        val ring = MultichannelRingBuffer(capacity = 256, channels = 8)
        val totalFrames = 40_000
        val error = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)

        val producer = Thread {
            try {
                val frame = FloatArray(8)
                var sent = 0
                while (sent < totalFrames) {
                    val v = (sent + 1).toFloat()
                    frame.fill(v)
                    if (ring.writeFrame(frame)) {
                        sent++
                        if (sent % 5000 == 0) {
                            ring.clear()
                        }
                    } else {
                        Thread.yield()
                    }
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }

        val consumer = Thread {
            try {
                val out = Array(8) { FloatArray(64) }
                while (done.count > 0 || ring.availableRead() > 0) {
                    val avail = ring.availableRead()
                    assertTrue(avail in 0..ring.capacity)
                    val read = ring.readBlock(out, 64)
                    assertTrue(read in 0..64)
                    for (i in 0 until read) {
                        val expected = out[0][i]
                        for (ch in 1 until 8) {
                            assertEquals(expected, out[ch][i], 0f)
                        }
                    }
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            }
        }

        producer.start()
        consumer.start()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        producer.join(2000)
        consumer.join(2000)
        error.get()?.let { throw it }
    }
}
