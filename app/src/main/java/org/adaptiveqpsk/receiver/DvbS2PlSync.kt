package org.adaptiveqpsk.receiver

import kotlin.math.hypot

data class PlHeaderDetection(
    val detected: Boolean,
    val symbolOffset: Int,
    val normalizedMetric: Double
)

/**
 * Non-coherent DVB-S2 PLHEADER timing detector.
 * Uses differential SOF and PLSC correlators, so a constant carrier phase/frequency
 * offset across the 90-symbol header does not destroy the timing peak.
 *
 * This detects the 90-symbol PLHEADER boundary; it does not decode the PLS codeword.
 */
object DvbS2PlSync {
    private val sof = intArrayOf(
        -1,-1,-1,-1, 1,1,1,1,-1,1,1,1,-1,1,1,-1,-1,1,-1,-1,1,-1,1,1,-1
    )
    private val plsc = intArrayOf(
        -1,1,1,-1,-1,-1,1,-1,-1,1,1,1,1,1,-1,-1,
        -1,-1,1,1,-1,1,1,-1,1,-1,1,-1,1,1,-1,-1
    )

    fun detect(symbols: Array<ComplexSample>): PlHeaderDetection {
        if (symbols.size < 90) return PlHeaderDetection(false, -1, 0.0)
        var bestOffset = -1
        var bestMetric = 0.0
        for (start in 0..symbols.size - 90) {
            val sofCorr = correlatePairs(symbols, start, 0, sof.reversedArray(), 1)
            val plscCorr = correlatePairs(symbols, start, 26, plsc.reversedArray(), 2)
            val plus = magnitude(sofCorr.first + plscCorr.first, sofCorr.second + plscCorr.second)
            val minus = magnitude(sofCorr.first - plscCorr.first, sofCorr.second - plscCorr.second)
            val numerator = maxOf(plus, minus)
            val denominator = sofCorr.third + plscCorr.third
            val score = if (denominator > 1e-12) (numerator / denominator).coerceIn(0.0, 1.0) else 0.0
            if (score > bestMetric) {
                bestMetric = score
                bestOffset = start
            }
        }
        return PlHeaderDetection(bestMetric >= 0.52, bestOffset, bestMetric)
    }

    /** Returns correlation real/imaginary parts and the sum of differential magnitudes. */
    private fun correlatePairs(
        x: Array<ComplexSample>, start: Int, offset: Int, taps: IntArray, spacing: Int
    ): Triple<Double, Double, Double> {
        var re = 0.0
        var im = 0.0
        var norm = 0.0
        for (k in taps.indices) {
            val a = x[start + offset + k * spacing]
            val b = x[start + offset + k * spacing + 1]
            // d = conj(b) * a; taps are +/-j, so multiplication is a quarter-turn.
            val dr = b.re * a.re + b.im * a.im
            val di = b.re * a.im - b.im * a.re
            val tap = taps[k].toDouble()
            re += -di * tap
            im += dr * tap
            norm += hypot(dr, di)
        }
        return Triple(re, im, norm)
    }

    private fun magnitude(re: Double, im: Double): Double = hypot(re, im)
}
