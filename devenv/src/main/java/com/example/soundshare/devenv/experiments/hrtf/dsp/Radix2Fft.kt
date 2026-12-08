package com.example.soundshare.devenv.experiments.hrtf.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Iterative in-place radix-2 Cooley-Tukey FFT/IFFT operating on pre-allocated
 * [FloatArray] real and imaginary buffers.
 *
 * All twiddle factors and bit-reversal indices are precomputed at construction so
 * [fft] and [ifft] perform zero heap allocations.
 */
class Radix2Fft(val size: Int) {

    init {
        require(size >= 2 && (size and (size - 1)) == 0) {
            "FFT size must be a power of 2 >= 2, got $size"
        }
    }

    private val log2Size: Int = Integer.numberOfTrailingZeros(size)
    private val bitReverseTable = IntArray(size)
    private val cosTable = FloatArray(size ushr 1)
    private val sinTable = FloatArray(size ushr 1)

    init {
        for (i in 0 until size) {
            bitReverseTable[i] = Integer.reverse(i) ushr (32 - log2Size)
        }
        val half = size ushr 1
        for (k in 0 until half) {
            val angle = (2.0 * PI * k) / size
            cosTable[k] = cos(angle).toFloat()
            sinTable[k] = sin(angle).toFloat()
        }
    }

    /** Computes the forward DFT in-place: `X[k] = sum_n x[n] * exp(-j*2*pi*k*n/N)`. */
    fun fft(real: FloatArray, imag: FloatArray) {
        transform(real, imag, inverse = false)
    }

    /** Computes the inverse DFT in-place (scaled by `1 / size`). */
    fun ifft(real: FloatArray, imag: FloatArray) {
        transform(real, imag, inverse = true)
        val invN = 1.0f / size
        for (i in 0 until size) {
            real[i] *= invN
            imag[i] *= invN
        }
    }

    private fun transform(real: FloatArray, imag: FloatArray, inverse: Boolean) {
        require(real.size >= size && imag.size >= size) {
            "FFT buffers must have length >= $size"
        }

        for (i in 0 until size) {
            val j = bitReverseTable[i]
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var halfLen = 1
        var step = size ushr 1
        while (halfLen < size) {
            val len = halfLen shl 1
            var blockStart = 0
            while (blockStart < size) {
                var twiddleIdx = 0
                for (k in 0 until halfLen) {
                    val wr = cosTable[twiddleIdx]
                    val wi = if (inverse) sinTable[twiddleIdx] else -sinTable[twiddleIdx]
                    val evenIdx = blockStart + k
                    val oddIdx = evenIdx + halfLen

                    val or = real[oddIdx]
                    val oi = imag[oddIdx]
                    val tr = wr * or - wi * oi
                    val ti = wr * oi + wi * or

                    val er = real[evenIdx]
                    val ei = imag[evenIdx]
                    real[oddIdx] = er - tr
                    imag[oddIdx] = ei - ti
                    real[evenIdx] = er + tr
                    imag[evenIdx] = ei + ti

                    twiddleIdx += step
                }
                blockStart += len
            }
            halfLen = len
            step = step ushr 1
        }
    }
}
