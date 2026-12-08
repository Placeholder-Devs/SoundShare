package com.example.soundshare.devenv.experiments.hrtf.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class Radix2FftTest {

    @Test
    fun roundTripErrorBelow1eMinus5AcrossSizes() {
        val rng = Random(1234)
        for (size in listOf(64, 256, 512, 1024)) {
            val fft = Radix2Fft(size)
            val origReal = FloatArray(size) { i ->
                (sin(2.0 * PI * 7 * i / size) + 0.5 * (rng.nextFloat() * 2f - 1f)).toFloat()
            }
            val origImag = FloatArray(size) { (rng.nextFloat() * 2f - 1f) * 0.4f }

            val real = origReal.copyOf()
            val imag = origImag.copyOf()

            fft.fft(real, imag)
            fft.ifft(real, imag)

            var maxErr = 0f
            for (i in 0 until size) {
                val errR = abs(real[i] - origReal[i])
                val errI = abs(imag[i] - origImag[i])
                if (errR > maxErr) maxErr = errR
                if (errI > maxErr) maxErr = errI
            }
            assertTrue("Size $size round-trip maxErr=$maxErr exceeded 1e-5", maxErr < 1e-5f)
        }
    }

    @Test
    fun impulseHasUnitMagnitudeSpectrumAndParsevalHolds() {
        val size = 512
        val fft = Radix2Fft(size)
        val real = FloatArray(size)
        val imag = FloatArray(size)
        real[0] = 1f

        fft.fft(real, imag)
        for (k in 0 until size) {
            val mag = hypot(real[k].toDouble(), imag[k].toDouble()).toFloat()
            assertEquals(1f, mag, 1e-5f)
        }

        // Parseval on random broadband vector
        val rng = Random(99)
        var timeEnergy = 0.0
        for (i in 0 until size) {
            real[i] = rng.nextFloat() * 2f - 1f
            imag[i] = 0f
            timeEnergy += real[i].toDouble() * real[i].toDouble()
        }
        fft.fft(real, imag)
        var freqEnergy = 0.0
        for (k in 0 until size) {
            freqEnergy += real[k].toDouble() * real[k].toDouble() + imag[k].toDouble() * imag[k].toDouble()
        }
        assertEquals(timeEnergy, freqEnergy / size, 1e-3)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonPowerOfTwoThrows() {
        Radix2Fft(300)
    }
}
