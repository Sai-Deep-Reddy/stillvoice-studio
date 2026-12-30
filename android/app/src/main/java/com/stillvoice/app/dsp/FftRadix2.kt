package com.stillvoice.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fast, iterative, in-place Radix-2 Cooley-Tukey FFT with precomputed bit-reversal
 * and twiddle tables. Zero heap allocations during transform execution.
 *
 * Uses Double twiddles internally so round-trip error is well below 1e-6 on Float signals.
 */
class FftRadix2(val size: Int) {
    private val log2N: Int
    private val bitRev: IntArray
    private val cosTable: DoubleArray
    private val sinTable: DoubleArray

    /** Periodic Hann window of length [size]. */
    val hannWindow: FloatArray

    /** Square-root Hann window of length [size] (exact COLA for 50% and 75% overlap-add). */
    val sqrtHannWindow: FloatArray

    init {
        require(size >= 2 && (size and (size - 1)) == 0) {
            "FFT size must be a power of 2 >= 2, got $size"
        }
        var bits = 0
        var n = size
        while (n > 1) {
            n = n shr 1
            bits++
        }
        log2N = bits

        bitRev = IntArray(size) { i ->
            var x = i
            var r = 0
            for (b in 0 until log2N) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            r
        }

        val half = size / 2
        cosTable = DoubleArray(half)
        sinTable = DoubleArray(half)
        for (i in 0 until half) {
            val angle = -2.0 * PI * i / size
            cosTable[i] = cos(angle)
            sinTable[i] = sin(angle)
        }

        hannWindow = FloatArray(size) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i / size))).toFloat()
        }
        sqrtHannWindow = FloatArray(size) { i ->
            sqrt(hannWindow[i].toDouble()).toFloat()
        }
    }

    /** In-place forward complex FFT. Zero allocations. */
    fun forward(real: FloatArray, imag: FloatArray) {
        transform(real, imag, inverse = false)
    }

    /** In-place inverse complex FFT (normalized by 1/N). Zero allocations. */
    fun inverse(real: FloatArray, imag: FloatArray) {
        transform(real, imag, inverse = true)
    }

    /** Convenience real-to-complex forward FFT (zeros [imagOut] before transforming). */
    fun forwardReal(input: FloatArray, realOut: FloatArray, imagOut: FloatArray) {
        for (i in 0 until size) {
            realOut[i] = input[i]
            imagOut[i] = 0f
        }
        transform(realOut, imagOut, inverse = false)
    }

    /** Convenience complex-to-real inverse FFT into [output] (does not modify inputs? modifies in place). */
    fun inverseToReal(real: FloatArray, imag: FloatArray, output: FloatArray) {
        transform(real, imag, inverse = true)
        for (i in 0 until size) {
            output[i] = real[i]
        }
    }

    private fun transform(real: FloatArray, imag: FloatArray, inverse: Boolean) {
        require(real.size >= size && imag.size >= size) {
            "Arrays must have length >= $size"
        }

        // Bit-reversal permutation
        for (i in 0 until size) {
            val j = bitRev[i]
            if (j > i) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        val sign = if (inverse) -1.0 else 1.0
        var len = 2
        while (len <= size) {
            val halfLen = len shr 1
            val tableStep = size / len
            var i = 0
            while (i < size) {
                var k = 0
                for (j in 0 until halfLen) {
                    val c = cosTable[k]
                    val s = sign * sinTable[k]
                    val idx1 = i + j
                    val idx2 = idx1 + halfLen
                    val r2 = real[idx2].toDouble()
                    val i2 = imag[idx2].toDouble()

                    val tr = r2 * c - i2 * s
                    val ti = r2 * s + i2 * c

                    val r1 = real[idx1].toDouble()
                    val i1 = imag[idx1].toDouble()

                    real[idx1] = (r1 + tr).toFloat()
                    imag[idx1] = (i1 + ti).toFloat()
                    real[idx2] = (r1 - tr).toFloat()
                    imag[idx2] = (i1 - ti).toFloat()

                    k += tableStep
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1.0 / size
            for (i in 0 until size) {
                real[i] = (real[i].toDouble() * invN).toFloat()
                imag[i] = (imag[i].toDouble() * invN).toFloat()
            }
        }
    }
}
