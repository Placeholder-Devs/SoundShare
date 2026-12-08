package com.example.soundshare.devenv.experiments.hrtf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SimpleBinauralRendererTest {

    private fun impulse(n: Int, at: Int = 0) = FloatArray(n).also { it[at] = 1f }

    private fun firstNonZero(a: FloatArray) = a.indexOfFirst { abs(it) > 1e-6f }

    private fun energy(a: FloatArray) = a.fold(0.0) { s, x -> s + x * x }

    @Test
    fun frontSourceIsIdenticalInBothEars() {
        val r = SimpleBinauralRenderer()
        val l = FloatArray(256)
        val rt = FloatArray(256)
        r.render(impulse(256, 10), 0f, 0f, l, rt)
        assertArrayEquals(l, rt, 1e-6f)
    }

    @Test
    fun rightSourceReachesTheRightEarFirstAndLouder() {
        val r = SimpleBinauralRenderer(sampleRate = 48_000)
        val l = FloatArray(256)
        val rt = FloatArray(256)
        r.render(impulse(256, 10), 90f, 0f, l, rt)
        assertEquals(10, firstNonZero(rt))
        // Woodworth ITD at 90° ≈ 0.66 ms ≈ 31.5 samples at 48 kHz.
        val lag = firstNonZero(l) - 10
        assertTrue("lag $lag", lag in 30..33)
        assertTrue(energy(rt) > energy(l) * 5)
    }

    @Test
    fun leftSourceMirrorsRight() {
        val r1 = SimpleBinauralRenderer()
        val r2 = SimpleBinauralRenderer()
        val (l1, rt1) = FloatArray(128) to FloatArray(128)
        val (l2, rt2) = FloatArray(128) to FloatArray(128)
        r1.render(impulse(128, 5), 60f, 0f, l1, rt1)
        r2.render(impulse(128, 5), -60f, 0f, l2, rt2)
        assertArrayEquals(l1, rt2, 1e-6f)
        assertArrayEquals(rt1, l2, 1e-6f)
    }

    @Test
    fun blocksJoinSeamlessly() {
        val signal = FloatArray(500) { ((it * 37) % 101 - 50) / 50f }
        val whole = SimpleBinauralRenderer()
        val (wl, wr) = FloatArray(500) to FloatArray(500)
        whole.render(signal, 75f, 10f, wl, wr)

        val split = SimpleBinauralRenderer()
        val (sl, sr) = FloatArray(500) to FloatArray(500)
        var off = 0
        for (len in listOf(7, 100, 13, 380)) { // includes blocks shorter than the delay line
            val (bl, br) = FloatArray(len) to FloatArray(len)
            split.render(signal.copyOfRange(off, off + len), 75f, 10f, bl, br)
            bl.copyInto(sl, off)
            br.copyInto(sr, off)
            off += len
        }
        assertArrayEquals(wl, sl, 1e-5f)
        assertArrayEquals(wr, sr, 1e-5f)
    }
}
