package org.adaptiveqpsk.receiver

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

data class DvbS2SoftDemapResult(
    val llr: FloatArray,
    val residualPhase: Double,
    val residualFrequencyOffsetPerSymbol: Double,
    val noiseVariance: Double
)

/** Decision-directed carrier tracking and soft Gray-QPSK demapping. */
object DvbS2Qpsk {
    fun demap(symbols: Array<ComplexSample>): DvbS2SoftDemapResult {
        require(symbols.isNotEmpty())
        var phase = 0.0
        var frequency = 0.0
        val alpha = 0.018
        val beta = 0.00025
        val rotatedI = FloatArray(symbols.size)
        val rotatedQ = FloatArray(symbols.size)
        var errorPower = 0.0
        for (i in symbols.indices) {
            val s = symbols[i]
            val c = cos(phase)
            val sn = sin(phase)
            val re = (s.re * c + s.im * sn).toFloat()
            val im = (s.im * c - s.re * sn).toFloat()
            rotatedI[i] = re
            rotatedQ[i] = im
            val di = if (re >= 0f) 1f else -1f
            val dq = if (im >= 0f) 1f else -1f
            val magnitude = kotlin.math.hypot(re.toDouble(), im.toDouble()).coerceAtLeast(1e-9)
            // Normalize the decision-directed phase detector so loop gain is
            // substantially less dependent on received amplitude.
            val error = ((di * im - dq * re) / magnitude).toDouble()
            errorPower += (abs(re) - abs(im)).let { it * it }.toDouble()
            frequency = (frequency + beta * error).coerceIn(-0.20, 0.20)
            phase += frequency + alpha * error
            while (phase > Math.PI) phase -= 2.0 * Math.PI
            while (phase < -Math.PI) phase += 2.0 * Math.PI
        }
        val variance = (errorPower / symbols.size).coerceIn(1e-4, 4.0)
        val scale = 2.0 / variance
        val llr = FloatArray(symbols.size * 2)
        for (i in symbols.indices) {
            llr[2 * i] = (rotatedI[i] * scale).coerceIn(-80.0, 80.0).toFloat()
            llr[2 * i + 1] = (rotatedQ[i] * scale).coerceIn(-80.0, 80.0).toFloat()
        }
        return DvbS2SoftDemapResult(llr, phase, frequency, variance)
    }
}
